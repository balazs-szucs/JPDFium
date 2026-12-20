package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.panama.PageEditBindings;
import stirling.software.jpdfium.panama.ThumbnailBindings;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Optional;
import stirling.software.jpdfium.exception.JPDFiumException;

/**
 * Extract embedded page thumbnails from a PDF.
 *
 * <p>Many PDFs include pre-rendered thumbnail images for each page.
 * This class provides access to both decoded (bitmap) and raw
 * (compressed) thumbnail data.
 *
 * <pre>{@code
 * try (var doc = PdfDocument.open(path);
 *      var page = doc.openPage(0)) {
 *     MemorySegment rawPage = JpdfiumLib.pageRawHandle(page.nativeHandle());
 *     Optional<byte[]> thumbnail = PdfThumbnails.getDecoded(rawPage);
 *     thumbnail.ifPresent(data ->
 *         System.out.printf("Thumbnail: %d bytes%n", data.length));
 * }
 * }</pre>
 */
public final class PdfThumbnails {

    private PdfThumbnails() {}

    /**
     * Get the decoded (uncompressed) thumbnail data for a page.
     *
     * @param page raw FPDF_PAGE segment
     * @return the decoded image data, or empty if no thumbnail exists
     */
    public static Optional<byte[]> getDecoded(MemorySegment page) {
        return getThumbnailData(page, ThumbnailBindings.FPDFPage_GetDecodedThumbnailData);
    }

    /**
     * Get the raw (compressed) thumbnail data for a page.
     *
     * @param page raw FPDF_PAGE segment
     * @return the raw image data, or empty if no thumbnail exists
     */
    public static Optional<byte[]> getRaw(MemorySegment page) {
        return getThumbnailData(page, ThumbnailBindings.FPDFPage_GetRawThumbnailData);
    }

    /**
     * Get the thumbnail for a page as a {@link BufferedImage}.
     *
     * <p>Uses {@code FPDFPage_GetThumbnailAsBitmap} to obtain the bitmap with known
     * dimensions, then converts from PDFium's BGRA memory layout to a Java
     * {@code BufferedImage} (TYPE_INT_ARGB).
     *
     */
    // FPDFBitmap format constants
    private static final int FMT_GRAY = 1;
    private static final int FMT_BGR  = 2;
    private static final int FMT_BGRA = 4;

    // Allocation guards for untrusted native bitmap geometry.
    private static final int MAX_THUMB_DIM = 8192;
    private static final long MAX_THUMB_BYTES = 64L * 1024L * 1024L;
    private static final long MAX_THUMB_PIXELS = MAX_THUMB_BYTES / 4L;

    public static Optional<BufferedImage> getAsImage(MemorySegment page) {
        MemorySegment bitmap;
        try {
            bitmap = (MemorySegment) ThumbnailBindings.FPDFPage_GetThumbnailAsBitmap.invokeExact(page);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            throw new JPDFiumException("FPDFPage_GetThumbnailAsBitmap failed", t);
        }

        if (bitmap.equals(MemorySegment.NULL)) return Optional.empty();

        try {
            int w;
            int h;
            int stride;
            int fmt;
            MemorySegment buf;
            try {
                w      = (int)           PageEditBindings.FPDFBitmap_GetWidth.invokeExact(bitmap);
                h      = (int)           PageEditBindings.FPDFBitmap_GetHeight.invokeExact(bitmap);
                stride = (int)           PageEditBindings.FPDFBitmap_GetStride.invokeExact(bitmap);
                fmt    = (int)           PageEditBindings.FPDFBitmap_GetFormat.invokeExact(bitmap);
                buf    = (MemorySegment) PageEditBindings.FPDFBitmap_GetBuffer.invokeExact(bitmap);
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                throw new JPDFiumException("FPDFBitmap_Get* failed", t);
            }

            if (buf.equals(MemorySegment.NULL)
                    || !isValidGeometry(w, h, stride, fmt)) {
                return Optional.empty();
            }

            // Copy raw buffer into a Java byte array to avoid MemorySegment bounds issues.
            byte[] raw = buf.reinterpret((long) stride * h).toArray(ValueLayout.JAVA_BYTE);
            return Optional.of(decodeBitmapToImage(raw, w, h, stride, fmt));
        } finally {
            try { PageEditBindings.FPDFBitmap_Destroy.invokeExact(bitmap); }
            catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
        }
    }

