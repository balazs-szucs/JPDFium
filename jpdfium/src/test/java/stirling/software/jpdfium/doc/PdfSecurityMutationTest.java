package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.SyntheticPdfFactory;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PdfSecurityMutationTest {

    @Test
    void resultSummaryAndTotal() {
        var result = new PdfSecurity.Result(
                1, 2, 3, 4, 5, 6, 7, 8, 9, 10, List.of("one", "two"));

        assertEquals(55, result.totalRemoved());
        String summary = result.summary();
        assertTrue(summary.startsWith("Security Report:"));
        assertTrue(summary.contains("one"));
        assertTrue(summary.contains("two"));
        assertTrue(summary.contains("Total: 55 items processed"));
    }

    @Test
    void emptyResultSummary() {
        var result = new PdfSecurity.Result(
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, List.of());

        assertEquals(0, result.totalRemoved());
        assertEquals("Security Report:\n  No items needed removal.", result.summary());
    }

    @Test
    void builderAllProducesUsableSanitizer() {
        PdfSecurity sanitizer = PdfSecurity.builder().all().build();
        assertNotNull(sanitizer);

        try (PdfDocument doc = PdfDocument.open(
                SyntheticPdfFactory.singlePageWithText("security mutation test"))) {
            String summary = sanitizer.execute(doc).summary();
            assertFalse(summary.isBlank());
            assertTrue(summary.contains("Security Report:"));
            assertTrue(summary.contains("Total:"));
        }
    }

    @Test
    void sanitizeCleanDocumentReturnsReport() {
        try (PdfDocument doc = PdfDocument.open(
                SyntheticPdfFactory.singlePageWithText("clean document"))) {
            String summary = PdfSecurity.sanitize(doc);
            assertTrue(summary.contains("Security Report:"));
            assertTrue(summary.contains("items processed"));
        }
    }
}
