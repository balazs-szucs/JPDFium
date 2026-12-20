package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.panama.PageEditBindings;
import stirling.software.jpdfium.panama.RenderBindings;
import stirling.software.jpdfium.panama.TextPageBindings;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * Detect blank pages in a PDF document.
 *
 * <p>A page is considered "blank" if it has no text and its rendered image
 * is essentially uniform (below a configurable pixel variance threshold).
 */
public final class BlankPageDetector {

    private static final int RENDER_DPI = 36;
    private static final int MAX_BITMAP_DIM = 2048;
    private static final long MAX_BITMAP_BYTES = 64L * 1024L * 1024L;

    private BlankPageDetector() {}

    /**
     * Check if a page is blank using text content only (fast check).
     *
     * @param rawPage raw FPDF_PAGE segment
     * @return true if the page has no text characters
     */
    public static boolean isBlankText(MemorySegment rawPage) {
        MemorySegment textPage;
        try {
            textPage = (MemorySegment) TextPageBindings.FPDFText_LoadPage.invokeExact(rawPage);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return false;
        }
        if (textPage.equals(MemorySegment.NULL)) return true;

        try {
            int charCount;
            try {
                charCount = (int) TextPageBindings.FPDFText_CountChars.invokeExact(textPage);
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                return false;
            }
            return charCount <= 0;
        } finally {
            try {
                TextPageBindings.FPDFText_ClosePage.invokeExact(textPage);
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
            }
        }
    }

    /**
     * Check if a page is blank using both text and visual analysis.
     *
     * @param rawPage           raw FPDF_PAGE segment
     * @param pageWidth         page width in points
     * @param pageHeight        page height in points
     * @param varianceThreshold maximum pixel variance to consider blank (default 0.01)
     * @return true if the page appears blank
     * @throws IllegalArgumentException if {@code varianceThreshold} is NaN or negative
     */
    public static boolean isBlank(MemorySegment rawPage, float pageWidth, float pageHeight,
                                   double varianceThreshold) {
        validateThreshold(varianceThreshold);

        // First: check text
        if (!isBlankText(rawPage)) return false;

        // Second: check page objects
        int objCount;
        try {
            objCount = (int) PageEditBindings.FPDFPage_CountObjects.invokeExact(rawPage);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return false;
        }
        if (objCount == 0) return true;
        if (objCount < 0) return false;

        // Third: render at low DPI and check pixel uniformity
        if (!Float.isFinite(pageWidth) || !Float.isFinite(pageHeight)
                || pageWidth <= 0f || pageHeight <= 0f) {
            return false;
        }
        double scale = RENDER_DPI / 72.0;
        double maxPoints = Math.max(pageWidth, pageHeight);
        if (maxPoints * scale > MAX_BITMAP_DIM) {
            scale = MAX_BITMAP_DIM / maxPoints;
        }
        int w = clampDimension(Math.round(pageWidth * scale));
        int h = clampDimension(Math.round(pageHeight * scale));

        try {
            MemorySegment bitmap = (MemorySegment) RenderBindings.FPDFBitmap_Create.invokeExact(w, h, 1);
            if (bitmap.equals(MemorySegment.NULL)) return false;

            try {
                // Fill white background
                RenderBindings.FPDFBitmap_FillRect.invokeExact(bitmap, 0, 0, w, h, 0xFFFFFFFFL);
                // Render
                RenderBindings.FPDF_RenderPageBitmap.invokeExact(
                        bitmap, rawPage, 0, 0, w, h, 0,
                        RenderBindings.FPDF_ANNOT | RenderBindings.FPDF_REVERSE_BYTE_ORDER);

                MemorySegment bufferPtr = (MemorySegment) PageEditBindings.FPDFBitmap_GetBuffer.invokeExact(bitmap);
                int stride = (int) PageEditBindings.FPDFBitmap_GetStride.invokeExact(bitmap);
                if (bufferPtr.equals(MemorySegment.NULL)) return false;
                long rowBytes = (long) w * 4L;
                if (stride <= 0 || (long) stride < rowBytes) return false;
                long totalBytes = Math.multiplyExact((long) stride, h);
                if (totalBytes <= 0L || totalBytes > MAX_BITMAP_BYTES) return false;

                // Copy one row at a time so padding bytes respect the reported stride.
                MemorySegment buffer = bufferPtr.reinterpret(totalBytes);
                byte[] row = new byte[w * 4];
                PixelStats stats = new PixelStats();
                for (int y = 0; y < h; y++) {
                    MemorySegment.copy(buffer, ValueLayout.JAVA_BYTE, (long) y * stride,
                            row, 0, row.length);
                    stats.addRow(row, 0, w);
                }
                return stats.isUniform(varianceThreshold);
            } finally {
                try {
                    PageEditBindings.FPDFBitmap_Destroy.invokeExact(bitmap);
                } catch (Throwable t) {
                    NativeRuntime.rethrowFatal(t);
                }
            }
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return false;
        }
    }

