package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.panama.PageEditBindings;
import stirling.software.jpdfium.panama.RenderBindings;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import stirling.software.jpdfium.exception.JPDFiumException;

/**
 * Render all pages of a PDF as one continuous vertical image.
 *
 * <p>Stitches page renders top-to-bottom into a single tall PNG/JPEG.
 * Optionally adds a separator line between pages.
 *
 * <pre>{@code
 * try (PdfDocument doc = PdfDocument.open(Path.of("input.pdf"))) {
 *     BufferedImage img = PdfLongImage.render(doc, 150, true);
 *     ImageIO.write(img, "PNG", Path.of("long-image.png").toFile());
 * }
 * }</pre>
 */
public final class PdfLongImage {

    private PdfLongImage() {}

    /**
     * Render entire document as one tall continuous image.
     *
     * @param doc       open PDF document
     * @param dpi       render resolution
     * @param separator if true, draw a 1px gray line between pages
     * @return stitched BufferedImage
     */
    public static BufferedImage render(PdfDocument doc, int dpi, boolean separator) {
        if (dpi <= 0) throw new IllegalArgumentException("dpi must be > 0");
        int pageCount = doc.pageCount();
        if (pageCount == 0) throw new IllegalArgumentException("Document has no pages");

        // Long math: int accumulation wrapped negative before the cap check,
        // letting absurd geometries through to allocation.
        int maxWidth = 0;
        int[] pageWidths = new int[pageCount];
        int[] pageHeights = new int[pageCount];

        for (int i = 0; i < pageCount; i++) {
            try (PdfPage page = doc.page(i)) {
                long lw = Math.max(1L, (long) Math.floor(page.size().width() * (double) dpi / 72.0));
                long lh = Math.max(1L, (long) Math.floor(page.size().height() * (double) dpi / 72.0));
                if (lw > Integer.MAX_VALUE || lh > Integer.MAX_VALUE) {
                    throw new JPDFiumException("Combined image too large (page " + i
                            + " at " + dpi + " dpi). Reduce DPI or page count.");
                }
                pageWidths[i] = (int) lw;
                pageHeights[i] = (int) lh;
                maxWidth = Math.max(maxWidth, pageWidths[i]);
            }
        }

        int separatorHeight = separator ? 1 : 0;
        long totalHeightLong = 0;
        for (int i = 0; i < pageCount; i++) {
            totalHeightLong += pageHeights[i];
            if (i < pageCount - 1) totalHeightLong += separatorHeight;
        }

        // Cap at reasonable size
        if ((long) maxWidth * totalHeightLong > 200_000_000L
                || totalHeightLong > Integer.MAX_VALUE) {
            throw new JPDFiumException("Combined image too large (" + maxWidth + "x" + totalHeightLong +
                    "). Reduce DPI or page count.");
        }
        int totalHeight = (int) totalHeightLong;

        BufferedImage result = new BufferedImage(maxWidth, totalHeight, BufferedImage.TYPE_INT_RGB);
        int[] raster = ((DataBufferInt) result.getRaster().getDataBuffer()).getData();

        // Fill background white
        Graphics2D g = result.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, maxWidth, totalHeight);

        int yOffset = 0;
        for (int i = 0; i < pageCount; i++) {
            try (PdfPage page = doc.page(i)) {
                int w = pageWidths[i];
                int h = pageHeights[i];

                // Render page to native bitmap
                MemorySegment rawPage = page.rawHandleForRead();
                MemorySegment bitmap;
                try {
                    bitmap = (MemorySegment) RenderBindings.FPDFBitmap_Create.invokeExact(w, h, 0);
                } catch (Throwable t) { throw new JPDFiumException("FPDFBitmap_Create failed", t); }
                if (bitmap.equals(MemorySegment.NULL)) {
                    throw new JPDFiumException("FPDFBitmap_Create failed for " + w + "x" + h);
                }

                try {
                    try { RenderBindings.FPDFBitmap_FillRect.invokeExact(bitmap, 0, 0, w, h, 0xFFFFFFFFL); }
                    catch (Throwable t) { throw new JPDFiumException(t); }

                    int flags = RenderBindings.FPDF_ANNOT | RenderBindings.FPDF_PRINTING;
                    try { RenderBindings.FPDF_RenderPageBitmap.invokeExact(bitmap, rawPage, 0, 0, w, h, 0, flags); }
                    catch (Throwable t) { throw new JPDFiumException(t); }

                    MemorySegment buf;
                    int stride;
                    try {
                        buf = (MemorySegment) PageEditBindings.FPDFBitmap_GetBuffer.invokeExact(bitmap);
                        stride = (int) PageEditBindings.FPDFBitmap_GetStride.invokeExact(bitmap);
                    } catch (Throwable t) { throw new JPDFiumException(t); }

                    MemorySegment pixels = buf.reinterpret((long) stride * h);

                    // Center horizontally if narrower than max
                    int xOffset = (maxWidth - w) / 2;

                    // Bulk int writes into the raster avoid per-pixel setRGB conversion
                    // and bounds checks.
                    int resultW = result.getWidth();
                    for (int y = 0; y < h; y++) {
                        long rowOfs = (long) y * stride;
                        int dst = (yOffset + y) * resultW + xOffset;
                        for (int x = 0; x < w; x++) {
                            long px = rowOfs + (long) x * 4;
                            int b2 = pixels.get(ValueLayout.JAVA_BYTE, px) & 0xFF;
                            int g2 = pixels.get(ValueLayout.JAVA_BYTE, px + 1) & 0xFF;
                            int r2 = pixels.get(ValueLayout.JAVA_BYTE, px + 2) & 0xFF;
                            raster[dst + x] = (r2 << 16) | (g2 << 8) | b2;
                        }
                    }
                } finally {
                    try { PageEditBindings.FPDFBitmap_Destroy.invokeExact(bitmap); }
                    catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
                }
            }

            yOffset += pageHeights[i];
            if (separator && i < pageCount - 1) {
                g.setColor(Color.LIGHT_GRAY);
                g.fillRect(0, yOffset, maxWidth, separatorHeight);
                yOffset += separatorHeight;
            }
        }

        g.dispose();
        return result;
    }

    /** Render with default 150 DPI and page separators. */
    public static BufferedImage render(PdfDocument doc) {
        return render(doc, 150, true);
    }
}
