package stirling.software.jpdfium.text;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Pure unit tests for {@link TextExtractionResult} (no native required).
 */
class TextExtractionResultTest {

    private static PageText page(int index, String text) {
        List<TextChar> chars = new ArrayList<>();
        for (int i = 0; i < text.length(); i++) {
            chars.add(new TextChar(i, text.charAt(i), i * 10f, 100f, 8f, 12f, "Helvetica", 12f));
        }
        return new PageText(index, PdfTextExtractor.buildLines(chars), chars);
    }

    @Test
    void cleanResultIsNotPartial() {
        TextExtractionResult result = new TextExtractionResult(
                List.of(page(0, "ONE"), page(1, "TWO")), List.of());
        assertEquals(2, result.pageCount());
        assertFalse(result.isPartial());
        assertTrue(result.failedPageIndices().isEmpty());
    }

    @Test
    void failedPagesAreReportedInOrder() {
        TextExtractionResult result = new TextExtractionResult(
                List.of(page(0, "ONE"), page(1, ""), page(2, "THREE")),
                List.of(new TextExtractionResult.PageFailure(1, "JPDFiumException: pageOpen")));
        assertTrue(result.isPartial());
        assertEquals(List.of(1), result.failedPageIndices());
        assertEquals("JPDFiumException: pageOpen", result.failures().get(0).error());
    }

    @Test
    void constructorCopiesAndSealsLists() {
        List<PageText> pages = new ArrayList<>(List.of(page(0, "ONE")));
        List<TextExtractionResult.PageFailure> failures = new ArrayList<>();
        TextExtractionResult result = new TextExtractionResult(pages, failures);
        pages.add(page(1, "TWO"));
        failures.add(new TextExtractionResult.PageFailure(1, "boom"));
        assertEquals(1, result.pageCount(), "later mutation of the source list must not leak in");
        assertFalse(result.isPartial());
        assertThrows(UnsupportedOperationException.class, () -> result.pages().add(page(2, "X")));
        assertThrows(UnsupportedOperationException.class,
                () -> result.failures().add(new TextExtractionResult.PageFailure(0, "x")));
    }
}
