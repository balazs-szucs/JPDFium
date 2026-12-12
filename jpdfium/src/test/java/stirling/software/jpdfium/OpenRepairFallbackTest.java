package stirling.software.jpdfium;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.exception.PdfCorruptException;
import stirling.software.jpdfium.panama.NativeLoader;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * {@code PdfDocument.open} falls back to the repair cascade when the native
 * parser reports corruption (damaged %PDF magic or trailer), matching
 * MuPDF's repair-on-open behaviour; unrepairable input still throws.
 */
class OpenRepairFallbackTest {

    private static byte[] minimalPdf;

    @BeforeAll
    static void loadNative() {
        NativeLoader.ensureLoaded();
        assumeTrue(PdfDocument.class != null);
        minimalPdf = buildMinimalPdf();
    }

    private static byte[] buildMinimalPdf() {
        List<String> objects = List.of(
                "<</Type/Catalog/Pages 2 0 R>>",
                "<</Type/Pages/Kids[3 0 R]/Count 1>>",
                "<</Type/Page/Parent 2 0 R/MediaBox[0 0 612 792]>>");
        StringBuilder sb = new StringBuilder("%PDF-1.4\n");
        List<Integer> offsets = new ArrayList<>();
        for (int i = 0; i < objects.size(); i++) {
            offsets.add(sb.length());
            sb.append(i + 1).append(" 0 obj").append(objects.get(i)).append("endobj\n");
        }
        int xref = sb.length();
        sb.append("xref\n0 ").append(objects.size() + 1).append("\n");
        sb.append("0000000000 65535 f \n");
        for (int off : offsets) {
            sb.append(String.format("%010d 00000 n \n", off));
        }
        sb.append("trailer\n<</Size ").append(objects.size() + 1).append("/Root 1 0 R>>\n");
        sb.append("startxref\n").append(xref).append("\n%%EOF\n");
        return sb.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    @Test
    void validPdfOpensDirectly() {
        try (PdfDocument doc = PdfDocument.open(minimalPdf)) {
            assertEquals(1, doc.pageCount());
        }
    }

    @Test
    void damagedPdfMagicOpensViaRepairFallback() {
        byte[] damaged = minimalPdf.clone();
        damaged[0] = 0; // '%' of "%PDF-"
        try (PdfDocument doc = PdfDocument.open(damaged)) {
            assertEquals(1, doc.pageCount());
        }
    }

    @Test
    void damagedTrailerKeywordOpensViaRepairFallback() {
        byte[] damaged = minimalPdf.clone();
        String text = new String(damaged, StandardCharsets.ISO_8859_1);
        int at = text.indexOf("trailer");
        damaged[at + 6] = (byte) 's'; // "trailer" -> "trailers"
        try (PdfDocument doc = PdfDocument.open(damaged)) {
            assertEquals(1, doc.pageCount());
        }
    }

    @Test
    void unrepairableInputStillThrowsCorrupt() {
        byte[] junk = "%PDF-1.4\nthis is not a pdf body at all\n%%EOF\n"
                .getBytes(StandardCharsets.ISO_8859_1);
        assertThrows(PdfCorruptException.class, () -> PdfDocument.open(junk));
    }
}
