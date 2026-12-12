package stirling.software.jpdfium;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.panama.QpdfLib;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/* File-backed QPDF merge/extract must not silently drop page resources of a damaged input that QPDF's error-limit recovery abandons (here: a Resources XObject dictionary with many duplicate {@code /Im0} keys, which PDFium resolves last-wins but QPDF gives up reading as null). The file-backed paths normalize inputs through PDFium first, like the open-document paths. */
class PdfQpdfDamagedInputTest {

    @TempDir
    Path tmp;

    /** One-page PDF whose XObject resources dict repeats {@code /Im0} 20 times. */
    private static byte[] duplicateResourceKeyPdf() throws Exception {
        StringBuilder resources = new StringBuilder("<< /XObject <<");
        for (int i = 0; i < 20; i++) {
            resources.append(" /Im0 6 0 R");
        }
        resources.append(" >> >>");
        String[] objects = {
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 300] /Resources 4 0 R /Contents 5 0 R >>",
            resources.toString(),
            "<< /Length 32 >>\nstream\nq 200 0 0 200 50 50 cm /Im0 Do Q\nendstream",
            "<< /Type /XObject /Subtype /Image /Width 2 /Height 2 /ColorSpace /DeviceGray "
                + "/BitsPerComponent 8 /Filter /ASCIIHexDecode /Length 9 >>\nstream\n00FFFF00>\nendstream",
        };
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("%PDF-1.7\n".getBytes(StandardCharsets.ISO_8859_1));
        long[] offsets = new long[objects.length + 1];
        for (int i = 0; i < objects.length; i++) {
            offsets[i + 1] = out.size();
            out.write(((i + 1) + " 0 obj\n" + objects[i] + "\nendobj\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
        }
        long xref = out.size();
        StringBuilder tail = new StringBuilder("xref\n0 " + (objects.length + 1) + "\n0000000000 65535 f \n");
        for (int i = 1; i <= objects.length; i++) {
            tail.append(String.format("%010d 00000 n %n", offsets[i]));
        }
        tail.append("trailer\n<< /Size ").append(objects.length + 1)
            .append(" /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        out.write(tail.toString().getBytes(StandardCharsets.ISO_8859_1));
        return out.toByteArray();
    }

    private static long darkPixels(Path pdf, int pageIndex) throws Exception {
        try (PdfDocument doc = PdfDocument.open(pdf);
             PdfPage page = doc.page(pageIndex)) {
            BufferedImage img = page.renderImage(72);
            long dark = 0;
            for (int y = 0; y < img.getHeight(); y++) {
                for (int x = 0; x < img.getWidth(); x++) {
                    int rgb = img.getRGB(x, y);
                    int r = (rgb >> 16) & 0xFF;
                    int g = (rgb >> 8) & 0xFF;
                    int b = rgb & 0xFF;
                    if (r < 128 && g < 128 && b < 128) {
                        dark++;
                    }
                }
            }
            return dark;
        }
    }

    private Path writeDamaged() throws Exception {
        Path input = tmp.resolve("dup-resources.pdf");
        Files.write(input, duplicateResourceKeyPdf());
        // The damaged input itself is openable and renders its image (last-wins).
        assertTrue(darkPixels(input, 0) > 1000, "fixture itself must render its image");
        return input;
    }

    @Test
    void mergeFilesKeepsImageResourcesOfDamagedInput() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        assumeTrue(QpdfLib.isMergeFilesSupported(), "needs file-backed qpdf merge symbol");
        Path input = writeDamaged();

        Path out = tmp.resolve("merged.pdf");
        PdfMerge.mergeFilesToFile(List.of(input, input), out);

        try (PdfDocument merged = PdfDocument.open(out)) {
            assertEquals(2, merged.pageCount());
        }
        assertTrue(darkPixels(out, 0) > 1000,
                "merged page 0 must still render the image whose Resources dict had duplicate keys");
        assertTrue(darkPixels(out, 1) > 1000,
                "merged page 1 (second copy) must still render the image whose Resources dict had duplicate keys");
    }

    @Test
    void mergeFilesReturnedDocumentKeepsImageResourcesOfDamagedInput() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        assumeTrue(QpdfLib.isMergeFilesSupported(), "needs file-backed qpdf merge symbol");
        Path input = writeDamaged();

        try (PdfDocument merged = PdfMerge.mergeFiles(List.of(input, input))) {
            assertEquals(2, merged.pageCount());
            Path out = tmp.resolve("merged-open.pdf");
            merged.save(out);
            assertTrue(darkPixels(out, 0) > 1000, "merged copy must render page 0 image");
            assertTrue(darkPixels(out, 1) > 1000, "merged copy must render page 1 image");
        }
    }

    @Test
    void extractPageRangeToFileKeepsImageResourcesOfDamagedInput() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        assumeTrue(QpdfLib.isExtractFileSupported(), "needs file-backed qpdf extract symbol");
        Path input = writeDamaged();

        Path out = tmp.resolve("extracted.pdf");
        PdfSplit.extractPageRangeToFile(input, 0, 0, out);

        assertTrue(darkPixels(out, 0) > 1000,
                "extracted page must still render the image whose Resources dict had duplicate keys");
    }
}
