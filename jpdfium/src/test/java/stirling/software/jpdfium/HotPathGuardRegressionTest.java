package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.doc.CompressOptions;
import stirling.software.jpdfium.internal.ImageCodecs;
import stirling.software.jpdfium.internal.PixelFormat;
import stirling.software.jpdfium.internal.RenderedPageView;
import stirling.software.jpdfium.model.ImageFormat;
import stirling.software.jpdfium.model.RenderResult;
import stirling.software.jpdfium.spi.ImageCodec;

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
    void encodeViewRejectsOversizedPixelPayloadBeforeCasting() throws Exception {
        ImageCodec codec = new ImageCodec() {
            @Override
            public String name() {
                return "test";
            }

            @Override
            public boolean canEncode(ImageFormat format) {
                return true;
            }

            @Override
            public List<byte[]> decodeFrames(Path path) {
                return List.of();
            }

            @Override
            public byte[] decodeFrame(byte[] data) {
                return data;
            }

            @Override
            public byte[] encodeFrame(byte[] frame, ImageFormat format, int quality) {
                return frame;
            }
        };
        try (Arena arena = Arena.ofShared()) {
            MemorySegment huge = arena.allocate(8).reinterpret(Integer.MAX_VALUE);
            RenderedPageView view = new RenderedPageView(
                    1, 1, 4, 4, PixelFormat.RGBA_STRAIGHT, huge, null);
            assertThrows(IOException.class, () -> codec.encodeView(view, ImageFormat.PNG, 90));
        }
    }

    @Test
    void imageCodecsFallbackEncodeRejectsOversizedTightView() throws Exception {
        try (Arena arena = Arena.ofShared()) {
            MemorySegment huge = arena.allocate(8).reinterpret(Integer.MAX_VALUE);
            RenderedPageView view = new RenderedPageView(
                    1, 1, 4, 4, PixelFormat.RGBA_STRAIGHT, huge, null);
            assertThrows(IOException.class,
                    () -> ImageCodecs.encodeView(view, ImageFormat.PNG, 90));
        }
    }

    @Test
    void renderedPageViewTightCheckUsesWideMultiplication() {
        RenderedPageView view = new RenderedPageView(
                1 << 30, 1, 0, 4, PixelFormat.RGBA_STRAIGHT,
                MemorySegment.ofArray(new byte[0]), null);
        assertFalse(view.isTight());
    }

    @Test
    void rendererRejectsNonFiniteOrNonPositiveScaleAndDpi() throws Exception {
        try (PdfDocument doc = PdfDocument.createEmpty()) {
            PdfRenderer renderer = new PdfRenderer(doc);
            assertThrows(IllegalArgumentException.class,
                    () -> renderer.renderImage(0, Float.NaN));
            assertThrows(IllegalArgumentException.class, () -> renderer.renderImage(0, 0f));
            assertThrows(IllegalArgumentException.class,
                    () -> renderer.renderImageWithDPI(0, Float.POSITIVE_INFINITY));
            assertThrows(IllegalArgumentException.class,
                    () -> renderer.renderImageWithDPI(0, -1f));
            assertThrows(IllegalArgumentException.class,
                    () -> renderer.renderCombinedImage(Float.NaN));
        }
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
