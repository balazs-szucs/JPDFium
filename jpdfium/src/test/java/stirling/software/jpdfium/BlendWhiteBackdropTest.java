package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.model.ColorType;
import stirling.software.jpdfium.model.ImageFormat;
import stirling.software.jpdfium.model.RenderResult;

/**
 * Opaque renders must not blend against a white-filled bitmap.
 *
 * <p>The fixture (also in {@code synth/blend-white-backdrop/input.pdf}, byte-identical;
 * oracle renders there from MuPDF and Poppler) paints blend-mode rectangles over an
 * empty page area. A page's backdrop starts transparent, so e.g. Screen green over
 * empty stays green. Filling the bitmap white before rendering made it come out
 * white, and Difference green come out magenta. Expected cells below are the
 * MuPDF/Poppler pixels, sampled at cell centres at 72 DPI.
 */
class BlendWhiteBackdropTest {

    private static final Path FIXTURE =
            Path.of("src/test/resources/pdfs/general/blend-white-backdrop.pdf");

    // PDF points of cell centres: A(50,150) B(150,150) C(50,50) D(150,50).
    private static final int[][] CELLS = {{50, 150}, {150, 150}, {50, 50}, {150, 50}};

    private static void assertCell(BufferedImage img, int cell, int r, int g, int b) {
        int[] c = CELLS[cell];
        int px = c[0];
        int py = img.getHeight() - 1 - c[1];
        int rgb = img.getRGB(px, py);
        String where = "cell " + "ABCD".charAt(cell);
        assertWithin(where + " R", r, (rgb >> 16) & 0xFF);
        assertWithin(where + " G", g, (rgb >> 8) & 0xFF);
        assertWithin(where + " B", b, rgb & 0xFF);
    }

    private static void assertWithin(String what, int expected, int actual) {
        assertTrue(
                Math.abs(expected - actual) <= 2,
                what + ": expected " + expected + " got " + actual);
    }

    private static void assertPage1(BufferedImage img) {
        assertEquals(200, img.getWidth());
        assertEquals(200, img.getHeight());
        assertCell(img, 0, 0, 255, 0); // Screen green over empty
        assertCell(img, 1, 255, 255, 0); // Screen green over red
        assertCell(img, 2, 0, 255, 0); // Difference green over empty
        assertCell(img, 3, 0, 0, 255); // Overlay blue over empty
    }

    private static void assertPage2(BufferedImage img) {
        assertCell(img, 0, 0, 255, 0); // Multiply green over empty
        assertCell(img, 1, 0, 0, 255); // Lighten blue over empty
        assertCell(img, 2, 0, 255, 0); // SoftLight green over empty
        assertCell(img, 3, 255, 255, 0); // ColorDodge yellow over empty
    }

    @Test
    void opaqueRenderBlendsAgainstTransparentBackdrop() throws Exception {
        try (PdfDocument doc = PdfDocument.open(FIXTURE);
                PdfPage p1 = doc.page(0);
                PdfPage p2 = doc.page(1)) {
            assertPage1(p1.renderImage(72));
            assertPage2(p2.renderImage(72));
        }
    }

    @Test
    void rendererAndEncodedPathsAgree() throws Exception {
        try (PdfDocument doc = PdfDocument.open(FIXTURE)) {
            assertPage1(doc.renderer().renderImageWithDPI(0, 72, ColorType.RGB));
            byte[] png = doc.renderer().renderToBytes(0, 72, ImageFormat.PNG, ColorType.RGB);
            BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(png));
            assertPage1(decoded);
            assertPage2(doc.renderer().renderImageWithDPI(1, 72, ColorType.RGB));
        }
    }

    @Test
    void transparentRenderKeepsAlphaAndOpaqueRenderIsFullyOpaque() throws Exception {
        try (PdfDocument doc = PdfDocument.open(FIXTURE);
                PdfPage page = doc.page(0)) {
            BufferedImage transparent = page.renderImage(72, true);
            assertCell(transparent, 0, 0, 255, 0);
            assertEquals(0, (transparent.getRGB(0, 0) >>> 24) & 0xFF, "corner alpha");

            RenderResult opaque = page.renderAt(72);
            for (int i = 0; i < opaque.width() * opaque.height(); i++) {
                assertEquals(255, opaque.rgba()[i * 4 + 3] & 0xFF, "opaque alpha at pixel " + i);
            }
        }
    }
}
