package stirling.software.jpdfium.text;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.exception.JPDFiumException;

/**
 * Per-page salvage (rp17): one bad page must not kill a whole text conversion.
 *
 * <p>Fixture trio, all synthetic 3-page documents with a distinct word per
 * page, built in code (same pattern as {@code JpdfiumCliTest.threePageBytes}):
 * clean, page-2 content-stream garbage, and page-2 object that is not a page
 * dictionary at all. The last one is the discriminating fixture: PDFium counts
 * it in the page tree ({@code pageCount() == 3}) but refuses to load it, so
 * the strict {@link PdfTextExtractor#extractAll} path fails wholesale while
 * the best-effort path salvages pages 1 and 3.
 *
 * <p>Content-stream garbage, by contrast, is tolerated by PDFium itself: the
 * damaged page simply yields no text. Both paths must keep the surviving
 * pages and the page count.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfTextExtractorSalvageTest {

    @TempDir
    Path tmp;

    private enum Trio { CLEAN, GARBAGE_CONTENT, PAGE_NOT_DICT }

    private Path fixture(Trio kind) throws Exception {
        Path pdf = tmp.resolve("rp17-" + kind.name().toLowerCase() + ".pdf");
        Files.write(pdf, build(kind));
        return pdf;
    }

    private static byte[] build(Trio kind) {
        StringBuilder sb = new StringBuilder("%PDF-1.4\n");
        String[] pages = {"PAGEONE", "PAGETWO", "PAGETHREE"};
        String[] objs = new String[10];
        objs[1] = "<< /Type /Catalog /Pages 2 0 R >>\n";
        objs[2] = "<< /Type /Pages /Kids [3 0 R 4 0 R 5 0 R] /Count 3 >>\n";
        for (int i = 0; i < 3; i++) {
            String text = "BT /F1 24 Tf 72 720 Td (" + pages[i] + ") Tj ET\n";
            if (i == 1 && kind == Trio.GARBAGE_CONTENT) {
                // Binary garbage, unterminated string, unknown operators.
                text = "\u0000\u00ff\u00fe\u0001 ((unterminated BT /F1 24 Tf (PAGETWO Tj ET ???? \u0080\u0081";
            }
            String stream = "<< /Length " + text.length() + " >>\nstream\n" + text + "endstream";
            if (i == 1 && kind == Trio.PAGE_NOT_DICT) {
                objs[4] = "42\n";
            } else {
                objs[3 + i] = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
                        + "/Resources << /Font << /F1 6 0 R >> >> /Contents " + (7 + i) + " 0 R >>\n";
            }
            objs[7 + i] = stream + "\n";
        }
        objs[6] = "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\n";
        int[] offset = new int[10];
        for (int i = 1; i <= 9; i++) {
            offset[i] = sb.length();
            sb.append(i).append(" 0 obj\n").append(objs[i]).append("endobj\n");
        }
        int xref = sb.length();
        sb.append("xref\n0 10\n0000000000 65535 f \n");
        for (int i = 1; i <= 9; i++) {
            sb.append(String.format("%010d 00000 n \n", offset[i]));
        }
        sb.append("trailer\n<< /Size 10 /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        // ISO-8859-1 keeps char values 0..255 as single bytes so offsets stay true.
        return sb.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    private static List<String> texts(TextExtractionResult result) {
        return result.pages().stream().map(PageText::plainText).toList();
    }

    @Test
    void cleanDocumentIsUnchangedByBestEffort() throws Exception {
        Path pdf = fixture(Trio.CLEAN);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            TextExtractionResult result = PdfTextExtractor.extractAllBestEffort(doc);
            assertEquals(List.of("PAGEONE", "PAGETWO", "PAGETHREE"), texts(result));
            assertEquals(3, result.pageCount());
            assertEquals(3, doc.pageCount());
            assertFalse(result.isPartial());
            assertTrue(result.failures().isEmpty());
            // Best-effort must not change clean-document results vs the strict path.
            assertEquals(PdfTextExtractor.extractAll(doc), result.pages());
        }
    }

    @Test
    void garbageContentPageYieldsEmptyPageAndKeepsNeighbours() throws Exception {
        Path pdf = fixture(Trio.GARBAGE_CONTENT);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            TextExtractionResult result = PdfTextExtractor.extractAllBestEffort(doc);
            assertEquals(3, result.pageCount(), "page count must be preserved");
            assertEquals("PAGEONE", result.pages().get(0).plainText());
            assertEquals("", result.pages().get(1).plainText(), "garbage page extracts as empty");
            assertEquals(1, result.pages().get(1).pageIndex());
            assertEquals("PAGETHREE", result.pages().get(2).plainText());
        }
    }

    @Test
    void unloadablePageIsIsolatedAndRecorded() throws Exception {
        Path pdf = fixture(Trio.PAGE_NOT_DICT);
        // Strict path keeps its fail-fast contract (security-sensitive callers).
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertEquals(3, doc.pageCount(), "PDFium counts the page even though it cannot load it");
            assertThrows(JPDFiumException.class, () -> PdfTextExtractor.extractAll(doc));
        }
        // Best-effort path salvages the readable pages and records the bad one.
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            TextExtractionResult result = PdfTextExtractor.extractAllBestEffort(doc);
            assertEquals(3, result.pageCount(), "page count must be preserved");
            assertEquals(doc.pageCount(), result.pageCount());
            assertEquals("PAGEONE", result.pages().get(0).plainText());
            assertEquals("", result.pages().get(1).plainText());
            assertEquals("PAGETHREE", result.pages().get(2).plainText());
            assertTrue(result.isPartial());
            assertEquals(List.of(1), result.failedPageIndices());
            assertEquals(1, result.failures().size());
            assertTrue(result.failures().get(0).error().contains("pageOpen"),
                    "failure must name the cause: " + result.failures().get(0).error());
        }
    }

}
