package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import stirling.software.jpdfium.doc.PdfFormRenderer;
import stirling.software.jpdfium.model.FlattenMode;

/**
 * Appearance-less AcroForm widgets (synth fixture, no {@code /AP} on any
 * widget): the default render and the form renderer must paint the field
 * values the way MuPDF does, and flattening must bake the text/choice
 * values instead of dropping them. Regression coverage for
 * {@code PdfPage.renderImage} routing through {@code FPDF_FFLDraw} and for
 * {@code /NeedAppearances} / missing-appearance regeneration before flatten.
 *
 * <p>Integration-gated: requires the real PDFium native (the stub has no
 * form environment).
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class FormAppearanceGenerationTest {

    // Rects (PDF points, y-up) in the 400x400 fixture page; see
    // src/test/resources/pdfs/apless-form/README.md.
    private static final double[] TX = {50, 300, 250, 324};
    private static final double[] CHECKBOX = {50, 260, 70, 280};
    private static final double[] RADIO_ON = {90, 220, 110, 240};
    private static final double[] COMBO = {50, 170, 250, 194};

    private static Path resource(String name) throws Exception {
        var url = FormAppearanceGenerationTest.class.getResource("/pdfs/apless-form/" + name);
        assertNotNull(url, name + " test resource missing");
        return Path.of(url.toURI());
    }

    private static int darkInk(BufferedImage image, double[] rect) {
        double scale = image.getHeight() / 400.0;
        int x0 = (int) (rect[0] * scale), x1 = (int) (rect[2] * scale);
        int yTop = (int) ((400 - rect[3]) * scale), yBot = (int) ((400 - rect[1]) * scale);
        int dark = 0;
        for (int y = yTop; y < yBot && y < image.getHeight(); y++) {
            for (int x = x0; x < x1 && x < image.getWidth(); x++) {
                int rgb = image.getRGB(x, y) & 0xFFFFFF;
                if (((rgb >> 16) & 255) < 100 && ((rgb >> 8) & 255) < 100 && (rgb & 255) < 100) dark++;
            }
        }
        return dark;
    }

    private static int nonWhite(BufferedImage image, double[] rect) {
        double scale = image.getHeight() / 400.0;
        int x0 = (int) (rect[0] * scale), x1 = (int) (rect[2] * scale);
        int yTop = (int) ((400 - rect[3]) * scale), yBot = (int) ((400 - rect[1]) * scale);
        int count = 0;
        for (int y = yTop; y < yBot && y < image.getHeight(); y++) {
            for (int x = x0; x < x1 && x < image.getWidth(); x++) {
                if ((image.getRGB(x, y) & 0xFFFFFF) != 0xFFFFFF) count++;
            }
        }
        return count;
    }

    private static void assertWidgetsPainted(BufferedImage image, String route) {
        assertTrue(darkInk(image, TX) > 50,
                route + " must paint the AP-less text value, ink=" + darkInk(image, TX));
        assertTrue(darkInk(image, COMBO) > 10,
                route + " must paint the AP-less combo value, ink=" + darkInk(image, COMBO));
        assertTrue(nonWhite(image, CHECKBOX) > 0,
                route + " must paint the AP-less checkbox");
        assertTrue(nonWhite(image, RADIO_ON) > 0,
                route + " must paint the AP-less selected radio widget");
    }

    @Test
    void defaultRenderPaintsWidgetsWithoutAppearances() throws Exception {
        for (String variant : new String[]{"apless-needapp-true.pdf", "apless-needapp-false.pdf"}) {
            try (PdfDocument doc = PdfDocument.open(resource(variant));
                 PdfPage page = doc.page(0)) {
                assertWidgetsPainted(page.renderImage(72), "default renderImage (" + variant + ")");
            }
        }
    }

    @Test
    void formRendererPaintsWidgetsWithoutAppearances() throws Exception {
        try (PdfDocument doc = PdfDocument.open(resource("apless-needapp-true.pdf"))) {
            assertWidgetsPainted(PdfFormRenderer.renderPage(doc, 0, 72).toBufferedImage(),
                    "PdfFormRenderer");
        }
    }

    @Test
    void flattenBakesValuesWithoutAppearances() throws Exception {
        for (String variant : new String[]{"apless-needapp-true.pdf", "apless-needapp-false.pdf"}) {
            byte[] flattened;
            try (PdfDocument doc = PdfDocument.open(resource(variant))) {
                doc.flatten(FlattenMode.ANNOTATIONS, 72);
                flattened = doc.saveBytes();
            }
            try (PdfDocument doc = PdfDocument.open(flattened);
                 PdfPage page = doc.page(0)) {
                String text = page.extractText();
                assertTrue(text.contains("HELLOAPLESS") && text.contains("Beta"),
                        variant + ": flatten must bake /V, text=" + text);
                assertTrue(darkInk(page.renderImage(72), TX) > 50,
                        variant + ": flattened text value must stay visible");
            }
        }
    }
}
