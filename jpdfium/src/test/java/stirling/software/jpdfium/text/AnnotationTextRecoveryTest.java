package stirling.software.jpdfium.text;

import stirling.software.jpdfium.PdfDocument;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class AnnotationTextRecoveryTest {

    private static Path fixture(String name) throws Exception {
        var url = AnnotationTextRecoveryTest.class.getResource("/pdfs/leapfrog/" + name);
        assertNotNull(url, "missing fixture " + name);
        return Path.of(url.toURI());
    }

    private static String normalized(String text) {
        return text.replaceAll("\\s+", " ").trim();
    }

    @Test
    void freeTextContentsWithoutAppearanceAreExtracted() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture("freetext-contents.pdf"))) {
            String plain = PdfTextExtractor.extractPage(doc, 0).plainText();
            assertFalse(plain.contains("Typed without appearance"), plain);

            String text = normalized(PdfTextExtractor.extractPageIncludingAnnotations(doc, 0).plainText());
            assertTrue(text.contains("Typed without appearance and enough words follow to wrap"
                    + " inside the rectangle clearly"), text);
        }
    }

    @Test
    void widgetValueWithoutAppearanceIsExtracted() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture("widget-value.pdf"))) {
            String text = PdfTextExtractor.extractPageIncludingAnnotations(doc, 0).plainText();
            assertTrue(normalized(text).contains("Mountain Lion"), text);
        }
    }

    @Test
    void widgetAppearanceTextWinsOverStaleValue() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture("widget-with-appearance.pdf"))) {
            String text = PdfTextExtractor.extractPageIncludingAnnotations(doc, 0).plainText();
            assertTrue(normalized(text).contains("Shown appearance text"), text);
            assertFalse(text.contains("Stale unshown value"), text);
        }
    }

    @Test
    void headingTextIsPreservedAlongsideAnnotations() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture("widget-value.pdf"))) {
            String text = PdfTextExtractor.extractPageIncludingAnnotations(doc, 0).plainText();
            assertTrue(text.contains("Annotation appearance fixtures"), text);
            assertTrue(text.contains("Mountain Lion"), text);
        }
    }

    @Test
    void combinedRecoveryKeepsPageText() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture("freetext-contents.pdf"))) {
            var pages = PdfTextExtractor.extractAllIncludingActualTextAndAnnotations(doc);
            assertEquals(1, pages.size());
            assertTrue(normalized(pages.get(0).plainText())
                    .contains("Typed without appearance"), pages.get(0).plainText());
        }
    }
}
