package stirling.software.jpdfium;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import stirling.software.jpdfium.doc.RenderOptions;
import stirling.software.jpdfium.model.ColorType;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Render-fidelity regression tests (differential hunt vs MuPDF).
 *
 * <p>The native raster floors scaled page sizes (595.28pt A4 at 72dpi renders
 * 595x841, MuPDF ceils to 596x842 - that native convention is documented, not
 * changed here), but the Java-side combiners must agree with the pages they
 * stitch/render: PdfRenderer combined-size rounding and RenderOptions
 * rounding each produced a one-pixel mismatch on fractional-size pages.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class RenderFidelityTest {

    private static final float A4_W = 595.28f;
    private static final float A4_H = 841.89f;

    /** Full-bleed DeviceRGB orange (1, 0.5, 0) page at A4 size. */
    private static byte[] fractionalOrangePage() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(A4_W, A4_H));
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.setNonStrokingColor(1f, 0.5f, 0f);
                cs.addRect(0, 0, A4_W, A4_H);
                cs.fill();
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    @Test
    void combinedImageUsesActualRasterSizeForFractionalPage() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fractionalOrangePage())) {
            BufferedImage single;
            try (PdfPage page = doc.page(0)) {
                single = page.renderImage(72, ColorType.RGB);
            }
            // Native floor: floor(595.28) x floor(841.89), not rounded 595x842.
            assertEquals(595, single.getWidth());
            assertEquals(841, single.getHeight());

            BufferedImage combined = new PdfRenderer(doc).renderCombinedImage(72f, ColorType.RGB);
            assertEquals(single.getWidth(), combined.getWidth(), "combined width must match the rendered page");
            assertEquals(single.getHeight(), combined.getHeight(),
                    "combined height must match the rendered page (no stray white row from rounding)");
            // Full-bleed fill reaches the last pixel: no white padding row/column.
            assertEquals(0xFF8000, combined.getRGB(combined.getWidth() - 1, combined.getHeight() - 1) & 0xFFFFFF);
            assertEquals(0xFF8000, combined.getRGB(0, 0) & 0xFFFFFF);
        }
    }

    @Test
    void renderOptionsMatchesNativeRasterSize() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fractionalOrangePage());
             PdfPage page = doc.page(0)) {
            BufferedImage img = RenderOptions.builder().dpi(72).build()
                    .render(page.rawHandleForRead(), page.size().width(), page.size().height());
            assertEquals(595, img.getWidth());
            assertEquals(841, img.getHeight());
        }
    }

    @Test
    void fixedShapePixelsWithinToleranceAcrossRenderPaths() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fractionalOrangePage());
             PdfPage page = doc.page(0)) {
            BufferedImage fast = page.renderImage(72);
            BufferedImage slow = page.renderImage(72, ColorType.RGB);
            assertEquals(fast.getWidth(), slow.getWidth());
            assertEquals(fast.getHeight(), slow.getHeight());
            int maxDiff = 0;
            for (int y = 0; y < fast.getHeight(); y++) {
                for (int x = 0; x < fast.getWidth(); x++) {
                    int a = fast.getRGB(x, y);
                    int b = slow.getRGB(x, y);
                    maxDiff = Math.max(maxDiff, Math.abs(((a >> 16) & 0xFF) - ((b >> 16) & 0xFF)));
                    maxDiff = Math.max(maxDiff, Math.abs(((a >> 8) & 0xFF) - ((b >> 8) & 0xFF)));
                    maxDiff = Math.max(maxDiff, Math.abs((a & 0xFF) - (b & 0xFF)));
                }
            }
            assertTrue(maxDiff <= 2, "fast/slow render paths diverge by " + maxDiff);

            int centre = fast.getRGB(fast.getWidth() / 2, fast.getHeight() / 2);
            assertEquals(255, (centre >> 16) & 0xFF, 2);
            assertEquals(128, (centre >> 8) & 0xFF, 2);
            assertEquals(0, centre & 0xFF, 2);
        }
    }

    @Test
    void grayOfFixedShapeMatchesRoundedLuma() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fractionalOrangePage());
             PdfPage page = doc.page(0)) {
            BufferedImage rgb = page.renderImage(72, ColorType.RGB);
            BufferedImage gray = page.renderImage(72, ColorType.GRAY);
            int x = rgb.getWidth() / 2;
            int y = rgb.getHeight() / 2;
            int p = rgb.getRGB(x, y);
            int expected = (((p >> 16) & 0xFF) * 77 + ((p >> 8) & 0xFF) * 150 + (p & 0xFF) * 29 + 128) >> 8;
            // Raw gray sample: getRGB gamma-expands through the gray colour space.
            int actual = ((java.awt.image.DataBufferByte) gray.getRaster().getDataBuffer()).getData()[y * gray.getWidth() + x] & 0xFF;
            assertEquals(expected, actual, 1);
        }
    }
}
