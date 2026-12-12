package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import stirling.software.jpdfium.doc.PdfFormRenderer;
import stirling.software.jpdfium.model.RenderResult;

/**
 * Default {@link PdfPage#renderImage} must draw interactive form widgets,
 * matching MuPDF/PDFBox default renders. {@code FPDF_RenderPageBitmap} never
 * paints widgets (even with {@code FPDF_ANNOT}); without the form draw,
 * widget appearances are silently missing (e.g. a form-only page renders
 * completely blank). Documents without an AcroForm must fall back to the
 * plain render unchanged.
 *
 * <p>Integration-gated: requires the real PDFium native.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class RenderFormWidgetsTest {

    private static Path resource(String name) throws Exception {
        var url = RenderFormWidgetsTest.class.getResource("/pdfs/general/" + name);
        assertNotNull(url, name + " test resource missing");
        return Path.of(url.toURI());
    }

    private static double equalPixelShare(BufferedImage a, BufferedImage b) {
        assertEquals(a.getWidth(), b.getWidth(), "widths differ");
        assertEquals(a.getHeight(), b.getHeight(), "heights differ");
        long total = (long) a.getWidth() * a.getHeight();
        long equal = 0;
        for (int y = 0; y < a.getHeight(); y++) {
            for (int x = 0; x < a.getWidth(); x++) {
                int dr = Math.abs((a.getRGB(x, y) >> 16 & 0xFF) - (b.getRGB(x, y) >> 16 & 0xFF));
                int dg = Math.abs((a.getRGB(x, y) >> 8 & 0xFF) - (b.getRGB(x, y) >> 8 & 0xFF));
                int db = Math.abs((a.getRGB(x, y) & 0xFF) - (b.getRGB(x, y) & 0xFF));
                if (Math.max(dr, Math.max(dg, db)) <= 16) {
                    equal++;
                }
            }
        }
        return (double) equal / total;
    }

    @Test
    void defaultRenderDrawsFormWidgets() throws Exception {
        try (PdfDocument doc = PdfDocument.open(resource("all_form_fields.pdf"))) {
            BufferedImage plain;
            try (PdfPage page = doc.page(0)) {
                plain = page.renderImage(72);
            }
            RenderResult withWidgets = PdfFormRenderer.renderPage(doc, 0, 72);
            BufferedImage formRendered = withWidgets.toBufferedImage(false);
            double share = equalPixelShare(plain, formRendered);
            assertTrue(share > 0.99,
                    "default renderImage should draw widgets like PdfFormRenderer, equal share="
                            + share);
        }
    }

    @Test
    void nonFormDocumentRenderUnchanged() throws Exception {
        try (PdfDocument doc = PdfDocument.open(resource("basic-text.pdf"))) {
            BufferedImage plain;
            RenderResult at;
            try (PdfPage page = doc.page(0)) {
                plain = page.renderImage(72);
                at = page.renderAt(72);
            }
            assertEquals(at.width(), plain.getWidth());
            assertEquals(at.height(), plain.getHeight());
            double share = equalPixelShare(plain, at.toBufferedImage(false));
            assertTrue(share > 0.99,
                    "non-form document render must match the plain renderAt path, equal share="
                            + share);
        }
    }
}
