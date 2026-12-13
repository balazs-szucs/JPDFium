package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PdfXOptionsTest {

    @Test
    void embeddedFontsAreRequiredByDefault() {
        // Every PDF/X level requires embedded fonts, so clearance is not opt-in.
        assertTrue(PdfXOptions.builder().build().requireEmbeddedFonts());
        assertTrue(PdfXOptions.builder()
                .standard(PdfXStandard.PDF_X_1A)
                .build()
                .requireEmbeddedFonts());
    }

    @Test
    void embeddedFontRequirementCanBeOptedOutOf() {
        assertFalse(PdfXOptions.builder()
                .requireEmbeddedFonts(false)
                .build()
                .requireEmbeddedFonts());
    }
}
