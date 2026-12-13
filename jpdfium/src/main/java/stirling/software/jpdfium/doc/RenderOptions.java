package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.ProcessingMode;
import stirling.software.jpdfium.internal.PixelFormat;
import stirling.software.jpdfium.internal.RenderedPageView;
import stirling.software.jpdfium.model.ColorScheme;
import stirling.software.jpdfium.model.RenderResult;
import stirling.software.jpdfium.panama.PageEditBindings;
import stirling.software.jpdfium.panama.RenderBindings;

import java.awt.image.BufferedImage;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import stirling.software.jpdfium.exception.JPDFiumException;

/**
 * Full-control rendering options with grayscale, print mode, color schemes, and flag control.
 */
public final class RenderOptions {

    private final int dpi;
    private final boolean grayscale;
    private final boolean printing;
    private final boolean annotations;
    private final boolean lcdText;
    private final boolean antiAlias;
    private final int background;
    private final ColorScheme colorScheme;
    private final ProcessingMode processingMode;

    private static final float POINTS_PER_INCH = 72f;

    private RenderOptions(Builder b) {
        this.dpi = b.dpi;
        this.grayscale = b.grayscale;
        this.printing = b.printing;
        this.annotations = b.annotations;
        this.lcdText = b.lcdText;
        this.antiAlias = b.antiAlias;
        this.background = b.background;
        this.colorScheme = b.colorScheme;
        this.processingMode = b.processingMode;
    }

    public static Builder builder() { return new Builder(); }

    public int dpi() { return dpi; }
    public boolean grayscale() { return grayscale; }
    public boolean printing() { return printing; }
    public boolean annotations() { return annotations; }
    public ColorScheme colorScheme() { return colorScheme; }
    /** Processing mode for batch operations (streaming, parallel, or both). */
    public ProcessingMode processingMode() { return processingMode; }

    int flags() {
        int flags = 0;
        if (annotations) flags |= RenderBindings.FPDF_ANNOT;
        if (lcdText) flags |= RenderBindings.FPDF_LCD_TEXT;
        if (grayscale) flags |= RenderBindings.FPDF_GRAYSCALE;
        if (printing) flags |= RenderBindings.FPDF_PRINTING;
        if (!antiAlias) {
            flags |= RenderBindings.FPDF_RENDER_NO_SMOOTHTEXT;
            flags |= RenderBindings.FPDF_RENDER_NO_SMOOTHIMAGE;
            flags |= RenderBindings.FPDF_RENDER_NO_SMOOTHPATH;
        }
        flags |= RenderBindings.FPDF_REVERSE_BYTE_ORDER; // RGBA order for Java
        return flags;
    }

    /**
     * Render a page with these options.
     */
    public BufferedImage render(MemorySegment rawPage, float pageWidth, float pageHeight) {
        try (RenderedPageView view = renderView(rawPage, pageWidth, pageHeight)) {
            byte[] rgba = view.pixels().toArray(ValueLayout.JAVA_BYTE);
            return new RenderResult(view.width(), view.height(), rgba).toBufferedImage();
        }
    }

