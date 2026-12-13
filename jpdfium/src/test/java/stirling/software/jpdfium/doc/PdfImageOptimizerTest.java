package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.lang.foreign.MemorySegment;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.panama.NativeRuntime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.abort;

/** Pins {@link PdfImageOptimizer#unpackPixels} and the native kernel to identical output. */
class PdfImageOptimizerTest {

    // Ungated: the Java fallback must stay bit-exact when the native kernel is absent or stubbed.
    @Test
    void javaFallbackUnpacksGrayRgbAndCmyk() {
        int[] out = new int[3];
        assertTrue(PdfImageOptimizer.unpackPixels(new byte[] {0x00, 0x7F, (byte) 0xFF}, 3, 1, out));
        assertArrayEquals(new int[] {0xFF000000, 0xFF7F7F7F, 0xFFFFFFFF}, out);

        int[] rgb = new int[2];
        assertTrue(PdfImageOptimizer.unpackPixels(
                new byte[] {0x11, 0x22, 0x33, 0x44, 0x55, 0x66}, 2, 3, rgb));
        assertArrayEquals(new int[] {0xFF112233, 0xFF445566}, rgb);

        int[] cmyk = new int[2];
        assertTrue(PdfImageOptimizer.unpackPixels(
                new byte[] {0, 0, 0, 0, 0, 0, 0, (byte) 0xFF}, 2, 4, cmyk));
        assertArrayEquals(new int[] {0xFFFFFFFF, 0xFF000000}, cmyk);

        assertFalse(PdfImageOptimizer.unpackPixels(new byte[2], 2, 2, new int[2]));
    }

    // --- Content-adaptive JPEG quality, ungated pure-Java census/guard. ---

    private static int clamp255(int v) { return Math.max(0, Math.min(255, v)); }

