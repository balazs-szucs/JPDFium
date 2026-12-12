package stirling.software.jpdfium;

import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.model.Position;

import java.awt.image.BufferedImage;
import java.net.URL;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression test: an image watermark must actually draw pixels.
 * The applier previously created an empty image object and never set its
 * bitmap, so image watermarks rendered nothing at any opacity.
 */
class WatermarkImageTest {

    private static Path pdfPath() throws Exception {
        URL url = WatermarkImageTest.class.getResource("/pdfs/general/minimal.pdf");
        assertNotNull(url, "minimal.pdf test resource missing");
        return Path.of(url.toURI());
    }

    private static BufferedImage logo() {
        BufferedImage img = new BufferedImage(200, 100, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 100; y++) {
            for (int x = 0; x < 200; x++) {
                img.setRGB(x, y, x < 100 ? 0xFF0000 : 0x0000FF);
            }
        }
        return img;
    }

    @Test
    void imageWatermarkDrawsPixelsAtRequestedOpacity() throws Exception {
        try (PdfDocument doc = PdfDocument.open(pdfPath())) {
            Watermark wm = Watermark.image(logo())
                    .opacity(0.5f)
                    .position(Position.CENTER)
                    .scale(0.30f)
                    .build();
            WatermarkApplier.apply(doc, wm, Set.of(0));
            assertTrue(doc.isContentModified(), "image watermark must flag the document modified");

            BufferedImage rendered;
            try (PdfPage page = doc.page(0)) {
                rendered = page.renderImage(72);
            }
            int red = 0;
            int blue = 0;
            long redGreenSum = 0;
            for (int y = 0; y < rendered.getHeight(); y++) {
                for (int x = 0; x < rendered.getWidth(); x++) {
                    int px = rendered.getRGB(x, y);
                    int r = (px >> 16) & 0xFF;
                    int g = (px >> 8) & 0xFF;
                    int b = px & 0xFF;
                    if (r > 150 && r - g > 40) {
                        red++;
                        redGreenSum += g;
                    }
                    if (b > 120 && b - r > 40) {
                        blue++;
                    }
                }
            }
            assertTrue(red > 1000, "red half of image watermark missing from render: " + red + " px");
            assertTrue(blue > 1000, "blue half of image watermark missing from render: " + blue + " px");
            double meanGreen = (double) redGreenSum / red;
            assertTrue(meanGreen > 60 && meanGreen < 210,
                    "opacity 0.5 red over white should render pink (mean G ~127), got " + meanGreen);
        }
    }
}
