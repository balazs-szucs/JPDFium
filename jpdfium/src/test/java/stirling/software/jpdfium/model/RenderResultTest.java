package stirling.software.jpdfium.model;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** Tests for {@link RenderResult} record (pure Java, no native dependency). */
class RenderResultTest {

    @Test
    void toBufferedImageSinglePixelOpaque() {
        // RGBA: R=0xFF, G=0x00, B=0x80, A=0xFF -> ARGB: 0xFF_FF0080
        byte[] rgba = {(byte) 0xFF, 0x00, (byte) 0x80, (byte) 0xFF};
        var result = new RenderResult(1, 1, rgba);
        BufferedImage img = result.toBufferedImage();
        assertEquals(1, img.getWidth());
        assertEquals(1, img.getHeight());
        assertEquals(BufferedImage.TYPE_INT_ARGB, img.getType());
        int pixel = img.getRGB(0, 0);
        assertEquals(0xFF_FF0080, pixel);
    }

    @Test
    void toBufferedImageTransparentPixel() {
        // RGBA: R=0, G=0, B=0, A=0 -> ARGB: 0x00_000000
        byte[] rgba = {0, 0, 0, 0};
        var result = new RenderResult(1, 1, rgba);
        BufferedImage img = result.toBufferedImage();
        assertEquals(0x00_000000, img.getRGB(0, 0));
    }

    @Test
    void toBufferedImageDimensions() {
        // 3x2 image = 6 pixels
        byte[] rgba = new byte[3 * 2 * 4];
        var result = new RenderResult(3, 2, rgba);
        BufferedImage img = result.toBufferedImage();
        assertEquals(3, img.getWidth());
        assertEquals(2, img.getHeight());
    }

    @Test
    void toBufferedImageAlphaChannel() {
        // Half-transparent red: RGBA(255, 0, 0, 128)
        byte[] rgba = {(byte) 0xFF, 0x00, 0x00, (byte) 0x80};
        var result = new RenderResult(1, 1, rgba);
        BufferedImage img = result.toBufferedImage();
        int pixel = img.getRGB(0, 0);
        int a = (pixel >> 24) & 0xFF;
        int r = (pixel >> 16) & 0xFF;
        int g = (pixel >> 8) & 0xFF;
        int b = pixel & 0xFF;
        assertEquals(0x80, a);
        assertEquals(0xFF, r);
        assertEquals(0x00, g);
        assertEquals(0x00, b);
    }

    @Test
    void grayRoundsToNearestInsteadOfTruncating() {
        // (255,234,0): exact Rec.601 luma 54735/256 = 213.8 -> 214 (truncation gave 213)
        byte[] rgba = {(byte) 0xFF, (byte) 0xEA, 0x00, (byte) 0xFF};
        var result = new RenderResult(1, 1, rgba);
        BufferedImage img = result.toBufferedImage(ColorType.GRAY);
        assertEquals(BufferedImage.TYPE_BYTE_GRAY, img.getType());
        // Raw sample: getRGB would gamma-expand through the gray colour space.
        assertEquals(214, rawGray(img));
        // (255,0,0): 19635/256 = 76.7 -> 77
        byte[] red = {(byte) 0xFF, 0x00, 0x00, (byte) 0xFF};
        BufferedImage redImg = new RenderResult(1, 1, red).toBufferedImage(ColorType.GRAY);
        assertEquals(77, rawGray(redImg));
    }

    private static int rawGray(BufferedImage img) {
        return ((java.awt.image.DataBufferByte) img.getRaster().getDataBuffer()).getData()[0] & 0xFF;
    }

    @Test
    void binaryThresholdsOnRoundedLuma() {
        byte[] bright = {(byte) 0xFF, (byte) 0xEA, 0x00, (byte) 0xFF};
        assertEquals(0xFFFFFF, new RenderResult(1, 1, bright).toBufferedImage(ColorType.BINARY).getRGB(0, 0) & 0xFFFFFF);
        byte[] dark = {0x00, 0x00, 0x00, (byte) 0xFF};
        assertEquals(0x000000, new RenderResult(1, 1, dark).toBufferedImage(ColorType.BINARY).getRGB(0, 0) & 0xFFFFFF);
    }

    @Test
    void toFrameFlattensOverWhiteWithRounding() {
        // r=200, a=33 over white: (200*33 + 255*222)/255 = 247.9 -> 248 (truncation gave 247)
        byte[] rgba = {(byte) 200, 0x00, 0x00, 33};
        var result = new RenderResult(1, 1, rgba);
        byte[] frame = result.toFrame(false);
        assertEquals(248, frame[8] & 0xFF);
        assertEquals(255, frame[11] & 0xFF);
    }

    @Test
    void toFrameGrayRoundsToNearest() {
        byte[] rgba = {(byte) 0xFF, (byte) 0xEA, 0x00, (byte) 0xFF};
        byte[] frame = new RenderResult(1, 1, rgba).toFrame(true, ColorType.GRAY);
        assertEquals(214, frame[8] & 0xFF);
        assertEquals(214, frame[9] & 0xFF);
        assertEquals(214, frame[10] & 0xFF);
    }

    @Test
    void recordAccessors() {
        byte[] data = new byte[8];
        var result = new RenderResult(2, 1, data);
        assertEquals(2, result.width());
        assertEquals(1, result.height());
        assertSame(data, result.rgba());
    }
}
