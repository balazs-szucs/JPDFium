package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.awt.image.BufferedImage;
import java.net.URL;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import stirling.software.jpdfium.doc.PdfBackground;

/**
 * Pixel-match gate: a PDF swatch filled with a CSS Color 4 color must render
 * to the exact bytes Chrome produces for the same color (measured headless
 * Chrome 158, {@code --force-color-profile=srgb}; see
 * {@code subagents/hf09-colors/fixtures/}). If oklch/lab/hwb were dropped, the
 * swatch would render as the page background instead (a full-range delta).
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class CssColorSwatchRenderTest {

    private Path minimalPdf() throws Exception {
        URL url = getClass().getResource("/pdfs/general/minimal.pdf");
        assertNotNull(url, "minimal.pdf fixture missing");
        return Path.of(url.toURI());
    }

    private static int rgbOf(BufferedImage img, int x, int y) {
        return img.getRGB(x, y) & 0xFFFFFF;
    }

    private void assertSwatch(String css, int expectedRgb) throws Exception {
        int argb = CssColor.parse(css);
        assertEquals(0xFF, argb >>> 24, "opaque expected for " + css);
        byte[] pdf;
        try (PdfDocument doc = PdfDocument.open(minimalPdf())) {
            PdfBackground.addColor(doc, 0, argb & 0xFFFFFF);
            pdf = doc.saveBytes();
        }
        try (PdfDocument rendered = PdfDocument.open(pdf)) {
            BufferedImage img = rendered.renderImage(0);
            // Sample away from any page content, at three corners of the page.
            int[][] points = {
                {4, 4},
                {img.getWidth() - 5, 4},
                {4, img.getHeight() - 5},
                {img.getWidth() - 5, img.getHeight() - 5}
            };
            for (int[] p : points) {
                assertEquals(
                        expectedRgb,
                        rgbOf(img, p[0], p[1]),
                        () -> css + " at (" + p[0] + "," + p[1] + ")");
            }
        }
    }

    @Test
    void oklchSwatchPixelMatchesChrome() throws Exception {
        assertSwatch("oklch(0.65 0.15 270)", 0x6C88EA);
    }

    @Test
    void labSwatchPixelMatchesChrome() throws Exception {
        assertSwatch("lab(51.2345% -13.6271 16.2401)", 0x6A805D);
    }

    @Test
    void hwbSwatchPixelMatchesChrome() throws Exception {
        assertSwatch("hwb(120 20% 30%)", 0x33B333);
    }
}