    RenderedPageView renderView(MemorySegment rawPage, float pageWidth, float pageHeight) {
        int w = Math.round(pageWidth * dpi / POINTS_PER_INCH);
        int h = Math.round(pageHeight * dpi / POINTS_PER_INCH);
        if (w <= 0 || h <= 0) {
            return emptyView();
        }
        try {
            MemorySegment bitmap = (MemorySegment) RenderBindings.FPDFBitmap_Create.invokeExact(w, h, 1);
            if (bitmap.equals(MemorySegment.NULL)) {
                throw new JPDFiumException("FPDFBitmap_Create failed for " + w + "x" + h);
            }
            // Tracks whether the bitmap handle was already destroyed, so the
            // failure path below cannot destroy the same handle twice.
            boolean bitmapDestroyed = false;
            try {
                // Transparent backdrop: blend modes and non-isolated form
                // groups must blend against the transparent page-group
                // backdrop, not against the configured background colour.
                // The background is composited underneath after rendering
                // (see compositeOverBackground), so the visible result for
                // ordinary content is unchanged.
                RenderBindings.FPDFBitmap_FillRect.invokeExact(bitmap, 0, 0, w, h, 0L);
                if (colorScheme != null) {
                    try (Arena arena = Arena.ofConfined()) {
                        MemorySegment cs = arena.allocate(RenderBindings.COLORSCHEME_LAYOUT);
                        cs.set(ValueLayout.JAVA_INT, 0, colorScheme.pathFillColor());
                        cs.set(ValueLayout.JAVA_INT, 4, colorScheme.pathStrokeColor());
                        cs.set(ValueLayout.JAVA_INT, 8, colorScheme.textFillColor());
                        cs.set(ValueLayout.JAVA_INT, 12, colorScheme.textStrokeColor());
                        int status = (int) RenderBindings.FPDF_RenderPageBitmapWithColorScheme_Start.invokeExact(
                                bitmap, rawPage, 0, 0, w, h, 0, flags(), cs, MemorySegment.NULL);
                        while (status == 1) {
                            status = (int) RenderBindings.FPDF_RenderPage_Continue.invokeExact(
                                    rawPage, MemorySegment.NULL);
                        }
                    } finally {
                        RenderBindings.FPDF_RenderPage_Close.invokeExact(rawPage);
                    }
                } else {
                    RenderBindings.FPDF_RenderPageBitmap.invokeExact(
                            bitmap, rawPage, 0, 0, w, h, 0, flags());
                }
                compositeOverBackground(bitmap, w, h);
                MemorySegment buffer = (MemorySegment) PageEditBindings.FPDFBitmap_GetBuffer.invokeExact(bitmap);
                int stride = (int) PageEditBindings.FPDFBitmap_GetStride.invokeExact(bitmap);
                MemorySegment pixels;
                if (stride == w * 4) {
                    pixels = buffer.reinterpret((long) stride * h);
                    MemorySegment capturedPixels = pixels;
                    return new RenderedPageView(w, h, stride, 4, PixelFormat.RGBA_STRAIGHT,
                            capturedPixels, () -> {
                                try {
                                    PageEditBindings.FPDFBitmap_Destroy.invokeExact(bitmap);
                                } catch (Throwable t) {
                                    NativeRuntime.rethrowFatal(t);
                                    // Bitmap cleanup best effort
                                }
                            });
                }
                byte[] tight = buffer.reinterpret((long) stride * h).toArray(ValueLayout.JAVA_BYTE);
                byte[] packed = new byte[w * h * 4];
                for (int row = 0; row < h; row++) {
                    System.arraycopy(tight, row * stride, packed, row * w * 4, w * 4);
                }
                bitmapDestroyed = true;
                PageEditBindings.FPDFBitmap_Destroy.invokeExact(bitmap);
                // Shared arena owned by the view: deterministic close, single copy.
                Arena owned = Arena.ofShared();
                try {
                    MemorySegment packedView = owned.allocateFrom(ValueLayout.JAVA_BYTE, packed);
                    return new RenderedPageView(w, h, w * 4, 4, PixelFormat.RGBA_STRAIGHT,
                            packedView, owned::close);
                } catch (Throwable t) {
                    owned.close();
                    throw t;
                }
            } catch (Throwable t) {
                // Skip when the bitmap was already released above, otherwise a
                // failure in allocateFrom would destroy the same handle twice.
                if (!bitmapDestroyed) {
                    try {
                        PageEditBindings.FPDFBitmap_Destroy.invokeExact(bitmap);
                    } catch (Throwable cleanupEx) {
                        NativeRuntime.rethrowFatal(cleanupEx);
                    }
                }
                throw t;
            }
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            throw new JPDFiumException("Render failed", t);
        }
    }

