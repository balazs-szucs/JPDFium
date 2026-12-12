package stirling.software.jpdfium.text;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for the text module's internal parsing.
 */
class PdfTextExtractorTest {

    @Test
    void parseEmptyJsonReturnsEmptyList() {
        List<TextChar> chars = PdfTextExtractor.parseCharsJson("[]");
        assertTrue(chars.isEmpty());
    }

    @Test
    void parseNullJsonReturnsEmptyList() {
        List<TextChar> chars = PdfTextExtractor.parseCharsJson(null);
        assertTrue(chars.isEmpty());
    }

    @Test
    void parseSingleCharJson() {
        String json = "[{\"i\":0,\"u\":65,\"x\":10.0,\"y\":20.0,\"w\":8.0,\"h\":12.0,\"font\":\"Arial\",\"size\":12.0}]";
        List<TextChar> chars = PdfTextExtractor.parseCharsJson(json);

        assertEquals(1, chars.size());
        TextChar ch = chars.getFirst();
        assertEquals(0, ch.index());
        assertEquals(65, ch.unicode());   // 'A'
        assertEquals(10.0f, ch.x(), 0.1f);
        assertEquals(20.0f, ch.y(), 0.1f);
        assertEquals(8.0f, ch.width(), 0.1f);
        assertEquals(12.0f, ch.height(), 0.1f);
        assertEquals("Arial", ch.fontName());
        assertEquals(12.0f, ch.fontSize(), 0.1f);
        assertEquals('A', ch.toChar());
        assertEquals("A", ch.toText());
        assertFalse(ch.isWhitespace());
        assertFalse(ch.isNewline());
    }

    @Test
    void parseNegativeFractionalAndScientificCoordinates() {
        String json = "[{\"i\":0,\"u\":65,\"x\":-12.34,\"y\":-5e-05,\"w\":8.0,\"h\":12.0,"
                + "\"font\":\"Arial\",\"size\":12.0},"
                + "{\"i\":1,\"u\":66,\"x\":-0.34,\"y\":0.0,\"w\":8.0,\"h\":12.0,"
                + "\"font\":\"Arial\",\"size\":12.0}]";
        List<TextChar> chars = PdfTextExtractor.parseCharsJson(json);
        TextChar ch0 = chars.get(0);
        assertEquals(-12.34f, ch0.x(), 0.001f);
        assertEquals(-0.00005f, ch0.y(), 0.000001f);

        TextChar ch1 = chars.get(1);
        assertEquals(-0.34f, ch1.x(), 0.001f);
    }

    private static TextChar glyph(char c, float x, float y) {
        return new TextChar(0, c, x, y, 8f, 12f, "Arial", 12f);
    }

    private static TextChar glyph(char c, float x, float y, float height) {
        return new TextChar(0, c, x, y, 8f, height, "Arial", 12f);
    }

    @Test
    void buildLinesOrdersLinesTopToBottomRegardlessOfContentOrder() {
        // Footer drawn first in content order must not lead the page.
        List<TextLine> lines = PdfTextExtractor.buildLines(List.of(
                glyph('F', 72, 40), glyph('o', 80, 40), glyph('o', 88, 40), glyph('t', 96, 40),
                glyph('T', 72, 700), glyph('o', 80, 700), glyph('p', 88, 700)));
        assertEquals(2, lines.size());
        assertEquals("Top", lines.get(0).text());
        assertEquals("Foot", lines.get(1).text());
    }

    @Test
    void buildLinesSortsDescendingXGlyphsLeftToRight() {
        // Glyphs placed right-to-left in content order (pymupdf#5319 pattern):
        // line text must follow ascending x, not content order.
        List<TextLine> lines = PdfTextExtractor.buildLines(List.of(
                glyph('N', 300, 700), glyph('U', 291, 700), glyph('M', 282, 700),
                glyph('7', 273, 700), glyph('0', 264, 700)));
        assertEquals(1, lines.size());
        String text = lines.get(0).text().replace(" ", "");
        assertEquals("07MUN", text);
    }

    @Test
    void buildLinesKeepsYJitterOnOneLine() {
        List<TextLine> lines = PdfTextExtractor.buildLines(List.of(
                glyph('A', 72, 700), glyph('b', 80, 702), glyph('c', 88, 699)));
        assertEquals(1, lines.size());
        assertEquals("Abc", lines.get(0).text().replace(" ", ""));
    }

    @Test
    void buildLinesZeroHeightLeadingSpaceDoesNotSplitLine() {
        // PDFium inserts zero-height space chars; sorted to the front of a
        // line they must not zero the grouping threshold.
        TextChar space = new TextChar(0, 32, 270f, 700f, 0f, 0f, "Arial", 12f);
        List<TextLine> lines = PdfTextExtractor.buildLines(List.of(
                space, glyph('7', 273, 700), glyph('M', 282, 700)));
        assertEquals(1, lines.size());
        assertEquals("7M", lines.get(0).text().replace(" ", ""));
    }

    @Test
    void parseWhitespaceAndNewline() {
        TextChar space = new TextChar(0, 32, 0, 0, 5, 12, "Arial", 12);
        assertTrue(space.isWhitespace());
        assertFalse(space.isNewline());

        TextChar newline = new TextChar(1, 10, 0, 0, 0, 12, "Arial", 12);
        assertTrue(newline.isNewline());
        assertTrue(newline.isWhitespace());
    }
}
