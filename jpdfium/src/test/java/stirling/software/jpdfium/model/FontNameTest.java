package stirling.software.jpdfium.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests for {@link FontName#fromName} generic-class classification.
 *
 * <p>Exact standard names keep their enum; any other name must land in the generic class its
 * family name implies (serif to Times, monospace to Courier) with its style, not collapse to
 * Helvetica.
 */
class FontNameTest {

    @Test
    void exactStandardNamesArePreserved() {
        assertEquals(FontName.HELVETICA, FontName.fromName("Helvetica"));
        assertEquals(FontName.TIMES_BOLD_ITALIC, FontName.fromName("Times-BoldItalic"));
        assertEquals(FontName.COURIER_OBLIQUE, FontName.fromName("Courier-Oblique"));
        assertEquals(FontName.ZAPF_DINGBATS, FontName.fromName("ZapfDingbats"));
    }

    @Test
    void serifFamiliesClassifyToTimesWithStyle() {
        assertEquals(FontName.TIMES_ROMAN, FontName.fromName("Georgia"));
        assertEquals(FontName.TIMES_BOLD, FontName.fromName("Georgia-Bold"));
        assertEquals(FontName.TIMES_ITALIC, FontName.fromName("ABCDEF+Garamond-Italic"));
        assertEquals(FontName.TIMES_ROMAN, FontName.fromName("TimesNewRomanPSMT"));
        assertEquals(FontName.TIMES_BOLD_ITALIC, FontName.fromName("TimesNewRomanPS-BoldItalicMT"));
        assertEquals(FontName.TIMES_ROMAN, FontName.fromName("PalatinoLinotype"));
        assertEquals(FontName.TIMES_BOLD, FontName.fromName("PlayfairDisplay-Bold"));
        assertEquals(FontName.TIMES_ROMAN, FontName.fromName("DejaVuSerif"));
        assertEquals(FontName.TIMES_ROMAN, FontName.fromName("NotoSerif"));
        assertEquals(FontName.TIMES_ROMAN, FontName.fromName("RobotoSlab"));
    }

    @Test
    void monoFamiliesClassifyToCourierWithStyle() {
        assertEquals(FontName.COURIER, FontName.fromName("Consolas"));
        assertEquals(FontName.COURIER, FontName.fromName("ConsolasMT"));
        assertEquals(FontName.COURIER_BOLD, FontName.fromName("CourierNewPS-BoldMT"));
        assertEquals(FontName.COURIER, FontName.fromName("Menlo-Regular"));
        assertEquals(FontName.COURIER_OBLIQUE, FontName.fromName("Menlo-Italic"));
        assertEquals(FontName.COURIER, FontName.fromName("NotoSansMono"));
        assertEquals(FontName.COURIER, FontName.fromName("DejaVuSansMono"));
    }

    @Test
    void sansFamiliesKeepDetectedStyle() {
        assertEquals(FontName.HELVETICA_BOLD, FontName.fromName("Verdana-Bold"));
        assertEquals(FontName.HELVETICA_BOLD, FontName.fromName("Arial-Black"));
        assertEquals(FontName.HELVETICA_OBLIQUE, FontName.fromName("Arial-ItalicMT"));
    }

    @Test
    void symbolFamiliesClassifyToSymbolFaces() {
        assertEquals(FontName.SYMBOL, FontName.fromName("Wingdings"));
        assertEquals(FontName.SYMBOL, FontName.fromName("Webdings"));
    }

    @Test
    void unrecognizedNamesFallBackToHelvetica() {
        assertEquals(FontName.HELVETICA, FontName.fromName("DefinitelyNotAFontFamily"));
        assertEquals(FontName.HELVETICA, FontName.fromName(""));
        assertEquals(FontName.HELVETICA, FontName.fromName(null));
    }
}
