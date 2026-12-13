package stirling.software.jpdfium.text;

import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.SyntheticPdfFactory;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PdfTextCacheTest {

    @Test
    void repeatExtractionIsServedFromCacheWithoutNativeRerun() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        try (PdfDocument doc = PdfDocument.open(SyntheticPdfFactory.singlePageWithText("Cache probe Alpha Beta"))) {
            long before = PdfTextExtractor.nativeExtractionCount();
            PageText first = PdfTextExtractor.extractPage(doc, 0);
            assertEquals(before + 1, PdfTextExtractor.nativeExtractionCount());
            assertTrue(first.plainText().contains("Alpha"));

            for (int i = 0; i < 49; i++) {
                PageText again = PdfTextExtractor.extractPage(doc, 0);
                assertSame(first, again);
                assertEquals(first.plainText(), again.plainText());
                assertEquals(first.chars(), again.chars());
            }
            assertEquals(before + 1, PdfTextExtractor.nativeExtractionCount(),
                    "repeat extraction must not re-run the native text load");
        }
    }

    @Test
    void extractAllRepeatIsServedFromCache() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        try (PdfDocument doc = PdfDocument.open(SyntheticPdfFactory.createDiverse(2))) {
            long before = PdfTextExtractor.nativeExtractionCount();
            List<PageText> firstAll = PdfTextExtractor.extractAll(doc);
            assertEquals(before + 2, PdfTextExtractor.nativeExtractionCount());

            List<PageText> secondAll = PdfTextExtractor.extractAll(doc);
            assertEquals(firstAll.size(), secondAll.size());
            for (int i = 0; i < firstAll.size(); i++) {
                assertSame(firstAll.get(i), secondAll.get(i));
                assertEquals(firstAll.get(i).plainText(), secondAll.get(i).plainText());
            }
            assertEquals(before + 2, PdfTextExtractor.nativeExtractionCount());
        }
    }

    @Test
    void mutationThenReextractDoesNotServeStaleText() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        try (PdfDocument doc = PdfDocument.open(SyntheticPdfFactory.singlePageWithText("Cache probe Alpha Beta"))) {
            PageText beforeText = PdfTextExtractor.extractPage(doc, 0);
            assertTrue(beforeText.plainText().contains("Alpha"));

            try (PdfPage page = doc.page(0)) {
                int removed = page.redactWordsEx(new String[]{"Alpha"}, 0xFF000000, 0f,
                        false, false, true, false);
                assertTrue(removed > 0, "expected Alpha to be redacted, got " + removed);
            }

            long before = PdfTextExtractor.nativeExtractionCount();
            PageText afterText = PdfTextExtractor.extractPage(doc, 0);
            assertNotSame(beforeText, afterText);
            assertEquals(before + 1, PdfTextExtractor.nativeExtractionCount(),
                    "post-mutation extraction must re-run the native text load");
            assertFalse(afterText.plainText().contains("Alpha"),
                    "stale cached text survived a mutation: " + afterText.plainText());
            assertTrue(afterText.chars().size() < beforeText.chars().size());
        }
    }

    @Test
    void pagePlainTextCacheIsInvalidatedByMutationOnSameHandle() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        try (PdfDocument doc = PdfDocument.open(SyntheticPdfFactory.singlePageWithText("Plain cache probe Beta"))) {
            try (PdfPage page = doc.page(0)) {
                String first = page.extractText();
                assertTrue(first.contains("Beta"));
                assertSame(first, page.extractText());

                int removed = page.redactWordsEx(new String[]{"Beta"}, 0xFF000000, 0f,
                        false, false, true, false);
                assertTrue(removed > 0, "expected Beta to be redacted, got " + removed);

                String afterMutation = page.extractText();
                assertNotSame(first, afterMutation);
                assertFalse(afterMutation.contains("Beta"),
                        "stale cached plain text survived a mutation: " + afterMutation);
                assertTrue(afterMutation.contains("Plain"));
            }
        }
    }

    @Test
    void closedDocumentDropsCacheAndRefusesExtraction() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        PdfDocument doc = PdfDocument.open(SyntheticPdfFactory.singlePageWithText("Closed probe"));
        assertNotNull(PdfTextExtractor.extractPage(doc, 0));
        doc.close();
        assertThrows(IllegalStateException.class, () -> PdfTextExtractor.extractPage(doc, 0));

        try (PdfDocument doc2 = PdfDocument.open(SyntheticPdfFactory.singlePageWithText("Closed page probe"))) {
            PdfPage page = doc2.page(0);
            assertFalse(page.extractText().isEmpty());
            page.close();
            assertThrows(IllegalStateException.class, page::extractText);
        }
    }

    @Test
    void cacheIsBoundedToMostRecentlyUsedPages() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        try (PdfDocument doc = PdfDocument.open(SyntheticPdfFactory.createDiverse(17))) {
            PageText firstPage = PdfTextExtractor.extractPage(doc, 0);
            PageText lastPage = null;
            for (int i = 1; i < 17; i++) {
                lastPage = PdfTextExtractor.extractPage(doc, i);
            }
            // The most recently extracted page is retained...
            assertSame(lastPage, PdfTextExtractor.extractPage(doc, 16));
            // ...while the first page was evicted and is recomputed identically.
            PageText recomputed = PdfTextExtractor.extractPage(doc, 0);
            assertNotSame(firstPage, recomputed);
            assertEquals(firstPage.plainText(), recomputed.plainText());
            assertEquals(firstPage.chars(), recomputed.chars());
        }
    }
}
