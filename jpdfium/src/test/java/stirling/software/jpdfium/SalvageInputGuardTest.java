package stirling.software.jpdfium;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Salvage input guards: the object scan runs on already-rejected corrupt
 * bytes, so hostile header/trailer numbers in that input must be skipped
 * (degrading to the original corrupt failure when nothing recoverable
 * remains), never surface as a raw {@link NumberFormatException} or a
 * heap-sized xref loop.
 */
class SalvageInputGuardTest {

    private static final String CONTENT = "BT /F1 24 Tf 100 700 Td (Hello) Tj ET\n";

    private static byte[] helloPdf() {
        String[] bodies = {
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
                    + "/Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
            "<< /Length " + CONTENT.getBytes(StandardCharsets.ISO_8859_1).length + " >>\nstream\n"
                    + CONTENT + "endstream",
        };
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, "%PDF-1.7\n%\u00e2\u00e3\u00cf\u00d3\n");
        int[] offsets = new int[bodies.length];
        for (int i = 0; i < bodies.length; i++) {
            offsets[i] = out.size();
            write(out, (i + 1) + " 0 obj\n" + bodies[i] + "\nendobj\n");
        }
        int xref = out.size();
        StringBuilder tail = new StringBuilder("xref\n0 6\n0000000000 65535 f \n");
        for (int offset : offsets) {
            tail.append(String.format("%010d 00000 n \n", offset));
        }
        tail.append("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n")
                .append(xref).append("\n%%EOF\n");
        write(out, tail.toString());
        return out.toByteArray();
    }

    private static void write(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static byte[] withoutHeader(byte[] pdf) {
        String text = new String(pdf, StandardCharsets.ISO_8859_1);
        return text.substring(text.indexOf("1 0 obj")).getBytes(StandardCharsets.ISO_8859_1);
    }

    @Test
    void anOverflowingTrailerReferenceIsSkippedAndTheRestStillSalvages() {
        String text = new String(withoutHeader(helloPdf()), StandardCharsets.ISO_8859_1);
        byte[] data = text.replace("/Root 1 0 R", "/Root 1 0 R /Encrypt 9999999999 0 R")
                .getBytes(StandardCharsets.ISO_8859_1);
        try (PdfDocument doc = PdfDocument.open(data)) {
            assertEquals(1, doc.pageCount());
        }
    }

    @Test
    void aHugeFakeObjectNumberIsSkippedAndTheRestStillSalvages() {
        byte[] body = withoutHeader(helloPdf());
        byte[] data = ("999999999 0 obj\n<< /Type /Bogus >>\nendobj\n"
                + new String(body, StandardCharsets.ISO_8859_1)).getBytes(StandardCharsets.ISO_8859_1);
        try (PdfDocument doc = PdfDocument.open(data)) {
            assertEquals(1, doc.pageCount());
        }
    }

    @Test
    void anOverflowingTrailerGenerationIsSkippedAndTheRestStillSalvages() {
        String text = new String(withoutHeader(helloPdf()), StandardCharsets.ISO_8859_1);
        byte[] data = text.replace("/Root 1 0 R", "/Root 1 0 R /Encrypt 4 9999999999 R")
                .getBytes(StandardCharsets.ISO_8859_1);
        try (PdfDocument doc = PdfDocument.open(data)) {
            assertEquals(1, doc.pageCount());
        }
    }
}
