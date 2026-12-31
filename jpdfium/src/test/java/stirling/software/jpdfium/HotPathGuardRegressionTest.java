package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.awt.image.BufferedImage;

import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.doc.CompressOptions;
import stirling.software.jpdfium.internal.ImageCodecs;
import stirling.software.jpdfium.model.RenderResult;

/** Regression tests for overflow/validation bugs in the Java hot paths. */
class HotPathGuardRegressionTest {

    @Test
    void renderedFrameTrimsTrailingBytesAndValidatesGeometry() {
        RenderResult result = new RenderResult(2, 1,
                new byte[] {1, 2, 3, 4, 5, 6, 7, 8, (byte) 0xAA, (byte) 0xAA});
        byte[] frame = result.toFrame(true);
        assertEquals(16, frame.length);
        assertArrayEquals(new byte[] {1, 2, 3, 4, 5, 6, 7, 8},
                java.util.Arrays.copyOfRange(frame, 8, frame.length));

        assertThrows(IllegalArgumentException.class,
                () -> new RenderResult(-1, 1, new byte[4]).toFrame(true));
        assertThrows(ArithmeticException.class,
                () -> new RenderResult(65536, 32768, new byte[0]).toFrame(true));
        assertThrows(ArrayIndexOutOfBoundsException.class,
                () -> new RenderResult(2, 1, new byte[4]).toFrame(false));
    }

    @Test
    void frameFromImageRejectsHugeSyntheticDimensionsBeforeAllocation() {
        BufferedImage huge = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB) {
            @Override
            public int getWidth() {
                return Integer.MAX_VALUE;
            }

            @Override
            public int getHeight() {
                return Integer.MAX_VALUE;
            }
        };
        assertThrows(IllegalArgumentException.class, () -> ImageCodecs.frameFromImage(huge));

        BufferedImage oneByOne = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        assertEquals(12, ImageCodecs.frameFromImage(oneByOne).length);
    }

    @Test
    void imageFromFrameRejectsOverflowingOrNegativeHeaderDimensions() {
        byte[] frame = new byte[8];
        writeLeInt32(frame, 0, Integer.MAX_VALUE);
        writeLeInt32(frame, 4, Integer.MAX_VALUE);
        assertThrows(IllegalArgumentException.class, () -> ImageCodecs.imageFromFrame(frame, true));

        byte[] negative = new byte[8];
        writeLeInt32(negative, 0, -1);
        writeLeInt32(negative, 4, 1);
        assertThrows(IllegalArgumentException.class,
                () -> ImageCodecs.imageFromFrame(negative, false));
    }

    @Test
    void compressionQualityZeroMatchesDocumentedDisabledSentinel() {
        assertEquals(0, CompressOptions.builder().imageQuality(0).build().imageQuality());
        assertEquals(-1, CompressOptions.builder().imageQuality(-1).build().imageQuality());
        assertEquals(0, CompressOptions.builder().maxImageDpi(0).build().maxImageDpi());
        assertEquals(-1, CompressOptions.builder().maxImageDpi(-1).build().maxImageDpi());

        assertThrows(IllegalArgumentException.class,
                () -> CompressOptions.builder().imageQuality(-2));
        assertThrows(IllegalArgumentException.class,
                () -> CompressOptions.builder().imageQuality(101));
        assertThrows(IllegalArgumentException.class,
                () -> CompressOptions.builder().maxImageDpi(-2));
        assertThrows(IllegalArgumentException.class,
                () -> CompressOptions.builder().preset(null));
    }

    private static void writeLeInt32(byte[] target, int offset, int value) {
        target[offset] = (byte) (value & 0xFF);
        target[offset + 1] = (byte) ((value >> 8) & 0xFF);
        target[offset + 2] = (byte) ((value >> 16) & 0xFF);
        target[offset + 3] = (byte) ((value >> 24) & 0xFF);
    }
}
