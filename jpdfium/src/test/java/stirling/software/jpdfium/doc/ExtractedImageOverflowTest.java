package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.model.ColorSpaceType;
import stirling.software.jpdfium.model.Rect;

import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

class ExtractedImageOverflowTest {

    private static ExtractedImage image(int width, int height, int bpp) {
        // Claimed dimensions from a hostile image dictionary with only a
        // handful of decoded bytes behind them.
        return new ExtractedImage(0, 0, 0, width, height, bpp,
                ColorSpaceType.DEVICE_RGB, "FlateDecode", new Rect(0, 0, 10, 10),
                null, new byte[16]);
    }

    @Test
    void argbPixelCountOverflowFallsBackToPlaceholder() {
        // 50000 * 50000 overflows int (negative), which used to reach the
        // BufferedImage raster allocation as a NegativeArraySizeException.
        BufferedImage img = assertDoesNotThrow(() -> image(50000, 50000, 32).toBufferedImage());
        assertEquals(1, img.getWidth());
        assertEquals(1, img.getHeight());
    }

    @Test
    void grayPixelCountOverflowFallsBackToPlaceholder() {
        BufferedImage img = assertDoesNotThrow(() -> image(50000, 50000, 8).toBufferedImage());
        assertEquals(1, img.getWidth());
        assertEquals(1, img.getHeight());
    }

    @Test
    void argbStrideOverflowFallsBackToPlaceholder() {
        // width * 4 overflows int even though the pixel count itself fits.
        BufferedImage img = assertDoesNotThrow(() -> image(600_000_000, 2, 32).toBufferedImage());
        assertEquals(1, img.getWidth());
        assertEquals(1, img.getHeight());
    }

    @Test
    void ordinaryImageStillConverts() {
        byte[] pixels = new byte[2 * 2 * 4];
        ExtractedImage img = new ExtractedImage(0, 0, 0, 2, 2, 32,
                ColorSpaceType.DEVICE_RGB, "FlateDecode", new Rect(0, 0, 10, 10),
                null, pixels);
        BufferedImage out = img.toBufferedImage();
        assertEquals(2, out.getWidth());
        assertEquals(2, out.getHeight());
    }
}
