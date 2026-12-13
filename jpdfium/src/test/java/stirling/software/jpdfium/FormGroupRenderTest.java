package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.doc.RenderOptions;
import stirling.software.jpdfium.model.RenderResult;

/**
 * Form XObject transparency groups must render against the correct backdrop.
 *
 * <p>Fixture {@code form-groups.pdf} (generator:
 * {@code subagents/jpformgroups/probes/gen_fixture.py}; expected pixels
 * are the MuPDF {@code mutool draw -r 72} oracle). Pages are 200x200pt,
 * sampled at 72 DPI:
 *
 * <ul>
 *   <li>0: non-isolated ({@code /I false}) group, Screen green, empty page.
 *       The group blends against the transparent page-group backdrop, so the
 *       result is green. A white-prefilled bitmap made this white.
 *   <li>1: isolated ({@code /I true}) group, Screen green, empty page: green.
 *   <li>2: non-isolated group, Screen green over a painted red page: yellow.
 *   <li>3: isolated group, Screen green over red: green.
 *   <li>4: ExtGState {@code /SMask} inside a form over blue: left green
 *       (mask luminosity 1), right blue (mask 0).
 *   <li>5: image {@code /SMask} inside an isolated group form over cyan:
 *       left red, right cyan.
 * </ul>
 */
class FormGroupRenderTest {

    private static final Path FIXTURE =
            Path.of("src/test/resources/pdfs/general/fd510-form-groups.pdf");

    private static final int NONISO_EMPTY = 0;
    private static final int ISO_EMPTY = 1;
    private static final int NONISO_RED = 2;
    private static final int ISO_RED = 3;
    private static final int SMASK_IN_FORM = 4;
    private static final int IMG_SMASK_IN_FORM = 5;

    private static void assertPixel(BufferedImage img, int xPt, int yPt, int r, int g, int b) {
        int rgb = img.getRGB(xPt, img.getHeight() - 1 - yPt);
        assertWithin("R at (" + xPt + "," + yPt + ")", r, (rgb >> 16) & 0xFF);
        assertWithin("G at (" + xPt + "," + yPt + ")", g, (rgb >> 8) & 0xFF);
        assertWithin("B at (" + xPt + "," + yPt + ")", b, rgb & 0xFF);
    }

    private static void assertWithin(String what, int expected, int actual) {
        assertTrue(Math.abs(expected - actual) <= 2, what + ": expected " + expected + " got " + actual);
    }

    @Test
    void nonIsolatedGroupOverEmptyPageBlendsAgainstTransparentBackdrop() throws Exception {
        try (PdfDocument doc = PdfDocument.open(FIXTURE); PdfPage page = doc.page(NONISO_EMPTY)) {
            // Opaque renders (BufferedImage, raw RGBA, and RenderOptions) must
            // all composite over white only after blending against transparency.
            assertPixel(page.renderImage(72, false), 100, 100, 0, 255, 0);
            assertPixel(page.renderImage(72), 100, 100, 0, 255, 0);

            RenderResult raw = page.renderAt(72);
            int off = (100 * raw.width() + 100) * 4;
            assertEquals(0, raw.rgba()[off] & 0xFF, "raw R");
            assertEquals(255, raw.rgba()[off + 1] & 0xFF, "raw G");
            assertEquals(0, raw.rgba()[off + 2] & 0xFF, "raw B");
            assertEquals(255, raw.rgba()[off + 3] & 0xFF, "opaque raw alpha");

            BufferedImage viaOptions =
                    RenderOptions.builder()
                            .dpi(72)
                            .build()
                            .render(page.rawHandle(), page.size().width(), page.size().height());
            assertPixel(viaOptions, 100, 100, 0, 255, 0);

            // Transparent render already behaved; it must stay transparent elsewhere.
            BufferedImage transparent = page.renderImage(72, true);
            assertPixel(transparent, 100, 100, 0, 255, 0);
            assertEquals(0, (transparent.getRGB(0, 0) >>> 24) & 0xFF, "corner alpha must stay 0");
        }
    }

    @Test
    void isolatedAndRedBackdropGroupControls() throws Exception {
        try (PdfDocument doc = PdfDocument.open(FIXTURE)) {
            try (PdfPage page = doc.page(ISO_EMPTY)) {
                assertPixel(page.renderImage(72, false), 100, 100, 0, 255, 0);
            }
            try (PdfPage page = doc.page(NONISO_RED)) {
                assertPixel(page.renderImage(72, false), 100, 100, 255, 255, 0);
            }
            try (PdfPage page = doc.page(ISO_RED)) {
                assertPixel(page.renderImage(72, false), 100, 100, 0, 255, 0);
                assertPixel(page.renderImage(72, true), 100, 100, 0, 255, 0);
            }
        }
    }

    @Test
    void softMaskInsideFormSurvives() throws Exception {
        try (PdfDocument doc = PdfDocument.open(FIXTURE)) {
            try (PdfPage page = doc.page(SMASK_IN_FORM)) {
                BufferedImage img = page.renderImage(72, false);
                assertPixel(img, 70, 100, 0, 255, 0);
                assertPixel(img, 130, 100, 0, 0, 255);
            }
            try (PdfPage page = doc.page(IMG_SMASK_IN_FORM)) {
                BufferedImage img = page.renderImage(72, false);
                assertPixel(img, 70, 100, 255, 0, 0);
                assertPixel(img, 130, 100, 0, 255, 255);
            }
        }
    }
}
