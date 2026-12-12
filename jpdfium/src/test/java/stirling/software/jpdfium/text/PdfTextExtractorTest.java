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

    private static TextChar glyph(int index, char c, float x, float y, float w, float h, float size) {
        return new TextChar(index, c, x, y, w, h, "Arial", size);
    }

    @Test
    void buildLinesKeepsSuperscriptOnHostLine() {
        // TeX math: script-size glyph raised beside the base glyph.
        List<TextLine> lines = PdfTextExtractor.buildLines(List.of(
                glyph(0, 'x', 72, 700, 4.8f, 5.2f, 10),
                glyph(1, '2', 77.8f, 704, 3.4f, 4.9f, 7)));
        assertEquals(1, lines.size());
        assertEquals("x2", lines.get(0).text());
    }

    @Test
    void buildLinesKeepsSubscriptOnHostLine() {
        List<TextLine> lines = PdfTextExtractor.buildLines(List.of(
                glyph(2, 'a', 72, 699.9f, 4.9f, 5.5f, 10),
                glyph(3, 'i', 78.1f, 697, 0.6f, 5f, 7)));
        assertEquals(1, lines.size());
        assertEquals("ai", lines.get(0).text());
    }

    @Test
    void buildLinesKeepsStackedSubAndSupOnHostLine() {
        // Sub and sup share one column beside the base glyph.
        List<TextLine> lines = PdfTextExtractor.buildLines(List.of(
                glyph(4, 'x', 72, 700, 4.8f, 5.2f, 10),
                glyph(5, '2', 78.2f, 704.5f, 3.4f, 4.9f, 7),
                glyph(6, 'i', 78.5f, 697, 0.6f, 5f, 7)));
        assertEquals(1, lines.size());
        assertEquals("x2i", lines.get(0).text());
    }

    @Test
    void buildLinesKeepsNestedScriptOnHostLine() {
        List<TextLine> lines = PdfTextExtractor.buildLines(List.of(
                glyph(7, 'e', 72, 699.9f, 4.8f, 5.5f, 10),
                glyph(8, 'x', 78, 704, 3.4f, 3.7f, 7),
                glyph(9, '1', 86.3f, 704, 1.8f, 4.9f, 7),
                glyph(10, '2', 90, 706.5f, 2.4f, 3.5f, 5)));
        assertEquals(1, lines.size());
        assertEquals("ex12", lines.get(0).text());
    }

    @Test
    void buildLinesKeepsPrimeOnHostLine() {
        // Prime: full-size but short glyph raised above the base line.
        List<TextLine> lines = PdfTextExtractor.buildLines(List.of(
                glyph(11, 'x', 72, 700, 4.8f, 5.2f, 10),
                glyph(18, '\'', 78.6f, 709.6f, 0.7f, 2.5f, 10)));
        assertEquals(1, lines.size());
        assertEquals("x'", lines.get(0).text());
    }

    @Test
    void buildLinesKeepsFractionRowsSeparate() {
        List<TextLine> lines = PdfTextExtractor.buildLines(List.of(
                glyph(12, 'y', 72, 697.9f, 4.8f, 7.4f, 10),
                glyph(13, '=', 80, 700f, 5.1f, 2.8f, 10),
                glyph(14, 'a', 104, 708.9f, 3.5f, 3.9f, 7),
                glyph(15, 'b', 112, 708.9f, 3.2f, 5.1f, 7),
                glyph(16, 'c', 104, 688.9f, 3.1f, 3.9f, 7),
                glyph(17, 'd', 111.8f, 688.9f, 3.2f, 5.1f, 7)));
        assertEquals(3, lines.size());
        assertEquals("ab", lines.get(0).text());
        assertEquals("y=", lines.get(1).text());
        assertEquals("cd", lines.get(2).text());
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