    /**
     * Check with default variance threshold (1%).
     *
     * @param rawPage    raw FPDF_PAGE segment
     * @param pageWidth  page width in points
     * @param pageHeight page height in points
     * @return true if the page appears blank
     */
    public static boolean isBlank(MemorySegment rawPage, float pageWidth, float pageHeight) {
        return isBlank(rawPage, pageWidth, pageHeight, 0.01);
    }

    /**
     * Check whether a packed or padded BGRA pixel buffer is uniform within a threshold.
     *
     * <p>Invalid geometry, stride smaller than one row, or a truncated buffer returns
     * false so unreadable pixels are never treated as proven blank.
     *
     * @param pixels    pixel bytes, four bytes per pixel, rows separated by {@code stride}
     * @param width     image width in pixels
     * @param height    image height in pixels
     * @param stride    row stride in bytes, at least {@code width * 4}
     * @param threshold maximum normalized variance to consider uniform
     * @return true if the scanned region is within the threshold
     * @throws IllegalArgumentException if {@code threshold} is NaN or negative
     */
    static boolean isUniform(byte[] pixels, int width, int height, int stride, double threshold) {
        validateThreshold(threshold);
        if (pixels == null || width < 0 || height < 0) return false;
        if (width == 0 || height == 0) return true;

        long rowBytes = (long) width * 4L;
        if ((long) stride < rowBytes) return false;
        long requiredBytes = (long) (height - 1) * stride + rowBytes;
        if ((long) pixels.length < requiredBytes) return false;

        PixelStats stats = new PixelStats();
        for (int y = 0; y < height; y++) {
            stats.addRow(pixels, y * stride, width);
        }
        return stats.isUniform(threshold);
    }

    private static void validateThreshold(double threshold) {
        if (Double.isNaN(threshold) || threshold < 0.0) {
            throw new IllegalArgumentException(
                    "varianceThreshold must be non-negative and not NaN: " + threshold);
        }
    }

    private static int clampDimension(long value) {
        if (value < 1L) return 1;
        return (int) Math.min(MAX_BITMAP_DIM, value);
    }

    /**
     * Single-pass integer accumulator for per-channel means and variances.
     */
    private static final class PixelStats {

        private long sumR;
        private long sumG;
        private long sumB;
        private long sumSqR;
        private long sumSqG;
        private long sumSqB;
        private long count;

        void addRow(byte[] data, int offset, int width) {
            int px = offset;
            for (int x = 0; x < width; x++, px += 4) {
                int r = data[px] & 0xFF;
                int g = data[px + 1] & 0xFF;
                int b = data[px + 2] & 0xFF;
                sumR += r;
                sumG += g;
                sumB += b;
                sumSqR += (long) r * r;
                sumSqG += (long) g * g;
                sumSqB += (long) b * b;
                count++;
            }
        }

        boolean isUniform(double threshold) {
            if (count == 0) return true;
            // Long accumulation is exact for a byte[] because count <= 2^31 / 4.
            double n = (double) count;
            double meanR = sumR / n;
            double meanG = sumG / n;
            double meanB = sumB / n;
            double varR = Math.max(0.0, sumSqR / n - meanR * meanR);
            double varG = Math.max(0.0, sumSqG / n - meanG * meanG);
            double varB = Math.max(0.0, sumSqB / n - meanB * meanB);
            // Normalize to 0-1 range (variance of 255^2 = max)
            double normalizedVariance = (varR + varG + varB) / (3.0 * 255.0 * 255.0);
            return normalizedVariance < threshold;
        }
    }
}
