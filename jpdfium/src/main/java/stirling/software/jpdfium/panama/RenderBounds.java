package stirling.software.jpdfium.panama;

import stirling.software.jpdfium.exception.JPDFiumException;

/** Overflow-safe render-dimension checks shared by {@link JpdfiumLib} and unit tests. */
final class RenderBounds {

    private RenderBounds() {}

    static void check(float pw, float ph, int dpi, long maxPixels) {
        if (maxPixels <= 0) return;
        if (!Float.isFinite(pw) || !Float.isFinite(ph)) {
            throw new JPDFiumException(
                    "refusing to render non-finite page size " + pw + "x" + ph + " pt at " + dpi
                            + " dpi");
        }
        // Multiply then divide, matching renderPageImage and native measure_raster_target.
        // Precomputing dpi/72 can round a dimension one lower and admit an over-budget render.
        long w = Math.max(1L, (long) Math.floor(pw * (double) dpi / 72.0));
        long h = Math.max(1L, (long) Math.floor(ph * (double) dpi / 72.0));
        if (w > maxPixels / h) {
            throw new JPDFiumException(String.format(
                    "refusing to render %dx%d pixels (page %.1fx%.1f pt at %d dpi) - "
                            + "exceeds jpdfium.maxRenderPixels=%d. Reduce the DPI or raise "
                            + "-Djpdfium.maxRenderPixels (0 disables the bound)",
                    w, h, pw, ph, dpi, maxPixels));
        }
    }
}
