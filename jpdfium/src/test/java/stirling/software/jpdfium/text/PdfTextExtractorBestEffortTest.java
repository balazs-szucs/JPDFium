package stirling.software.jpdfium.text;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Best-effort extraction over a partially corrupt page tree: a
 * non-dictionary kid or a page-tree cycle entry must not lose the
 * readable pages (strict {@code extractAll} still fails there).
 */
class PdfTextExtractorBestEffortTest {

    @BeforeAll
    static void requireFullNative() {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
    }

    @Test
    void controlSinglePageMatchesStrict() {
        try (PdfDocument doc = PdfDocument.open(build("[3 0 R]", 1, false))) {
            List<PageText> best = PdfTextExtractor.extractAllBestEffort(doc);
            assertEquals(1, best.size());
            assertEquals("HelloWorld", best.get(0).plainText());
            assertEquals(PdfTextExtractor.extractAll(doc).get(0).plainText(), best.get(0).plainText());
        }
    }

    @Test
    void nonDictSecondKidKeepsFirstPage() {
        // Kids[1] is the bare number object 11 (not a page dictionary).
        try (PdfDocument doc = PdfDocument.open(build("[3 0 R 11 0 R]", 2, true))) {
            assertThrows(JPDFiumException.class, () -> PdfTextExtractor.extractAll(doc));

            List<PageText> best = PdfTextExtractor.extractAllBestEffort(doc);
            assertEquals(2, best.size());
            assertEquals("HelloWorld", best.get(0).plainText());
            assertEquals(1, best.get(1).pageIndex());
            assertTrue(best.get(1).plainText().isEmpty());
            assertTrue(best.get(1).chars().isEmpty());
        }
    }

    @Test
    void nonDictFirstKidKeepsSecondPage() {
        try (PdfDocument doc = PdfDocument.open(build("[11 0 R 3 0 R]", 2, true))) {
            assertThrows(JPDFiumException.class, () -> PdfTextExtractor.extractAll(doc));

            List<PageText> best = PdfTextExtractor.extractAllBestEffort(doc);
            assertEquals(2, best.size());
            assertTrue(best.get(0).plainText().isEmpty());
            assertEquals("HelloWorld", best.get(1).plainText());
        }
    }

    @Test
    void kidsCycleEntryBecomesEmptyPage() {
        // Pages node lists itself as a kid after the real page.
        try (PdfDocument doc = PdfDocument.open(build("[3 0 R 2 0 R]", 2, false))) {
            List<PageText> best = PdfTextExtractor.extractAllBestEffort(doc);
            assertEquals("HelloWorld", best.get(0).plainText());
            assertEquals(doc.pageCount(), best.size());
            for (int i = 1; i < best.size(); i++) {
                assertTrue(best.get(i).plainText().isEmpty(), "cycle entry page " + i + " must be empty");
            }
        }
    }

    /** Minimal one-page PDF; optionally object 11 is the bare number 42. */
    private static byte[] build(String kids, int count, boolean withBadObject) {
        String content = "BT /F1 24 Tf 100 700 Td (HelloWorld) Tj ET";
        Map<Integer, String> objs = new LinkedHashMap<>();
        objs.put(1, "<< /Type /Catalog /Pages 2 0 R >>");
        objs.put(2, "<< /Type /Pages /Kids " + kids + " /Count " + count + " >>");
        objs.put(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R "
                + "/Resources << /Font << /F1 5 0 R >> >> >>");
        objs.put(4, "<< /Length " + content.length() + " >>\nstream\n" + content + "\nendstream");
        objs.put(5, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>");
        if (withBadObject) {
            objs.put(11, "42");
        }
        StringBuilder sb = new StringBuilder("%PDF-1.4\n");
        Map<Integer, Integer> offsets = new LinkedHashMap<>();
        for (Map.Entry<Integer, String> e : objs.entrySet()) {
            offsets.put(e.getKey(), sb.length());
            sb.append(e.getKey()).append(" 0 obj\n").append(e.getValue()).append("\nendobj\n");
        }
        int xref = sb.length();
        int size = objs.keySet().stream().mapToInt(Integer::intValue).max().orElse(0) + 1;
        sb.append("xref\n0 ").append(size).append("\n0000000000 65535 f \n");
        for (int n = 1; n < size; n++) {
            sb.append(String.format("%010d 00000 n \n", offsets.getOrDefault(n, 0)));
        }
        sb.append("trailer\n<< /Size ").append(size).append(" /Root 1 0 R >>\nstartxref\n")
                .append(xref).append("\n%%EOF\n");
        return sb.toString().getBytes(StandardCharsets.US_ASCII);
    }
}
