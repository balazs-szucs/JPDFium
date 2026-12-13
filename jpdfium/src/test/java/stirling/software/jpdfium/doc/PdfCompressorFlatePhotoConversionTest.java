package stirling.software.jpdfium.doc;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Random;

import stirling.software.jpdfium.PdfDocument;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Clear-win conversion of lossless image streams: a photographic FlateDecode
 * image far below every resize/DPI threshold is still converted to JPEG when
 * {@code convertPngToJpeg} is set and the JPEG is at most half its current
 * encoded stream, while an already-good JPEG stays untouched without explicit
 * opt-in and an already-efficient lossless screenshot stays lossless.
 * Pages are sized one image pixel per PDF point (72 DPI effective), so no
 * image below is ever downsampled by the thresholds used here.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfCompressorFlatePhotoConversionTest {

    private static BufferedImage smoothPhoto(int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Random rnd = new Random(1234);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int r = x * 255 / width;
                int g = y * 255 / height;
                int b = (x + y) * 255 / (width + height);
                int n = rnd.nextInt(7) - 3;
                int argb = 0xFF000000 | (clamp(r + n) << 16) | (clamp(g + n / 2) << 8) | clamp(b - n);
                image.setRGB(x, y, argb);
            }
        }
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            for (int i = 0; i < 25; i++) {
                g.setColor(new Color(rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256)));
                g.fillOval(rnd.nextInt(width - 80), rnd.nextInt(height - 80),
                        40 + rnd.nextInt(80), 30 + rnd.nextInt(50));
            }
        } finally {
            g.dispose();
        }
        return image;
    }

    private static BufferedImage gradientOnly(int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Random rnd = new Random(99);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int r = x * 255 / width;
                int g = y * 255 / height;
                int b = (x + y) * 255 / (width + height);
                int n = rnd.nextInt(3) - 1;
                image.setRGB(x, y,
                        0xFF000000 | (clamp(r + n) << 16) | (clamp(g + n) << 8) | clamp(b - n));
            }
        }
        return image;
    }

    private static BufferedImage screenshot(int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, width, height);
            g.setColor(Color.BLACK);
            Random rnd = new Random(7);
            for (int y = 20; y < height - 20; y += 18) {
                int x = 20;
                while (x < width - 60) {
                    int len = 20 + rnd.nextInt(80);
                    g.fillRect(x, y, len, 8);
                    x += len + 12;
                }
            }
            g.setColor(Color.RED);
            g.fillRect(0, 0, width, 12);
            g.setColor(Color.BLUE);
            g.fillRect(100, 100, 200, 120);
        } finally {
            g.dispose();
        }
        return image;
    }

    private static int clamp(int v) {
        return Math.max(0, Math.min(255, v));
    }

    private static byte[] save(PDDocument doc) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        doc.save(out);
        return out.toByteArray();
    }

    private static void addImagePage(PDDocument doc, PDImageXObject img, int width, int height)
            throws Exception {
        PDPage page = new PDPage(new PDRectangle(width, height));
        doc.addPage(page);
        try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
            cs.drawImage(img, 0, 0);
        }
    }

    private static byte[] losslessPdf(BufferedImage image) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            addImagePage(doc, LosslessFactory.createFromImage(doc, image),
                    image.getWidth(), image.getHeight());
            return save(doc);
        }
    }

    private static byte[] jpegPdf(BufferedImage image, float quality) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            addImagePage(doc, JPEGFactory.createFromImage(doc, image, quality),
                    image.getWidth(), image.getHeight());
            return save(doc);
        }
    }

    private static boolean hasJpeg(byte[] pdf) {
        return new String(pdf, StandardCharsets.ISO_8859_1).contains("DCTDecode");
    }

    private static double meanAbsDiff(byte[] beforePdf, byte[] afterPdf) throws Exception {
        try (PdfDocument before = PdfDocument.open(beforePdf);
             PdfDocument after = PdfDocument.open(afterPdf)) {
            BufferedImage a = before.renderImage(0, 72);
            BufferedImage b = after.renderImage(0, 72);
            assertEquals(a.getWidth(), b.getWidth(), "decoded width must not change");
            assertEquals(a.getHeight(), b.getHeight(), "decoded height must not change");
            long sum = 0;
            long count = 0;
            for (int y = 0; y < a.getHeight(); y++) {
                for (int x = 0; x < a.getWidth(); x++) {
                    int pa = a.getRGB(x, y);
                    int pb = b.getRGB(x, y);
                    sum += Math.abs(((pa >> 16) & 0xFF) - ((pb >> 16) & 0xFF));
                    sum += Math.abs(((pa >> 8) & 0xFF) - ((pb >> 8) & 0xFF));
                    sum += Math.abs((pa & 0xFF) - (pb & 0xFF));
                    count += 3;
                }
            }
            return count == 0 ? 0.0 : (double) sum / count;
        }
    }

    @Test
    void flatePhotoBelowThresholdConvertsToJpegWhenMuchSmaller() throws Exception {
        byte[] input = losslessPdf(smoothPhoto(800, 600));
        assertFalse(hasJpeg(input), "fixture must start as a lossless (non-JPEG) stream");

        // Optimizer level: DPI 300 is above the page's 72 DPI, so nothing is
        // downsampled; the conversion alone must rewrite the image.
        try (PdfDocument doc = PdfDocument.open(input)) {
            assertEquals(1, PdfImageOptimizer.optimize(doc, 300, 90, 0, true, false, false),
                    "a Flate photo must convert to JPEG below the DPI threshold on a clear win");
            byte[] out = doc.saveBytes();
            assertTrue(hasJpeg(out), "converted photo must be a DCTDecode stream");
            assertTrue(out.length < input.length / 2,
                    "converted photo must be less than half the Flate size: "
                            + out.length + " vs " + input.length);
            assertTrue(meanAbsDiff(input, out) < 8.0,
                    "decoded photo must stay close to the original at q90");
        }

        // Compressor level: convertPngToJpeg without reencodeWithoutResize
        // previously left this image untouched (imagesOptimized=0).
        try (PdfDocument doc = PdfDocument.open(input)) {
            PdfCompressor.CompressResultWithBytes out = PdfCompressor.compress(doc,
                    CompressOptions.builder()
                            .imageQuality(90)
                            .maxImageDpi(300)
                            .convertPngToJpeg(true)
                            .preservationMode(PreservationMode.DESTRUCTIVE)
                            .build());
            assertEquals(1, out.result().imagesOptimized(),
                    "compressor must convert the below-threshold Flate photo: "
                            + out.result().warnings());
            assertTrue(out.bytes().length < input.length / 2,
                    "compressed output must be less than half the input");
            assertTrue(hasJpeg(out.bytes()), "compressed output must carry a JPEG stream");
        }
    }

    @Test
    void jpegOriginalBelowThresholdStaysUntouchedWithoutExplicitOptIn() throws Exception {
        byte[] input = jpegPdf(smoothPhoto(800, 600), 0.90f);
        assertTrue(hasJpeg(input), "fixture must start as a JPEG stream");

        try (PdfDocument doc = PdfDocument.open(input)) {
            assertEquals(0, PdfImageOptimizer.optimize(doc, 300, 90, 0, true, false, false),
                    "an already-good JPEG below threshold must not be re-encoded");
        }
        try (PdfDocument doc = PdfDocument.open(input)) {
            PdfCompressor.CompressResultWithBytes out = PdfCompressor.compress(doc,
                    CompressOptions.builder()
                            .imageQuality(90)
                            .maxImageDpi(300)
                            .convertPngToJpeg(true)
                            .preservationMode(PreservationMode.DESTRUCTIVE)
                            .build());
            assertEquals(0, out.result().imagesOptimized(),
                    "convertPngToJpeg alone must not re-encode an existing JPEG");
        }

        // The explicit opt-in still works for the same image.
        try (PdfDocument doc = PdfDocument.open(input)) {
            assertEquals(1, PdfImageOptimizer.optimize(doc, 300, 75, 0, true, false, true),
                    "explicit quality-only opt-in must still re-encode the JPEG");
            assertTrue(doc.saveBytes().length < input.length,
                    "opt-in re-encode at q75 must shrink the q90 JPEG");
        }
    }

    @Test
    void flateScreenshotStaysLosslessWhenJpegWouldNotWin() throws Exception {
        byte[] input = losslessPdf(screenshot(800, 600));
        assertFalse(hasJpeg(input), "fixture must start as a lossless stream");

        byte[] out;
        try (PdfDocument doc = PdfDocument.open(input)) {
            assertEquals(0, PdfImageOptimizer.optimize(doc, 300, 90, 0, true, false, false),
                    "a screenshot whose JPEG is larger must not be converted");
            out = doc.saveBytes();
        }
        assertFalse(hasJpeg(out), "screenshot must keep its lossless stream");
        assertEquals(0.0, meanAbsDiff(input, out), 0.0,
                "an untouched screenshot must decode pixel-for-pixel identical");
    }

    @Test
    void webPresetConvertsSmoothFlatePhotoWithinPreviewTolerance() throws Exception {
        byte[] input = losslessPdf(gradientOnly(800, 600));
        try (PdfDocument doc = PdfDocument.open(input)) {
            PdfCompressor.CompressResultWithBytes out = PdfCompressor.compress(doc,
                    CompressOptions.builder().preset(CompressPreset.WEB).build());
            assertEquals(1, out.result().imagesOptimized(),
                    "WEB must convert a smooth below-threshold Flate photo: "
                            + out.result().warnings());
            assertTrue(out.bytes().length < input.length / 2,
                    "WEB output must be less than half the Flate input");
            assertTrue(hasJpeg(out.bytes()), "WEB output must carry a JPEG stream");
            assertTrue(meanAbsDiff(input, out.bytes()) < 2.5,
                    "decoded WEB output must stay within the preview tolerance");
        }
    }
}
