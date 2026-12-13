package stirling.software.jpdfium.text;

import stirling.software.jpdfium.PdfDocument;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Replacement-text spacing of inline {@code /ActualText} spans whose shown
 * glyphs carry TJ adjustments. Integration case uses the synth trio under
 * {@code synth/actualtext-tj/}; the reader must not let TJ gaps between the
 * shown glyphs split (or join) the replacement string's words.
 */
class ActualTextSpacingSynthTest {

    @Test
    void synthActualTextTjPdfExtractsExpectedPlainText() throws Exception {
        byte[] pdf;
        String expected;
        try (InputStream in = ActualTextSpacingSynthTest.class.getResourceAsStream("/synth/actualtext-tj/input.pdf")) {
            assertNotNull(in, "synth/actualtext-tj/input.pdf missing from test resources");
            pdf = in.readAllBytes();
        }
        try (InputStream in = ActualTextSpacingSynthTest.class.getResourceAsStream("/synth/actualtext-tj/output.txt")) {
            assertNotNull(in, "synth/actualtext-tj/output.txt missing from test resources");
            expected = new String(in.readAllBytes(), StandardCharsets.UTF_8).stripTrailing();
        }
        String actual;
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            actual = PdfTextExtractor.extractPage(doc, 0).plainText();
        }
        assertEquals(expected.replace("\r\n", "\n"), actual.replace("\r\n", "\n"));
    }

    @Test
    void letterspacedShownGlyphsDoNotSplitReplacementWord() throws Exception {
        // Line 3 of the synth: ActualText "SPACED" over [(X)-400...] TJ. The
        // replacement must stay one word, with no space chars (replacement or
        // TJ-generated synthetic) between its chars in the page char list.
        try (PdfDocument doc = PdfDocument.open(synthPdf())) {
            PageText page = PdfTextExtractor.extractPage(doc, 0);
            assertEquals(List.of("SPACED"),
                    page.lines().get(2).words().stream().map(TextWord::text).toList());
            int s = indexOfUnicode(page, 'S');
            assertTrue(s >= 0, "SPACED replacement missing");
            StringBuilder run = new StringBuilder();
            for (int i = s; i < s + 6 && i < page.chars().size(); i++) {
                run.appendCodePoint(page.chars().get(i).unicode());
            }
            assertEquals("SPACED", run.toString());
        }
    }

    @Test
    void replacementSpaceIsARealBreakingSpace() throws Exception {
        // Line 5 of the synth: ActualText "Hello world" over TJ -400 shown
        // glyphs. The replacement space survives as a normal (sized, not
        // synthetic w/h == 0) whitespace char that breaks the words.
        try (PdfDocument doc = PdfDocument.open(synthPdf())) {
            PageText page = PdfTextExtractor.extractPage(doc, 0);
            TextLine line = page.lines().get(4);
            assertEquals(List.of("Hello", "world"),
                    line.words().stream().map(TextWord::text).toList());
            float baselineY = line.words().get(0).chars().get(0).y();
            boolean sizedSpace = page.chars().stream().anyMatch(
                    c -> c.unicode() == ' ' && c.y() == baselineY && c.width() > 0 && c.height() > 0);
            assertTrue(sizedSpace, "replacement space must be a sized char, not a TJ synthetic");
            boolean syntheticSpace = page.chars().stream().anyMatch(
                    c -> c.unicode() == ' ' && c.y() == baselineY && c.width() == 0 && c.height() == 0);
            assertTrue(!syntheticSpace, "TJ synthetic space leaked into the replacement line");
        }
    }

    private static byte[] synthPdf() throws Exception {
        try (InputStream in = ActualTextSpacingSynthTest.class.getResourceAsStream("/synth/actualtext-tj/input.pdf")) {
            assertNotNull(in, "synth/actualtext-tj/input.pdf missing from test resources");
            return in.readAllBytes();
        }
    }

    private static int indexOfUnicode(PageText page, int unicode) {
        for (int i = 0; i < page.chars().size(); i++) {
            if (page.chars().get(i).unicode() == unicode) return i;
        }
        return -1;
    }
}
