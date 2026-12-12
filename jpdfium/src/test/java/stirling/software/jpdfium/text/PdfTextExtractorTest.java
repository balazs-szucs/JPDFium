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

    @Test
    void arabicGlyphBoxesOnOneBaselineStayOneLineInLogicalOrder() {
        // PDFium ink boxes from a real Arabic line (font size 24): bottoms vary by glyph
        // (descending ر and final م) while the baseline is shared
        float[][] boxes = {
            {136.7f, 751.9f, 7.5f, 6.6f}, {127.6f, 748.2f, 9.2f, 8.1f}, {117.3f, 751.9f, 10.2f, 8.3f},
            {112.9f, 749.4f, 4.4f, 7.7f}, {109.4f, 751.9f, 3.5f, 13.1f}, {103.0f, 751.9f, 5.0f, 0f},
            {98.1f, 749.4f, 3.5f, 7.7f}, {94.6f, 751.9f, 3.5f, 13.1f}, {88.3f, 751.9f, 3.5f, 13.1f},
            {78.3f, 751.9f, 10.0f, 7.4f}, {74.8f, 751.9f, 3.5f, 13.1f}, {68.5f, 751.9f, 3.5f, 13.1f},
            {58.0f, 747.2f, 10.5f, 11.3f},
        };
        String logical = "مرحبا بالعالم";
        List<TextChar> chars = new java.util.ArrayList<>();
        for (int i = 0; i < logical.length(); i++) {
            float[] b = boxes[i];
            chars.add(new TextChar(i, logical.charAt(i), b[0], b[1], b[2], b[3], "ArialUnicodeMS", 24f));
        }
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size());
        assertEquals(logical, lines.getFirst().text());
    }

    @Test
    void separateBaselinesStillSplitAndDescendersStay() {
        List<TextChar> chars = List.of(
                new TextChar(0, 'g', 0, 97, 6, 8, "Arial", 12),
                new TextChar(1, 'o', 6, 100, 6, 6, "Arial", 12),
                new TextChar(2, 'o', 12, 100, 6, 6, "Arial", 12),
                new TextChar(3, 'd', 18, 100, 6, 9, "Arial", 12),
                new TextChar(4, 'n', 0, 80, 6, 6, "Arial", 12),
                new TextChar(5, 'e', 6, 80, 6, 6, "Arial", 12),
                new TextChar(6, 'w', 12, 80, 6, 6, "Arial", 12));
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(2, lines.size());
        assertEquals("good", lines.get(0).text());
        assertEquals("new", lines.get(1).text());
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
