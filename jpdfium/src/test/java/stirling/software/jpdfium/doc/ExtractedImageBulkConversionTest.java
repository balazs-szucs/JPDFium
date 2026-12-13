package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.Random;

import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.model.ColorSpaceType;
import stirling.software.jpdfium.model.Rect;

/**
 * Pixel-identity checks for {@link ExtractedImage#toBufferedImage()} against a
 * direct per-pixel reference implementing the legacy conversion loop.
 * Pure Java: no native runtime involved.
 */
class ExtractedImageBulkConversionTest {

    private static ExtractedImage image(int w, int h, int bpp, byte[] decoded) {
        return new ExtractedImage(0, 0, 0, w, h, bpp, ColorSpaceType.DEVICE_RGB,
                "FlateDecode", Rect.of(0, 0, w, h), null, decoded);
    }

    /** Reference: the pre-bulk per-pixel loop, verbatim semantics. */
    private static int expectedPixel(byte[] decoded, int w, int x, int y) {
        int stride = w * 4;
        if (y * stride + stride > decoded.length) {
            return 0; // untouched by the legacy loop (black, alpha 0)
        }
        int off = y * stride + x * 4;
        int b = decoded[off] & 0xFF;
        int g = decoded[off + 1] & 0xFF;
        int r = decoded[off + 2] & 0xFF;
        int a = (off + 3 < decoded.length) ? (decoded[off + 3] & 0xFF) : 255;
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static byte[] seededBgra(int pixels, long seed) {
        byte[] data = new byte[pixels * 4];
        Random rnd = new Random(seed);
        rnd.nextBytes(data);
        int[] alphas = {0, 1, 128, 254, 255};
        for (int i = 0; i < pixels; i++) {
            data[i * 4 + 3] = (byte) alphas[i % alphas.length];
        }
        return data;
    }

    @Test
    void tightBgraOddWidthsMatchPerPixelReference() {
        int[][] sizes = {{1, 1}, {3, 2}, {17, 5}, {63, 3}, {200, 2}};
        for (int[] wh : sizes) {
            int w = wh[0], h = wh[1];
            byte[] decoded = seededBgra(w * h, 42L + w * 100L + h);
            BufferedImage img = image(w, h, 32, decoded).toBufferedImage();
            assertEquals(BufferedImage.TYPE_INT_ARGB, img.getType(), w + "x" + h);
            int[] raw = ((DataBufferInt) img.getRaster().getDataBuffer()).getData();
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int expected = expectedPixel(decoded, w, x, y);
                    assertEquals(expected, raw[y * w + x], "raw " + w + "x" + h + " @ " + x + "," + y);
                    assertEquals(expected, img.getRGB(x, y), "getRGB " + w + "x" + h + " @ " + x + "," + y);
                }
            }
        }
    }

    @Test
    void shortPayloadKeepsLegacyPartialRowBehaviour() {
        // 3 bytes per pixel payload: the legacy stride-4 loop stops early.
        int w = 7, h = 4;
        byte[] decoded = new byte[w * h * 3];
        new Random(7).nextBytes(decoded);
        BufferedImage img = image(w, h, 32, decoded).toBufferedImage();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                assertEquals(expectedPixel(decoded, w, x, y), img.getRGB(x, y), "@ " + x + "," + y);
            }
        }
        // One byte short of the tight BGRA length: last row must stay untouched.
        int w2 = 5, h2 = 3;
        byte[] decoded2 = seededBgra(w2 * h2, 99L);
        byte[] shortByOne = new byte[decoded2.length - 1];
        System.arraycopy(decoded2, 0, shortByOne, 0, shortByOne.length);
        BufferedImage img2 = image(w2, h2, 32, shortByOne).toBufferedImage();
        for (int y = 0; y < h2; y++) {
            for (int x = 0; x < w2; x++) {
                assertEquals(expectedPixel(shortByOne, w2, x, y), img2.getRGB(x, y), "short @ " + x + "," + y);
            }
        }
    }

    @Test
    void grayControlUnchanged() {
        int w = 13, h = 6;
        byte[] gray = new byte[w * h];
        new Random(3).nextBytes(gray);
        BufferedImage img = image(w, h, 8, gray).toBufferedImage();
        assertEquals(BufferedImage.TYPE_BYTE_GRAY, img.getType());
        byte[] raw = ((java.awt.image.DataBufferByte) img.getRaster().getDataBuffer()).getData();
        assertEquals(gray.length, raw.length);
        for (int i = 0; i < gray.length; i++) {
            assertEquals(gray[i], raw[i], "gray byte " + i);
        }
    }
}
