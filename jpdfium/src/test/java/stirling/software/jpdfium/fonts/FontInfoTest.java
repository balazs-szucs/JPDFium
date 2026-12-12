package stirling.software.jpdfium.fonts;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link FontInfo}.
 */
class FontInfoTest {

    @Test
    void standard14Detection() {
        FontInfo helvetica = new FontInfo("Helvetica", "Type1", true);
        assertTrue(helvetica.isStandard14());

        FontInfo arial = new FontInfo("Arial", "TrueType", false);
        assertFalse(arial.isStandard14());
    }

    @Test
    void standard14ListHas14Entries() {
        assertEquals(14, FontInfo.STANDARD_14.size());
    }

    @Test
    void standard14ContainsExpectedFonts() {
        assertTrue(FontInfo.STANDARD_14.contains("Helvetica"));
        assertTrue(FontInfo.STANDARD_14.contains("Times-Roman"));
        assertTrue(FontInfo.STANDARD_14.contains("Courier"));
        assertTrue(FontInfo.STANDARD_14.contains("Symbol"));
        assertTrue(FontInfo.STANDARD_14.contains("ZapfDingbats"));
    }

    @Test
    void standard14RequiresExactNameAfterSubsetPrefix() {
        assertTrue(new FontInfo("ABCDEF+Helvetica", "Type1", false).isStandard14());
        assertTrue(new FontInfo("ABCDEF+Times-Roman", "Type1", false).isStandard14());
        assertFalse(new FontInfo("HelveticaNeue-Bold", "TrueType", false).isStandard14());
        assertFalse(new FontInfo("HelveticaNeue", "TrueType", false).isStandard14());
        assertFalse(new FontInfo("MyHelvetica", "TrueType", false).isStandard14());
        assertFalse(new FontInfo("Symbola", "Type1", false).isStandard14());
        assertFalse(new FontInfo("ZapfDingbatsXYZ", "Type1", false).isStandard14());
        assertFalse(new FontInfo("MyCourierNew", "Type1", false).isStandard14());
        assertFalse(new FontInfo("CourierNew", "Type1", false).isStandard14());
        assertFalse(new FontInfo("NotCourier-Bold", "Type1", false).isStandard14());
        assertFalse(new FontInfo("Times", "Type1", false).isStandard14());
        assertFalse(new FontInfo("TimesNewRoman", "TrueType", false).isStandard14());
        assertFalse(new FontInfo(null, "Type1", false).isStandard14());
    }

    @Test
    void fontNameFromNameRejectsUnknownInsteadOfSilentHelvetica() {
        assertEquals("Helvetica", stirling.software.jpdfium.model.FontName.fromName("Helvetica").fontName());
        assertEquals("Helvetica", stirling.software.jpdfium.model.FontName.fromName(" Helvetica ").fontName());
        assertThrows(IllegalArgumentException.class,
                () -> stirling.software.jpdfium.model.FontName.fromName("Arial"));
        assertThrows(IllegalArgumentException.class,
                () -> stirling.software.jpdfium.model.FontName.fromName("NoSuchFamilyXYZ"));
        assertThrows(IllegalArgumentException.class,
                () -> stirling.software.jpdfium.model.FontName.fromName("helvetica"));
        assertThrows(IllegalArgumentException.class,
                () -> stirling.software.jpdfium.model.FontName.fromName(null));
    }
}
