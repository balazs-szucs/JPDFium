package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;

/**
 * {@link PdfImageExtractor} must screen JBIG2Decode streams before any
 * native decode: a legitimate bilevel stream extracts normally, while a
 * crafted globals count-bomb stream is skipped without reaching PDFium.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfImageExtractorJbig2Test {

    @Test
    void legitimateJbig2ImageExtracts() throws Exception {
        byte[] codestream;
        try (InputStream in = getClass().getResourceAsStream("/images/redact-codecs/bilevel.jbig2")) {
            assertNotNull(in);
            codestream = in.readAllBytes();
        }
        try (PdfDocument doc = PdfDocument.open(pdfWithJbig2(codestream));
             PdfPage page = doc.page(0)) {
            List<ExtractedImage> images = PdfImageExtractor.extract(
                    doc.rawHandle(), page.rawHandle(), 0);
            assertEquals(1, images.size());
            assertEquals(100, images.get(0).width());
            assertEquals(100, images.get(0).height());
            assertEquals("JBIG2Decode", images.get(0).filter());
        }
    }

    @Test
    void globalsCountBombImageIsSkippedBeforeNativeDecode() throws Exception {
        // 5000 empty symbol-dictionary (global) segments: 55 KB on disk.
        ByteArrayOutputStream codestream = new ByteArrayOutputStream();
        for (int i = 0; i < 5000; i++) {
            codestream.write((i >>> 24) & 0xFF);
            codestream.write((i >>> 16) & 0xFF);
            codestream.write((i >>> 8) & 0xFF);
            codestream.write(i & 0xFF);
            codestream.write(0); // segment type 0 = symbol dictionary (global)
            codestream.write(0); // referred-to count 0
            codestream.write(0); // page association 0
            codestream.write(0);
            codestream.write(0);
            codestream.write(0);
            codestream.write(0); // declared length 0
        }
        try (PdfDocument doc = PdfDocument.open(pdfWithJbig2(codestream.toByteArray()));
             PdfPage page = doc.page(0)) {
            List<ExtractedImage> images = PdfImageExtractor.extract(
                    doc.rawHandle(), page.rawHandle(), 0);
            assertTrue(images.isEmpty(), "count-bomb JBIG2 image must be skipped, got " + images);
        }
    }

    // Minimal one-page PDF drawing a 100x100 1-bit JBIG2Decode image.
    private static byte[] pdfWithJbig2(byte[] codestream) throws Exception {
        byte[] content = "q 100 0 0 100 10 10 cm /Im1 Do Q\n".getBytes(StandardCharsets.US_ASCII);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        long[] offsets = new long[6];
        out.write("%PDF-1.5\n".getBytes(StandardCharsets.US_ASCII));
        offsets[1] = out.size();
        out.write("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n"
                .getBytes(StandardCharsets.US_ASCII));
        offsets[2] = out.size();
        out.write("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n"
                .getBytes(StandardCharsets.US_ASCII));
        offsets[3] = out.size();
        out.write(("3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] "
                + "/Resources << /XObject << /Im1 4 0 R >> >> /Contents 5 0 R >>\nendobj\n")
                .getBytes(StandardCharsets.US_ASCII));
        offsets[4] = out.size();
        out.write(("4 0 obj\n<< /Type /XObject /Subtype /Image /Width 100 /Height 100 "
                + "/ColorSpace /DeviceGray /BitsPerComponent 1 /Filter /JBIG2Decode /Length "
                + codestream.length + " >>\nstream\n").getBytes(StandardCharsets.US_ASCII));
        out.write(codestream);
        out.write("\nendstream\nendobj\n".getBytes(StandardCharsets.US_ASCII));
        offsets[5] = out.size();
        out.write(("5 0 obj\n<< /Length " + content.length + " >>\nstream\n")
                .getBytes(StandardCharsets.US_ASCII));
        out.write(content);
        out.write("endstream\nendobj\n".getBytes(StandardCharsets.US_ASCII));
        long xref = out.size();
        StringBuilder tail = new StringBuilder("xref\n0 6\n0000000000 65535 f \n");
        for (int i = 1; i <= 5; i++) {
            tail.append(String.format("%010d 00000 n %s", offsets[i], "\n"));
        }
        tail.append("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        out.write(tail.toString().getBytes(StandardCharsets.US_ASCII));
        return out.toByteArray();
    }
}