    /**
     * Composites the straight RGBA bitmap rendered onto a transparent
     * backdrop over the configured {@link #background} colour, in place.
     * With an opaque background this sets every alpha to 255 and uncovered
     * pixels to the background colour, matching the old pre-fill result for
     * ordinary content; with a translucent background the exact
     * source-over composite is applied. Pixel order in the buffer is RGBA
     * because {@link #flags()} sets {@code FPDF_REVERSE_BYTE_ORDER}.
     */
    private void compositeOverBackground(MemorySegment bitmap, int w, int h) throws Throwable {
        int ba = (background >>> 24) & 0xFF;
        int br = (background >>> 16) & 0xFF;
        int bg = (background >>> 8) & 0xFF;
        int bb = background & 0xFF;
        MemorySegment buffer = (MemorySegment) PageEditBindings.FPDFBitmap_GetBuffer.invokeExact(bitmap);
        int stride = (int) PageEditBindings.FPDFBitmap_GetStride.invokeExact(bitmap);
        MemorySegment pixels = buffer.reinterpret((long) stride * h);
        byte[] rgba = pixels.toArray(ValueLayout.JAVA_BYTE);
        for (int y = 0; y < h; y++) {
            int row = y * stride;
            for (int x = 0; x < w; x++) {
                int off = row + x * 4;
                int sa = rgba[off + 3] & 0xFF;
                if (sa == 255) {
                    continue;
                }
                // Straight-colour source-over: Co = (Cs*sa*255 + Cb*ba*(255-sa))
                // / (sa*255 + ba*(255-sa)); alpha likewise. Denominator 0 only
                // when both alphas are 0, leaving the pixel transparent black.
                int denom = sa * 255 + ba * (255 - sa);
                if (denom == 0) {
                    continue;
                }
                int ta = ba * (255 - sa);
                rgba[off] = (byte) (((rgba[off] & 0xFF) * sa * 255 + br * ta) / denom);
                rgba[off + 1] = (byte) (((rgba[off + 1] & 0xFF) * sa * 255 + bg * ta) / denom);
                rgba[off + 2] = (byte) (((rgba[off + 2] & 0xFF) * sa * 255 + bb * ta) / denom);
                rgba[off + 3] = (byte) (denom / 255);
            }
        }
        MemorySegment.copy(MemorySegment.ofArray(rgba), 0, pixels, 0, rgba.length);
    }

    private static RenderedPageView emptyView() {
        MemorySegment empty = MemorySegment.ofArray(new byte[4]);
        return new RenderedPageView(1, 1, 4, 4, PixelFormat.RGBA_STRAIGHT, empty, () -> {});
    }

    public static final class Builder {
        private int dpi = 150;
        private boolean grayscale;
        private boolean printing;
        private boolean annotations = true;
        private boolean lcdText;
        private boolean antiAlias = true;
        private int background = 0xFFFFFFFF;
        private ColorScheme colorScheme;
        private ProcessingMode processingMode = ProcessingMode.DEFAULT;

        private Builder() {}

        public Builder dpi(int dpi) {
            this.dpi = dpi;
            return this;
        }
        public Builder grayscale(boolean g) {
            this.grayscale = g;
            return this;
        }
        public Builder printing(boolean p) {
            this.printing = p;
            return this;
        }
        public Builder annotations(boolean a) {
            this.annotations = a;
            return this;
        }
        public Builder lcdText(boolean l) {
            this.lcdText = l;
            return this;
        }
        public Builder antiAlias(boolean a) {
            this.antiAlias = a;
            return this;
        }
        public Builder background(int argb) {
            this.background = argb;
            return this;
        }
        public Builder colorScheme(ColorScheme cs) {
            this.colorScheme = cs;
            return this;
        }
        /** Set processing mode for batch operations (streaming, parallel, or both). */
        public Builder processingMode(ProcessingMode mode) {
            this.processingMode = mode;
            return this;
        }

        public RenderOptions build() { return new RenderOptions(this); }
    }
}
