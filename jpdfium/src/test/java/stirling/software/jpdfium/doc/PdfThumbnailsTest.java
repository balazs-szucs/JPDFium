package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Pure unit tests for {@link PdfThumbnails} bulk bitmap decoding. */
class PdfThumbnailsTest {

    private static final int FMT_GRAY = 1;
    private static final int FMT_BGR = 2;
    private static final int FMT_BGRX = 3;
    private static final int FMT_BGRA = 4;

    @Test
    void decodesGrayWithPaddedStride() {
        int w = 3;
        int h = 2;
        int stride = 5;
        byte[] raw = new byte[stride * h];
        int[] values = {0, 128, 255, 17, 34, 51};
        for (int i = 0; i < raw.length; i++) {
            raw[i] = 0x7F;
        }
        raw[0] = 0;
        raw[1] = (byte) 128;
        raw[2] = (byte) 255;
        raw[5 + 0] = 17;
        raw[5 + 1] = 34;
        raw[5 + 2] = 51;

        int[] expected = new int[6];
        for (int i = 0; i < values.length; i++) {
            int v = values[i];
            expected[i] = 0xFF000000 | (v << 16) | (v << 8) | v;
        }
        assertPixels(PdfThumbnails.decodeBitmapToImage(raw, w, h, stride, FMT_GRAY), w, h, expected);
    }

    @Test
    void decodesBgrWithPaddedStride() {
        int w = 2;
        int h = 2;
        int stride = 10;
        byte[] raw = new byte[stride * h];
        for (int i = 0; i < raw.length; i++) {
            raw[i] = 0x55;
        }
        // Row 0 pixel 0: B=10 G=20 R=30; pixel 1: B=40 G=50 R=60.
        raw[0] = 10;
        raw[1] = 20;
        raw[2] = 30;
        raw[3] = 40;
        raw[4] = 50;
        raw[5] = 60;
        // Row 1 pixel 0: B=1 G=2 R=3; pixel 1: B=4 G=5 R=6.
        raw[10] = 1;
        raw[11] = 2;
        raw[12] = 3;
        raw[13] = 4;
        raw[14] = 5;
        raw[15] = 6;

        int[] expected = {
            0xFF1E140A, 0xFF3C3228,
            0xFF030201, 0xFF060504,
        };
        assertPixels(PdfThumbnails.decodeBitmapToImage(raw, w, h, stride, FMT_BGR), w, h, expected);
    }

    @Test
    void decodesBgraPreservingAlpha() {
        int w = 2;
        int h = 1;
        int stride = 12;
        byte[] raw = new byte[stride];
        // Pixel 0: B=9 G=8 R=7 A=0; pixel 1: B=255 G=128 R=1 A=0x7F.
        raw[0] = 9;
        raw[1] = 8;
        raw[2] = 7;
        raw[3] = 0;
        raw[4] = (byte) 255;
        raw[5] = (byte) 128;
        raw[6] = 1;
        raw[7] = 0x7F;

        int[] expected = {0x00070809, 0x7F0180FF};
        assertPixels(PdfThumbnails.decodeBitmapToImage(raw, w, h, stride, FMT_BGRA), w, h, expected);
    }

    @Test
    void decodesBgrxIgnoringPaddingAndForcingOpaqueAlpha() {
        int w = 2;
        int h = 1;
        int stride = 9;
        byte[] raw = new byte[stride];
        // Padding bytes deliberately opaque/zero; decoder must ignore both.
        raw[0] = 1;
        raw[1] = 2;
        raw[2] = 3;
        raw[3] = (byte) 0xFF;
        raw[4] = 4;
        raw[5] = 5;
        raw[6] = 6;
        raw[7] = 0;

        int[] expected = {0xFF030201, 0xFF060504};
        assertPixels(PdfThumbnails.decodeBitmapToImage(raw, w, h, stride, FMT_BGRX), w, h, expected);
    }

    @Test
    void truncatedBufferDecodesAvailablePixelsAndLeavesRestUntouched() {
        int w = 4;
        int h = 3;
        int stride = 16;
        // One full row (16 bytes) plus 9 bytes: one full row and two pixels of row 1.
        byte[] raw = new byte[25];
        for (int i = 0; i < raw.length; i++) {
            raw[i] = (byte) (i + 1);
        }

        int[] expected = new int[12];
        for (int x = 0; x < 4; x++) {
            int off = x * 4;
            int b = raw[off] & 0xFF;
            int g = raw[off + 1] & 0xFF;
            int r = raw[off + 2] & 0xFF;
            int a = raw[off + 3] & 0xFF;
            expected[x] = (a << 24) | (r << 16) | (g << 8) | b;
        }
        for (int x = 0; x < 2; x++) {
            int off = stride + x * 4;
            int b = raw[off] & 0xFF;
            int g = raw[off + 1] & 0xFF;
            int r = raw[off + 2] & 0xFF;
            int a = raw[off + 3] & 0xFF;
            expected[4 + x] = (a << 24) | (r << 16) | (g << 8) | b;
        }

        BufferedImage img = PdfThumbnails.decodeBitmapToImage(raw, w, h, stride, FMT_BGRA);
        assertPixels(img, w, h, expected);
    }

    @Test
    void rejectsInvalidBitmapGeometry() {
        assertThrows(IllegalArgumentException.class,
                () -> PdfThumbnails.decodeBitmapToImage(new byte[8], 2, 1, 4, FMT_BGRA));
        assertThrows(IllegalArgumentException.class,
                () -> PdfThumbnails.decodeBitmapToImage(new byte[8], 2, 1, 0, FMT_BGRA));
        assertThrows(IllegalArgumentException.class,
                () -> PdfThumbnails.decodeBitmapToImage(new byte[0], 8193, 1, 8193 * 4, FMT_BGRA));
        assertThrows(IllegalArgumentException.class,
                () -> PdfThumbnails.decodeBitmapToImage(new byte[0], 8192, 8192, 8192, FMT_GRAY));
        assertThrows(IllegalArgumentException.class,
                () -> PdfThumbnails.decodeBitmapToImage(new byte[0], 1, 8192, Integer.MAX_VALUE, FMT_BGRA));
    }

    private static void assertPixels(BufferedImage img, int w, int h, int[] expected) {
        assertEquals(BufferedImage.TYPE_INT_ARGB, img.getType(), "decoded type");
        assertEquals(w, img.getWidth(), "decoded width");
        assertEquals(h, img.getHeight(), "decoded height");
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                assertEquals(expected[y * w + x], img.getRGB(x, y),
                        "pixel " + x + "," + y);
            }
        }
    }
}
