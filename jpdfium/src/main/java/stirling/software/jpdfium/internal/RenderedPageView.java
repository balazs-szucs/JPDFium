package stirling.software.jpdfium.internal;

import java.lang.foreign.MemorySegment;
import java.util.concurrent.atomic.AtomicBoolean;

public final class RenderedPageView implements AutoCloseable {

    private final int width;
    private final int height;
    private final int stride;
    private final int bands;
    private final PixelFormat format;
    private final MemorySegment pixels;
    private final Runnable cleanup;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    public RenderedPageView(int width, int height, int stride, int bands,
                            PixelFormat format, MemorySegment pixels, Runnable cleanup) {
        if (width <= 0 || height <= 0 || bands <= 0) {
            throw new IllegalArgumentException(
                    "width/height/bands must be > 0: " + width + "x" + height + "x" + bands);
        }
        if ((long) stride < (long) width * bands) {
            throw new IllegalArgumentException(
                    "stride " + stride + " smaller than width*bands " + (long) width * bands);
        }
        if (pixels == null) {
            throw new IllegalArgumentException("pixels must not be null");
        }
        if (pixels.byteSize() < (long) stride * height) {
            throw new IllegalArgumentException("pixels byteSize " + pixels.byteSize()
                    + " smaller than stride*height " + (long) stride * height);
        }
        this.width = width;
        this.height = height;
        this.stride = stride;
        this.bands = bands;
        this.format = format;
        this.pixels = pixels;
        this.cleanup = cleanup;
    }

    public int width() { return width; }
    public int height() { return height; }
    public int stride() { return stride; }
    public int bands() { return bands; }
    public PixelFormat format() { return format; }
    public MemorySegment pixels() { return pixels; }

    public boolean isTight() {
        return (long) stride == (long) width * bands;
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true) && cleanup != null) cleanup.run();
    }
}
