package stirling.software.jpdfium.text;

import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PdfTextExtractor#extractRange} against a real multi-page fixture.
 */
class PdfTextExtractorRangeTest {

    private static final Path MULTI_PAGE_PDF = Path.of("src/test/resources/pdfs/general/irs_f1040.pdf");

    @Test
    void rangeMatchesPerPageExtraction() throws Exception {
        try (PdfDocument doc = PdfDocument.open(MULTI_PAGE_PDF)) {
            int pages = doc.pageCount();
            assertTrue(pages >= 2, "fixture must be multi-page, was " + pages);

            List<PageText> firstOnly = PdfTextExtractor.extractRange(doc, 0, 1);
            assertEquals(1, firstOnly.size());
            assertEquals(0, firstOnly.getFirst().pageIndex());
            assertEquals(PdfTextExtractor.extractPage(doc, 0).plainText(),
                    firstOnly.getFirst().plainText());

            List<PageText> rest = PdfTextExtractor.extractRange(doc, 1, pages);
            assertEquals(pages - 1, rest.size());
            assertEquals(1, rest.getFirst().pageIndex());
            assertEquals(pages - 1, rest.getLast().pageIndex());
        }
    }

    @Test
    void fullRangeEqualsExtractAll() throws Exception {
        try (PdfDocument doc = PdfDocument.open(MULTI_PAGE_PDF)) {
            List<PageText> range = PdfTextExtractor.extractRange(doc, 0, doc.pageCount());
            List<PageText> all = PdfTextExtractor.extractAll(doc);
            assertEquals(all.size(), range.size());
            for (int i = 0; i < all.size(); i++) {
                assertEquals(all.get(i).pageIndex(), range.get(i).pageIndex());
                assertEquals(all.get(i).plainText(), range.get(i).plainText());
            }
        }
    }

    @Test
    void emptyRangeReturnsEmptyList() throws Exception {
        try (PdfDocument doc = PdfDocument.open(MULTI_PAGE_PDF)) {
            assertTrue(PdfTextExtractor.extractRange(doc, 1, 1).isEmpty());
            assertTrue(PdfTextExtractor.extractRange(MULTI_PAGE_PDF, 0, 0).isEmpty());
        }
    }

    @Test
    void pathOverloadMatchesDocumentOverload() throws Exception {
        try (PdfDocument doc = PdfDocument.open(MULTI_PAGE_PDF)) {
            int pages = doc.pageCount();
            List<PageText> range = PdfTextExtractor.extractRange(MULTI_PAGE_PDF, 0, pages);
            assertEquals(pages, range.size());
            assertEquals(0, range.getFirst().pageIndex());
        }
    }

    @Test
    void outOfRangeRangesRejected() throws Exception {
        try (PdfDocument doc = PdfDocument.open(MULTI_PAGE_PDF)) {
            int pages = doc.pageCount();
            assertThrows(IllegalArgumentException.class,
                    () -> PdfTextExtractor.extractRange(doc, -1, 1));
            assertThrows(IllegalArgumentException.class,
                    () -> PdfTextExtractor.extractRange(doc, 1, 0));
            assertThrows(IllegalArgumentException.class,
                    () -> PdfTextExtractor.extractRange(doc, 0, pages + 1));
            assertThrows(IllegalArgumentException.class,
                    () -> PdfTextExtractor.extractRange((PdfDocument) null, 0, 1));
        }
    }
}
