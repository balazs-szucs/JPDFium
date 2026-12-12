package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * CSS Color 4 parsing/conversion against Chrome-measured pixels.
 *
 * <p>Expected bytes were measured from a headless Chrome 158 screenshot
 * ({@code --force-color-profile=srgb}) of solid swatches, see
 * {@code subagents/hf09-colors/fixtures/swatches.html} and
 * {@code chrome-swatches.png}. In-gamut colors must match byte-for-byte; the
 * marked out-of-gamut cases match Chrome's sRGB-profile screenshot via clipping.
 */
class CssColorTest {

    private static int argb(int r, int g, int b) {
        return argb(255, r, g, b);
    }

    private static int argb(int a, int r, int g, int b) {
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static void assertCloseRgb(int expectedArgb, int actualArgb) {
        // Per-channel tolerance of 1 LSB (unit-converted inputs are not exact):
        for (int shift : new int[] {16, 8, 0}) {
            int e = (expectedArgb >> shift) & 0xFF;
            int a = (actualArgb >> shift) & 0xFF;
            assertTrue(Math.abs(e - a) <= 1, () -> "channel diff >1: " + e + " vs " + a);
        }
    }

    @Test
    void oklchMatchesChromePixels() {
        // Chrome screenshot pixel: (108, 136, 234); spec example ~ #6c88ea.
        assertEquals(argb(108, 136, 234), CssColor.parse("oklch(0.65 0.15 270)"));
        assertEquals(argb(156, 68, 56), CssColor.parse("oklch(0.5 0.12 30)"));
        // OOG red channel clips to 0; Chrome sRGB screenshot pixel (0, 188, 162).
        assertEquals(argb(0, 188, 162), CssColor.parse("oklch(70% 0.15 180deg)"));
    }

    @Test
    void oklabMatchesChromePixels() {
        assertEquals(argb(175, 114, 202), CssColor.parse("oklab(0.65 0.1 -0.1)"));
        // Percentage reference ranges: L 100% = 1, a/b 100% = 0.4.
        assertCloseRgb(
                CssColor.parse("oklab(0.65 0.1 -0.1)"), CssColor.parse("oklab(65% 25% -25%)"));
    }

    @Test
    void labAndLchMatchChromePixels() {
        // Spec section 2 example pair, both Chrome-measured as (106, 128, 93).
        assertEquals(argb(106, 128, 93), CssColor.parse("lab(51.2345% -13.6271 16.2401)"));
        assertEquals(argb(106, 128, 93), CssColor.parse("lch(51.2345% 21.2 130)"));
        // Percentage a/b: 100% = 125.
        assertCloseRgb(
                argb(106, 128, 93), CssColor.parse("lab(51.2345% -10.90168% 12.99208%)"));
        // Neutral Lab gray.
        assertEquals(argb(119, 119, 119), CssColor.parse("lab(50% 0 0)"));
        // OOG case: Chrome sRGB screenshot pixel (166, 0, 139) via clipping.
        assertEquals(argb(166, 0, 139), CssColor.parse("lab(32.9% 80 -37.7)"));
        assertEquals(argb(0, 159, 220), CssColor.parse("lch(60% 50 240)"));
    }

    @Test
    void hwbMatchesChromePixels() {
        assertEquals(argb(0, 195, 255), CssColor.parse("hwb(194 0% 0%)"));
        assertEquals(argb(51, 179, 51), CssColor.parse("hwb(120 20% 30%)"));
        // w + b >= 100% is achromatic gray = w / (w + b).
        assertEquals(argb(85, 85, 85), CssColor.parse("hwb(45 40% 80%)"));
    }

    @Test
    void alphaComponent() {
        assertEquals(128, CssColor.parse("oklch(0.65 0.15 270 / 0.5)") >>> 24);
        assertEquals(128, CssColor.parse("lab(51.2345% -13.6271 16.2401 / 50%)") >>> 24);
        assertEquals(64, CssColor.parse("hwb(120 20% 30% / 0.25)") >>> 24);
        assertEquals(argb(128, 108, 136, 234), CssColor.parse("oklch(0.65 0.15 270 / 50%)"));
    }

    @Test
    void hueAnglesAndUnits() {
        int base = CssColor.parse("oklch(0.65 0.15 270)");
        assertEquals(base, CssColor.parse("oklch(0.65 0.15 630)"));
        assertEquals(base, CssColor.parse("oklch(0.65 0.15 -90)"));
        assertEquals(base, CssColor.parse("oklch(0.65 0.15 270deg)"));
        // 0.75turn == 300grad... use 90deg equivalents: 0.25turn, 100grad.
        int at90Deg = CssColor.parse("oklch(0.65 0.15 90)");
        assertEquals(at90Deg, CssColor.parse("oklch(0.65 0.15 0.25turn)"));
        assertEquals(at90Deg, CssColor.parse("oklch(0.65 0.15 100grad)"));
        assertCloseRgb(at90Deg, CssColor.parse("oklch(0.65 0.15 1.5707963267948966rad)"));
    }

    @Test
    void percentageChroma() {
        assertCloseRgb(
                CssColor.parse("oklch(0.65 0.15 270)"), CssColor.parse("oklch(65% 37.5% 270)"));
        assertCloseRgb(
                CssColor.parse("lch(51.2345% 21.2 130)"),
                CssColor.parse("lch(51.2345% 14.1333333% 130)"));
    }

    @Test
    void noneComponentsAreZero() {
        assertEquals(argb(0, 0, 0), CssColor.parse("oklch(none 0 none)"));
        assertEquals(argb(119, 119, 119), CssColor.parse("lab(50% none none)"));
    }

    @Test
    void rgbHslAndHexStillWork() {
        assertEquals(argb(108, 136, 234), CssColor.parse("rgb(108 136 234)"));
        assertEquals(argb(108, 136, 234), CssColor.parse("rgb(108, 136, 234)"));
        assertEquals(argb(128, 255, 0, 0), CssColor.parse("rgba(255, 0, 0, 0.5)"));
        assertEquals(argb(153, 92, 214), CssColor.parse("hsl(270 60% 60%)"));
        assertEquals(argb(153, 92, 214), CssColor.parse("hsla(270, 60%, 60%, 1)"));
        assertEquals(argb(0x6C, 0x88, 0xEA), CssColor.parse("#6c88ea"));
        assertEquals(argb(0xAA, 0x11, 0x22, 0x33), CssColor.parse("#112233aa"));
        assertEquals(argb(0xAA, 0x11, 0x22, 0x33), CssColor.parse("#123a"));
        assertEquals(argb(0x11, 0x22, 0x33), CssColor.parse("#123"));
    }

    @Test
    void clampingFollowsSpec() {
        // Lab lightness clamps to [0, 100]; chroma clamps at 0.
        assertEquals(argb(255, 255, 255), CssColor.parse("lab(150% 0 0)"));
        assertEquals(argb(0, 0, 0), CssColor.parse("oklch(-0.5 0 30)"));
        assertEquals(
                CssColor.parse("lch(51.2345% 0 130)"), CssColor.parse("lch(51.2345% -5 130)"));
    }

    @Test
    void invalidValuesRejected() {
        // Legacy comma syntax is invalid for the Color 4 functions.
        assertTrue(CssColor.tryParse("oklch(0.65, 0.15, 270)").isEmpty());
        assertTrue(CssColor.tryParse("lab(51%, 0, 0)").isEmpty());
        assertTrue(CssColor.tryParse("hwb(120, 20%, 30%)").isEmpty());
        assertTrue(CssColor.tryParse("oklch(0.65 0.15)").isEmpty());
        assertTrue(CssColor.tryParse("oklch(0.65 0.15 270 / )").isEmpty());
        assertTrue(CssColor.tryParse("notacolor").isEmpty());
        assertTrue(CssColor.tryParse("color(display-p3 1 0 0)").isEmpty());
        assertTrue(CssColor.tryParse(null).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> CssColor.parse("oklch(0.65, 0.15, 270)"));
    }
}
