package stirling.software.jpdfium.text;

import stirling.software.jpdfium.PdfDocument;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class ActualTextRecoveryTest {

    private static Path fixture(String name) throws Exception {
        var url = ActualTextRecoveryTest.class.getResource("/pdfs/leapfrog/" + name);
        assertNotNull(url, "missing fixture " + name);
        return Path.of(url.toURI());
    }

    @Test
    void picturedWordsRecoverFromStructureTree() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture("pictured-actualtext.pdf"))) {
            assertTrue(PdfTextExtractor.extractPage(doc, 0).plainText().isEmpty());

            String text = PdfTextExtractor.extractPageIncludingActualText(doc, 0).plainText();
            int first = text.indexOf("First actual words");
            int second = text.indexOf("Second line here");
            assertTrue(first >= 0, text);
            assertTrue(second > first, text);
        }
    }

    @Test
    void inlineActualTextRecoversPictureSpan() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture("inline-actualtext.pdf"))) {
            assertTrue(PdfTextExtractor.extractPage(doc, 0).plainText().isEmpty());

            String text = PdfTextExtractor.extractPageIncludingActualText(doc, 0).plainText();
            assertTrue(text.contains("Inline replacement"), text);
        }
    }

    @Test
    void pagesWithoutActualTextAreUnchanged() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture("inline-actualtext.pdf"))) {
            PageText included = PdfTextExtractor.extractPageIncludingActualText(doc, 0);
            assertEquals(18, included.charCount());
            assertEquals("Inline replacement", included.plainText());
        }
    }

    @Test
    void extractAllIncludingActualTextCoversEveryPage() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture("pictured-actualtext.pdf"))) {
            var pages = PdfTextExtractor.extractAllIncludingActualText(doc);
            assertEquals(1, pages.size());
            assertTrue(pages.get(0).plainText().contains("First actual words"), pages.get(0).plainText());
        }
    }
}