    static BufferedImage decodeBitmapToImage(byte[] raw, int w, int h, int stride, int fmt) {
        if (!isValidGeometry(w, h, stride, fmt)) {
            throw new IllegalArgumentException("Invalid thumbnail bitmap geometry");
        }
        int bpp = bytesPerPixel(fmt);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        int[] dst = ((DataBufferInt) img.getRaster().getDataBuffer()).getData();
        for (int y = 0; y < h; y++) {
            int rowOff = y * stride;
            if (rowOff >= raw.length) {
                break;
            }
            int avail = Math.min(w, (raw.length - rowOff) / bpp);
            int dstRow = y * w;
            switch (fmt) {
                case FMT_GRAY -> {
                    for (int x = 0; x < avail; x++) {
                        int v = raw[rowOff + x] & 0xFF;
                        dst[dstRow + x] = 0xFF000000 | (v << 16) | (v << 8) | v;
                    }
                }
                case FMT_BGR -> {
                    for (int x = 0; x < avail; x++) {
                        int off = rowOff + x * bpp;
                        int b = raw[off] & 0xFF;
                        int g = raw[off + 1] & 0xFF;
                        int r = raw[off + 2] & 0xFF;
                        dst[dstRow + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
                    }
                }
                case FMT_BGRA -> {
                    for (int x = 0; x < avail; x++) {
                        int off = rowOff + x * bpp;
                        int b = raw[off] & 0xFF;
                        int g = raw[off + 1] & 0xFF;
                        int r = raw[off + 2] & 0xFF;
                        int a = raw[off + 3] & 0xFF;
                        dst[dstRow + x] = (a << 24) | (r << 16) | (g << 8) | b;
                    }
                }
                default -> {
                    // BGRx: ignore the padding byte and force opaque alpha.
                    for (int x = 0; x < avail; x++) {
                        int off = rowOff + x * bpp;
                        int b = raw[off] & 0xFF;
                        int g = raw[off + 1] & 0xFF;
                        int r = raw[off + 2] & 0xFF;
                        dst[dstRow + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
                    }
                }
            }
        }
        return img;
    }

    private static int bytesPerPixel(int fmt) {
        return switch (fmt) {
            case FMT_GRAY -> 1;
            case FMT_BGR -> 3;
            default -> 4;
        };
    }

    private static boolean isValidGeometry(int w, int h, int stride, int fmt) {
        if (w <= 0 || h <= 0 || stride <= 0
                || w > MAX_THUMB_DIM || h > MAX_THUMB_DIM) {
            return false;
        }
        if ((long) stride < (long) w * bytesPerPixel(fmt)) {
            return false;
        }
        if ((long) w * h > MAX_THUMB_PIXELS) {
            return false;
        }
        return (long) stride * h <= MAX_THUMB_BYTES;
    }

    private static Optional<byte[]> getThumbnailData(MemorySegment page,
                                                      MethodHandle getter) {
        try (Arena arena = Arena.ofConfined()) {
            long needed;
            try {
                needed = (long) getter.invokeExact(page, MemorySegment.NULL, 0L);
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                throw new JPDFiumException(t);
            }
            if (needed <= 0) return Optional.empty();

            MemorySegment buf = arena.allocate(needed);
            try {
                long _ = (long) getter.invokeExact(page, buf, needed);
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                throw new JPDFiumException(t);
            }
            return Optional.of(buf.asSlice(0, needed).toArray(ValueLayout.JAVA_BYTE));
        }
    }
}