    private static BufferedImage smoothPhoto(int w, int h) {
        Random r = new Random(7);
        BufferedImage im = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            double fx = x / (double) w;
            double fy = y / (double) h;
            int red = clamp255((int) (128 + 90 * Math.sin(fx * 6.28 * 2 + fy * 3) + r.nextInt(7) - 3));
            int green = clamp255((int) (128 + 80 * Math.cos(fy * 6.28 * 2 - fx * 2) + r.nextInt(7) - 3));
            int blue = clamp255((int) (140 + 70 * Math.sin((fx + fy) * 6.28) + r.nextInt(7) - 3));
            im.setRGB(x, y, red << 16 | green << 8 | blue);
        }
        return im;
    }

    private static BufferedImage noisyPhoto(int w, int h) {
        Random r = new Random(7);
        BufferedImage im = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int red = clamp255(x * 255 / w + r.nextInt(49) - 24);
            int green = clamp255(y * 255 / h + r.nextInt(49) - 24);
            int blue = clamp255((x + y) * 127 / (w + h) + 64 + r.nextInt(49) - 24);
            im.setRGB(x, y, red << 16 | green << 8 | blue);
        }
        return im;
    }

    private static BufferedImage flatBlocks(int w, int h) {
        BufferedImage im = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = im.createGraphics();
        int[] cols = {0x2040A0, 0xC03020, 0x2A9A4E, 0xE8A020, 0xFFFFFF, 0x303030};
        int i = 0;
        for (int by = 0; by < 4; by++) for (int bx = 0; bx < 4; bx++) {
            g.setColor(new Color(cols[i++ % cols.length]));
            g.fillRect(bx * w / 4, by * h / 4, w / 4, h / 4);
        }
        g.dispose();
        return im;
    }

    private static BufferedImage textShot(int w, int h) {
        BufferedImage im = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = im.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        g.setColor(Color.BLACK);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 20));
        Random r = new Random(3);
        for (int y = 80; y < h; y += 30) {
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < 60; i++) s.append((char) ('a' + r.nextInt(26)));
            g.drawString(s.toString(), 20, y);
        }
        g.dispose();
        return im;
    }

    private static BufferedImage gradient(int w, int h) {
        BufferedImage im = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            im.setRGB(x, y, (x * 255 / w) << 16 | (y * 255 / h) << 8 | ((x + y) * 127 / (w + h)));
        }
        return im;
    }

    // Only photo-like census results may drop below the nominal quality; graphics
    // (few sampled colours / sharp edges / flat area) keep it exactly.
    @Test
    void adaptiveQualityLowersOnlyPhotoLikeContent() {
        assertEquals(60, PdfImageOptimizer.adaptiveJpegQuality(smoothPhoto(640, 640), 75));
        assertEquals(60, PdfImageOptimizer.adaptiveJpegQuality(noisyPhoto(640, 640), 75));
        assertEquals(75, PdfImageOptimizer.adaptiveJpegQuality(flatBlocks(640, 640), 75));
        assertEquals(75, PdfImageOptimizer.adaptiveJpegQuality(textShot(640, 640), 75));
        assertEquals(75, PdfImageOptimizer.adaptiveJpegQuality(gradient(640, 640), 75));
    }

    @Test
    void adaptiveQualityDropIsBounded() {
        BufferedImage photo = smoothPhoto(640, 640);
        assertEquals(75, PdfImageOptimizer.adaptiveJpegQuality(photo, 90));
        assertEquals(85, PdfImageOptimizer.adaptiveJpegQuality(photo, 100));
        assertEquals(45, PdfImageOptimizer.adaptiveJpegQuality(photo, 50));
        assertEquals(45, PdfImageOptimizer.adaptiveJpegQuality(photo, 45));
        assertEquals(40, PdfImageOptimizer.adaptiveJpegQuality(photo, 40));
        assertEquals(75, PdfImageOptimizer.adaptiveJpegQuality(null, 75));
        assertEquals(75, PdfImageOptimizer.adaptiveJpegQuality(
                new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), 75));
    }

    private static byte[] jpegBytes(BufferedImage im, float quality) throws Exception {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageWriteParam param = writer.getDefaultWriteParam();
        param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        param.setCompressionQuality(quality);
        try (MemoryCacheImageOutputStream os = new MemoryCacheImageOutputStream(out)) {
            writer.setOutput(os);
            writer.write(null, new IIOImage(im, null, null), param);
        }
        writer.dispose();
        return out.toByteArray();
    }

    // The trial-encode guard is the equal-distortion proof: the photo candidate at
    // q60 stays within tolerance of q75, the text candidate does not.
    @Test
    void distortionGuardAcceptsPhotoCandidateAndRejectsGraphicsCandidate() throws Exception {
        BufferedImage photo = smoothPhoto(640, 640);
        assertTrue(PdfImageOptimizer.distortionWithinTolerance(
                photo, jpegBytes(photo, 0.75f), jpegBytes(photo, 0.60f)));
        BufferedImage text = textShot(640, 640);
        assertFalse(PdfImageOptimizer.distortionWithinTolerance(
                text, jpegBytes(text, 0.75f), jpegBytes(text, 0.60f)));
        assertFalse(PdfImageOptimizer.distortionWithinTolerance(
                photo, jpegBytes(photo, 0.75f), new byte[] {1, 2, 3}));
    }

    // Gated: the native symbol returns -99 against the stub, so nativeUnpack returns false there.
    @Test
    @EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
    void nativeUnpackMatchesJavaForGrayRgbAndCmyk() {
        Random rnd = new Random(0x5EED);
        int width = 41;
        int height = 23;
        int pixels = width * height;
        for (int channels : new int[] {1, 3, 4}) {
            byte[] data = new byte[pixels * channels];
            rnd.nextBytes(data);
            int[] expected = new int[pixels];
            assertTrue(PdfImageOptimizer.unpackPixels(data, pixels, channels, expected));

            int[] actual = new int[pixels];
            int format = channels == 1 ? 1 : channels == 3 ? 2 : 3;
            boolean ok = PdfImageOptimizer.nativeUnpack(
                    MemorySegment.ofArray(data), width, height, (long) width * channels,
                    format, actual, pixels);
            if (!NativeRuntime.isFull()) {
                abort("stub natives: unpack kernel unavailable");
            }
            assertTrue(ok, "native unpack failed, channels=" + channels);
            assertArrayEquals(expected, actual, "channels=" + channels);
        }

        // Padded row stride must be honoured (rows advance by src_stride, not width*channels).
        int w = 5;
        int h = 2;
        int stride = w * 3 + 7;
        byte[] padded = new byte[stride * h];
        rnd.nextBytes(padded);
        byte[] tight = new byte[w * h * 3];
        for (int y = 0; y < h; y++) {
            System.arraycopy(padded, y * stride, tight, y * w * 3, w * 3);
        }
        int[] exp = new int[w * h];
        assertTrue(PdfImageOptimizer.unpackPixels(tight, w * h, 3, exp));
        int[] got = new int[w * h];
        boolean ok = PdfImageOptimizer.nativeUnpack(
                MemorySegment.ofArray(padded), w, h, stride, 2, got, w * h);
        if (!NativeRuntime.isFull()) {
            abort("stub natives: unpack kernel unavailable");
        }
        assertTrue(ok, "native unpack failed, padded stride");
        assertArrayEquals(exp, got, "padded stride");
    }

    // JPEG originals are re-encoded as JPEG (not flate RGB) when a quality is supplied.
    @Test
    @EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
    void jpegOriginalsAreReencodedAsJpegWhenDownsampled() throws Exception {
        URL url = PdfImageOptimizerTest.class.getResource("/pdfs/general/irs_1099m.pdf");
        assertNotNull(url, "irs_1099m.pdf test resource missing");
        Path src = Path.of(url.toURI());
        long originalSize = Files.size(src);
        try (PdfDocument doc = PdfDocument.open(src)) {
            // dpi=1 forces every image through the downsample path, so the JPEG branch
            // (re-encode through FPDFImageObj_LoadJpegFileInline) actually runs.
            int rewritten = PdfImageOptimizer.optimize(doc, 1, 60);
            assertTrue(rewritten > 0, "expected at least one image to be rewritten");
            byte[] out = doc.saveBytes();
            assertTrue(out.length > 0, "optimized document must serialize");
            // The input holds one JPEG image; the JPEG branch must keep it a JPEG stream
            // rather than falling back to flate-compressed RGB.
            assertTrue(new String(out, StandardCharsets.ISO_8859_1)
                            .contains("DCTDecode"),
                    "rewritten image must stay a DCTDecode (JPEG) stream");
            assertTrue(out.length <= originalSize,
                    "JPEG re-encode must not inflate the file: "
                            + out.length + " > " + originalSize);
            try (PdfDocument reopened = PdfDocument.open(out)) {
                assertTrue(reopened.pageCount() > 0, "output must still be a valid PDF");
            }
        }
    }
}
