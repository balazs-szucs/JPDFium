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
    void parseWhitespaceAndNewline() {
        TextChar space = new TextChar(0, 32, 0, 0, 5, 12, "Arial", 12);
        assertTrue(space.isWhitespace());
        assertFalse(space.isNewline());

        TextChar newline = new TextChar(1, 10, 0, 0, 0, 12, "Arial", 12);
        assertTrue(newline.isNewline());
        assertTrue(newline.isWhitespace());
    }

    @Test
    void passthroughC1QuotesNormalizeToWindows1252Punctuation() {
        assertEquals(0x2018, PdfTextExtractor.normalizeUnicode(0x91));
        assertEquals(0x2019, PdfTextExtractor.normalizeUnicode(0x92));
        assertEquals(0x201C, PdfTextExtractor.normalizeUnicode(0x93));
        assertEquals(0x201D, PdfTextExtractor.normalizeUnicode(0x94));
        assertEquals(0x20AC, PdfTextExtractor.normalizeUnicode(0x80));
        assertEquals(0x2019, PdfTextExtractor.normalizeUnicode(0x2019));
        assertEquals('A', PdfTextExtractor.normalizeUnicode('A'));
        // Slots undefined in Windows-1252 have no mapping at this layer and pass through unchanged.
        assertEquals(0x81, PdfTextExtractor.normalizeUnicode(0x81));
        assertEquals(0x9D, PdfTextExtractor.normalizeUnicode(0x9D));
    }

    @Test
    void parseJsonMapsPassthroughC1Quotes() {
        String json = "[{\"i\":0,\"u\":146,\"x\":10.0,\"y\":20.0,\"w\":8.0,\"h\":12.0,\"font\":\"Arial\",\"size\":12.0}]";
        List<TextChar> chars = PdfTextExtractor.parseCharsJson(json);
        assertEquals(1, chars.size());
        assertEquals(0x2019, chars.getFirst().unicode());
    }
}
