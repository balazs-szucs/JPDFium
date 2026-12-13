package stirling.software.jpdfium.doc;

import java.awt.image.BufferedImage;
import java.io.File;
import java.net.URL;
import java.nio.file.Path;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfRenderer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression tests: glyphs extending beyond the declared FontBBox
 * (overshoot accents/diacritics, descenders, side bearings) must not be
 * clipped by either renderer. FontBBox is descriptive metadata, not a
 * clip rectangle, MuPDF, Poppler and Ghostscript all paint the full
 * outline. These synth PDFs declare a deliberately tiny FontBBox; if
 * rendering ever starts clipping to it, the overflow pixels asserted
 * here (in PDFium and in the PDFBox comparator) disappear.
 *
 * <p>See {@code src/test/resources/synth/glyphbbox/README.txt} for the
 * exact geometry of both fixtures.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class GlyphFontBBoxOverflowTest {

    private static final String TYPE3 = "/synth/glyphbbox/type3-overflow.pdf";
    private static final String TTF = "/synth/glyphbbox/ttf-overflow.pdf";

    // PDF coordinates are bottom-left origin; images are flipped vertically.
    private static int pixelAt(BufferedImage img, int x, int yPdf) {
        return img.getRGB(x, img.getHeight() - 1 - yPdf);
    }

    private static void assertPixel(String what, BufferedImage img, int x, int yPdf,
                                    int r, int g, int b) {
        int rgb = pixelAt(img, x, yPdf);
        assertEquals(r, (rgb >> 16) & 0xff, what + " red channel");
        assertEquals(g, (rgb >> 8) & 0xff, what + " green channel");
        assertEquals(b, rgb & 0xff, what + " blue channel");
    }

    /** Count strongly-red pixels (text colour of ttf-overflow.pdf) in a PDF-coord box. */
    private static int redPixels(BufferedImage img, int x0, int x1, int y0, int y1) {
        int count = 0;
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                int rgb = pixelAt(img, x, y);
                int r = (rgb >> 16) & 0xff;
                int g = (rgb >> 8) & 0xff;
                int b = rgb & 0xff;
                if (r > 150 && g < 120 && b < 120) {
                    count++;
                }
            }
        }
        return count;
    }

    private static File fixture(String resource) throws Exception {
        URL url = GlyphFontBBoxOverflowTest.class.getResource(resource);
        assertNotNull(url, resource + " test resource missing");
        return Path.of(url.toURI()).toFile();
    }

    private static BufferedImage renderPdfium(File file) throws Exception {
        try (PdfDocument doc = PdfDocument.open(file.toPath())) {
            return new PdfRenderer(doc).renderImageWithDPI(0, 72);
        }
    }

    private static BufferedImage renderPdfBox(File file) throws Exception {
        try (PDDocument doc = Loader.loadPDF(file)) {
            return new PDFRenderer(doc).renderImageWithDPI(0, 72);
        }
    }

    private static void assertType3OverflowPainted(String renderer, BufferedImage img) {
        assertEquals(400, img.getWidth(), renderer + " width");
        assertEquals(400, img.getHeight(), renderer + " height");
        // Body inside FontBBox [0 0 500 500]: black rect x150..200, y150..200.
        assertPixel(renderer + " type3 body", img, 175, 175, 0, 0, 0);
        // Top accent beyond yMax=500: blue rect y230..250.
        assertPixel(renderer + " type3 top overflow", img, 175, 240, 0, 0, 255);
        // Right overshoot beyond xMax=500: green rect x230..250.
        assertPixel(renderer + " type3 right overflow", img, 240, 175, 0, 255, 0);
        // Left overshoot below xMin=0: magenta rect x130..150.
        assertPixel(renderer + " type3 left overflow", img, 140, 175, 255, 0, 255);
        // Bottom overshoot below yMin=0: yellow rect y120..140.
        assertPixel(renderer + " type3 bottom overflow", img, 175, 130, 255, 255, 0);
    }

    @Test
    void type3GlyphBeyondFontBBoxIsNotClipped() throws Exception {
        File file = fixture(TYPE3);
        assertType3OverflowPainted("PDFium", renderPdfium(file));
        assertType3OverflowPainted("PDFBox", renderPdfBox(file));
    }

    private static void assertTtfOverflowPainted(String renderer, BufferedImage img) {
        // Descriptor FontBBox claims [0 0 100 100]; at 100pt from baseline
        // (60,80) clipping would keep only x60..70, y80..90 of "ÂAg".
        // Circumflex accent of Â lives around y155..173 (yMax 928/1000em):
        int accent = redPixels(img, 70, 130, 110, 185);
        assertTrue(accent > 400,
                renderer + " circumflex accent above FontBBox yMax clipped? red px=" + accent);
        // Apex of 'A' (second glyph, yMax 729/1000em -> y~153):
        int apex = redPixels(img, 130, 195, 95, 170);
        assertTrue(apex > 600,
                renderer + " cap-height apex above FontBBox clipped? red px=" + apex);
        // Descender of 'g' below baseline (yMin -208/1000em -> y~59):
        int descender = redPixels(img, 195, 260, 50, 78);
        assertTrue(descender > 150,
                renderer + " descender below baseline clipped? red px=" + descender);
        // Sanity: paint inside the claimed bbox exists too.
        int inside = redPixels(img, 60, 130, 80, 90);
        assertTrue(inside > 100,
                renderer + " low strip inside FontBBox missing? red px=" + inside);
    }

    @Test
    void embeddedTrueTypeGlyphBeyondFontBBoxIsNotClipped() throws Exception {
        File file = fixture(TTF);
        assertTtfOverflowPainted("PDFium", renderPdfium(file));
        assertTtfOverflowPainted("PDFBox", renderPdfBox(file));
    }
}
