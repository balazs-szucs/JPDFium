package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.panama.PageEditBindings;
import stirling.software.jpdfium.panama.RenderBindings;
import stirling.software.jpdfium.panama.TextPageBindings;
import stirling.software.jpdfium.panama.FfmHelper;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Compare two PDF documents and produce a text diff and/or visual diff report.
 *
 * <p>Two-layer approach:
 * <ul>
 *   <li><b>Text diff:</b> Extracts text from both documents and runs a line-level
 *       diff to find insertions, deletions, and changes.</li>
 *   <li><b>Visual diff:</b> Renders each page pair at matching DPI, diffs the pixel
 *       buffers, and finds bounding boxes of changed regions.</li>
 * </ul>
 *
 * <pre>{@code
 * try (PdfDocument doc1 = PdfDocument.open(Path.of("v1.pdf"));
 *      PdfDocument doc2 = PdfDocument.open(Path.of("v2.pdf"))) {
 *     DiffResult diff = PdfDiff.compare(doc1, doc2);
 *     diff.textChanges().forEach(c ->
 *         System.out.printf("Page %d: %s '%s' -> '%s'%n",
 *             c.pageIndex(), c.type(), c.oldText(), c.newText()));
 * }
 * }</pre>
 */
public final class PdfDiff {

    private static final int MAX_EDIT_DISTANCE = 2048;
    private static final int MAX_VISUAL_DIM = 8192;
    private static final long MAX_VISUAL_BYTES = 64L * 1024 * 1024;
    private static final VarHandle INT_VIEW =
            MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);

    private PdfDiff() {}

    /**
     * Type of text change.
     */
    public enum ChangeType {
        INSERTION,
        DELETION,
        MODIFICATION,
        PAGE_ADDED,
        PAGE_REMOVED
    }

    /**
     * A single text change between two documents.
     */
    public record TextChange(
            int pageIndex,
            ChangeType type,
            String oldText,
            String newText
    ) {}

    /**
     * A region of visual difference.
     */
    public record VisualChange(
            int pageIndex,
            Rect boundingBox,
            float diffPercentage
    ) {}

    /**
     * Complete diff result.
     */
    public record DiffResult(
            List<TextChange> textChanges,
            List<VisualChange> visualChanges,
            int pagesCompared
    ) {
        public String summary() {
            return String.format(Locale.ROOT,
                    "%d pages compared, %d text changes, %d visual changes",
                    pagesCompared, textChanges.size(), visualChanges.size());
        }
    }

    /**
     * Compare two documents using text diff only.
     */
    public static DiffResult compare(PdfDocument doc1, PdfDocument doc2) {
        return compare(doc1, doc2, true, false, 150, 30);
    }

    /**
     * Compare two documents with options.
     *
     * @param doc1            first document
     * @param doc2            second document
     * @param textDiff        perform text diff
     * @param visualDiff      perform visual (pixel) diff
     * @param visualDpi       DPI for visual comparison
     * @param visualThreshold pixel difference threshold (0-255)
     * @return diff result
     */
    public static DiffResult compare(PdfDocument doc1, PdfDocument doc2,
                                      boolean textDiff, boolean visualDiff,
                                      int visualDpi, int visualThreshold) {
        if (doc1 == null || doc2 == null) {
            throw new IllegalArgumentException("documents must not be null");
        }
        if (visualDpi <= 0) {
            throw new IllegalArgumentException("visualDpi must be positive");
        }
        if (visualThreshold < 0 || visualThreshold > 255) {
            throw new IllegalArgumentException("visualThreshold must be in 0..255");
        }

        List<TextChange> textChanges = new ArrayList<>();
        List<VisualChange> visualChanges = new ArrayList<>();

        int maxPages = Math.max(doc1.pageCount(), doc2.pageCount());
        int commonPages = Math.min(doc1.pageCount(), doc2.pageCount());

        // Compare common pages
        for (int i = 0; i < commonPages; i++) {
            if (textDiff) {
                textChanges.addAll(compareTextPage(doc1, doc2, i));
            }
            if (visualDiff) {
                VisualChange vc = compareVisualPage(doc1, doc2, i, visualDpi, visualThreshold);
                if (vc != null) {
                    visualChanges.add(vc);
                }
            }
        }

        // Report extra pages
        for (int i = commonPages; i < doc1.pageCount(); i++) {
            textChanges.add(new TextChange(i, ChangeType.PAGE_REMOVED,
                    extractPageText(doc1, i), ""));
        }
        for (int i = commonPages; i < doc2.pageCount(); i++) {
            textChanges.add(new TextChange(i, ChangeType.PAGE_ADDED,
                    "", extractPageText(doc2, i)));
        }

        return new DiffResult(
                Collections.unmodifiableList(textChanges),
                Collections.unmodifiableList(visualChanges),
                maxPages);
    }

    private static List<TextChange> compareTextPage(PdfDocument doc1, PdfDocument doc2,
                                                     int pageIndex) {
        String text1 = extractPageText(doc1, pageIndex);
        String text2 = extractPageText(doc2, pageIndex);

        if (text1.equals(text2)) return List.of();

        String[] lines1 = text1.split("\n", -1);
        String[] lines2 = text2.split("\n", -1);
        return diffLines(lines1, lines2, pageIndex);
    }

    private static VisualChange compareVisualPage(PdfDocument doc1, PdfDocument doc2,
                                                    int pageIndex, int dpi, int threshold) {
        float pageWidth1;
        float pageHeight1;
        float pageWidth2;
        float pageHeight2;
        try (PdfPage p1 = doc1.page(pageIndex)) {
            pageWidth1 = p1.size().width();
            pageHeight1 = p1.size().height();
        }
        try (PdfPage p2 = doc2.page(pageIndex)) {
            pageWidth2 = p2.size().width();
            pageHeight2 = p2.size().height();
        }

        float pageWidth = Math.max(pageWidth1, pageWidth2);
        float pageHeight = Math.max(pageHeight1, pageHeight2);
        int[] dims = computeBitmapSize(pageWidth, pageHeight, dpi);
        if (dims == null) return null;
        int bmpW = dims[0];
        int bmpH = dims[1];
        int effectiveDpi = dims[2];

        byte[] pixels1 = renderPage(doc1, pageIndex, bmpW, bmpH);
        byte[] pixels2 = renderPage(doc2, pageIndex, bmpW, bmpH);
        if (pixels1 == null || pixels2 == null) return null;

        return diffPixels(pixels1, pixels2, bmpW, bmpH, effectiveDpi, threshold, pageIndex);
    }

    /**
     * Compute bitmap dimensions within the visual diff caps, scaling proportionally
     * when needed. Returns {width, height, effectiveDpi} or null for invalid input.
     */
    private static int[] computeBitmapSize(float pageWidth, float pageHeight, int dpi) {
        if (!(pageWidth > 0f) || !(pageHeight > 0f) || dpi <= 0) return null;
        double scale = dpi / 72.0;
        double rawW = pageWidth * scale;
        double rawH = pageHeight * scale;
        if (!Double.isFinite(rawW) || !Double.isFinite(rawH) || rawW < 1.0 || rawH < 1.0) {
            return null;
        }

        double w = rawW;
        double h = rawH;
        boolean scaled = false;
        if (w > MAX_VISUAL_DIM || h > MAX_VISUAL_DIM) {
            double factor = Math.min(MAX_VISUAL_DIM / w, MAX_VISUAL_DIM / h);
            w *= factor;
            h *= factor;
            scaled = true;
        }
        double maxPixels = MAX_VISUAL_BYTES / 4.0;
        if (w * h > maxPixels) {
            double factor = Math.sqrt(maxPixels / (w * h));
            w *= factor;
            h *= factor;
            scaled = true;
        }

        int bmpW = Math.max(1, Math.min(MAX_VISUAL_DIM, (int) w));
        int bmpH = Math.max(1, Math.min(MAX_VISUAL_DIM, (int) h));
        while ((long) bmpW * bmpH * 4 > MAX_VISUAL_BYTES) {
            if (bmpW >= bmpH) {
                bmpW--;
            } else {
                bmpH--;
            }
        }
        if (bmpW <= 0 || bmpH <= 0) return null;

        int effectiveDpi = dpi;
        if (scaled) {
            double factor = Math.min(bmpW / rawW, bmpH / rawH);
            effectiveDpi = Math.max(1, (int) Math.round(dpi * factor));
        }
        return new int[]{bmpW, bmpH, effectiveDpi};
    }

    /**
     * Compare two BGRX pixel buffers and return the changed region, or null when
     * identical within the threshold. Coordinates are converted to bottom-up PDF points.
     */
    static VisualChange diffPixels(byte[] pixels1, byte[] pixels2, int bmpW, int bmpH,
                                   int dpi, int threshold, int pageIndex) {
        if (pixels1 == null || pixels2 == null) {
            throw new IllegalArgumentException("pixel buffers must not be null");
        }
        if (bmpW <= 0 || bmpH <= 0) {
            throw new IllegalArgumentException("bitmap dimensions must be positive");
        }
        if (dpi <= 0) {
            throw new IllegalArgumentException("dpi must be positive");
        }
        if (threshold < 0 || threshold > 255) {
            throw new IllegalArgumentException("threshold must be in 0..255");
        }
        if ((long) bmpW * bmpH > Integer.MAX_VALUE / 4) {
            throw new IllegalArgumentException("bitmap dimensions are too large");
        }

        if (Arrays.equals(pixels1, pixels2)) return null;

        int minX = bmpW;
        int minY = bmpH;
        int maxX = -1;
        int maxY = -1;
        int diffCount = 0;
        long totalPixels = (long) bmpW * bmpH;
        int maxBytes = Math.min(pixels1.length, pixels2.length);
        long rowBytes = (long) bmpW * 4;

        for (int y = 0; y < bmpH; y++) {
            long rowBaseLong = y * rowBytes;
            if (rowBaseLong >= maxBytes) break;
            int rowBase = (int) rowBaseLong;
            int fullPixels = Math.min(bmpW, (maxBytes - rowBase) >>> 2);

            for (int x = 0; x < fullPixels; x++) {
                int idx = rowBase + (x << 2);
                int p1 = readPackedInt(pixels1, idx);
                int p2 = readPackedInt(pixels2, idx);
                if ((p1 & 0x00FFFFFF) == (p2 & 0x00FFFFFF)) continue;

                int db = Math.abs((p1 & 0xFF) - (p2 & 0xFF));
                int dg = Math.abs(((p1 >>> 8) & 0xFF) - ((p2 >>> 8) & 0xFF));
                int dr = Math.abs(((p1 >>> 16) & 0xFF) - ((p2 >>> 16) & 0xFF));
                if (db > threshold || dg > threshold || dr > threshold) {
                    diffCount++;
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }

            // Handle a trailing pixel that has RGB bytes but no alpha byte.
            if (fullPixels < bmpW) {
                int idx = rowBase + (fullPixels << 2);
                if (idx + 2 < maxBytes) {
                    int db = Math.abs(Byte.toUnsignedInt(pixels1[idx])
                            - Byte.toUnsignedInt(pixels2[idx]));
                    int dg = Math.abs(Byte.toUnsignedInt(pixels1[idx + 1])
                            - Byte.toUnsignedInt(pixels2[idx + 1]));
                    int dr = Math.abs(Byte.toUnsignedInt(pixels1[idx + 2])
                            - Byte.toUnsignedInt(pixels2[idx + 2]));
                    if (db > threshold || dg > threshold || dr > threshold) {
                        diffCount++;
                        int x = fullPixels;
                        if (x < minX) minX = x;
                        if (x > maxX) maxX = x;
                        if (y < minY) minY = y;
                        if (y > maxY) maxY = y;
                    }
                }
            }
        }

        if (maxX < 0) return null;

        float ptsPerPixel = 72.0f / dpi;
        Rect bounds = new Rect(
                minX * ptsPerPixel,
                (bmpH - 1 - maxY) * ptsPerPixel,
                (maxX - minX + 1) * ptsPerPixel,
                (maxY - minY + 1) * ptsPerPixel
        );
        float pct = (float) diffCount / totalPixels * 100f;
        return new VisualChange(pageIndex, bounds, pct);
    }

    private static int readPackedInt(byte[] pixels, int offset) {
        return (int) INT_VIEW.get(pixels, offset);
    }

    private static byte[] renderPage(PdfDocument doc, int pageIndex, int bmpW, int bmpH) {
        if (bmpW <= 0 || bmpH <= 0 || bmpW > MAX_VISUAL_DIM || bmpH > MAX_VISUAL_DIM) {
            return null;
        }
        long requiredBytes = (long) bmpW * bmpH * 4;
        if (requiredBytes > MAX_VISUAL_BYTES || requiredBytes > Integer.MAX_VALUE) return null;
        int rowBytes = bmpW * 4;

        try (PdfPage page = doc.page(pageIndex)) {
            MemorySegment rawPage = page.rawHandleForRead();
            MemorySegment bitmap;
            try {
                bitmap = (MemorySegment) RenderBindings.FPDFBitmap_Create.invokeExact(bmpW, bmpH, 0);
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                return null;
            }
            if (bitmap.equals(MemorySegment.NULL)) return null;

            try {
                try { RenderBindings.FPDFBitmap_FillRect.invokeExact(bitmap, 0, 0, bmpW, bmpH, 0xFFFFFFFFL); }
                catch (Throwable t) {
                    NativeRuntime.rethrowFatal(t);
                    return null;
                }

                int flags = RenderBindings.FPDF_PRINTING;
                try { RenderBindings.FPDF_RenderPageBitmap.invokeExact(bitmap, rawPage, 0, 0, bmpW, bmpH, 0, flags); }
                catch (Throwable t) {
                    NativeRuntime.rethrowFatal(t);
                    return null;
                }

                MemorySegment bufferPtr;
                try { bufferPtr = (MemorySegment) PageEditBindings.FPDFBitmap_GetBuffer.invokeExact(bitmap); }
                catch (Throwable t) {
                    NativeRuntime.rethrowFatal(t);
                    return null;
                }
                if (bufferPtr.equals(MemorySegment.NULL)) return null;

                int stride;
                try { stride = (int) PageEditBindings.FPDFBitmap_GetStride.invokeExact(bitmap); }
                catch (Throwable t) {
                    NativeRuntime.rethrowFatal(t);
                    return null;
                }
                if (stride <= 0 || stride < rowBytes) return null;

                long bufferSize;
                try {
                    bufferSize = Math.multiplyExact((long) stride, (long) bmpH);
                } catch (ArithmeticException e) {
                    return null;
                }
                if (bufferSize <= 0) return null;

                MemorySegment buffer = bufferPtr.reinterpret(bufferSize);

                // Copy to byte array (stride may differ from bmpW*4)
                byte[] pixels = new byte[(int) requiredBytes];
                for (int y = 0; y < bmpH; y++) {
                    MemorySegment.copy(buffer, ValueLayout.JAVA_BYTE, (long) y * stride,
                            pixels, y * rowBytes, rowBytes);
                }
                return pixels;
            } finally {
                try { PageEditBindings.FPDFBitmap_Destroy.invokeExact(bitmap); }
                catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            }
        }
    }

    static String extractPageText(PdfDocument doc, int pageIndex) {
        try (PdfPage page = doc.page(pageIndex)) {
            MemorySegment rawPage = page.rawHandleForRead();
            MemorySegment textPage;
            try {
                textPage = (MemorySegment) TextPageBindings.FPDFText_LoadPage.invokeExact(rawPage);
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                return "";
            }
            if (textPage.equals(MemorySegment.NULL)) return "";

            try {
                int charCount;
                try {
                    charCount = (int) TextPageBindings.FPDFText_CountChars.invokeExact(textPage);
                } catch (Throwable t) {
                    NativeRuntime.rethrowFatal(t);
                    return "";
                }
                if (charCount <= 0) return "";

                try (Arena arena = Arena.ofConfined()) {
                    MemorySegment buf = arena.allocate((long) (charCount + 1) * 2);
                    int actual;
                    try {
                        actual = (int) TextPageBindings.FPDFText_GetText.invokeExact(
                                textPage, 0, charCount, buf);
                    } catch (Throwable t) {
                        NativeRuntime.rethrowFatal(t);
                        return "";
                    }
                    return FfmHelper.fromWideString(buf, (long) actual * 2);
                }
            } finally {
                try { TextPageBindings.FPDFText_ClosePage.invokeExact(textPage); }
                catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            }
        }
    }

    private record EditOp(ChangeType type, String oldText, String newText) {}

    /**
     * Diff two line arrays with common prefix/suffix trimming and bounded Myers O(ND)
     * matching. Falls back to a clean delete/insert block if the edit distance is too large.
     */
    static List<TextChange> diffLines(String[] lines1, String[] lines2, int pageIndex) {
        if (lines1.length == 0 && lines2.length == 0) return List.of();

        int m = lines1.length;
        int n = lines2.length;
        int minLen = Math.min(m, n);
        int prefix = 0;
        while (prefix < minLen && lines1[prefix].equals(lines2[prefix])) {
            prefix++;
        }
        int suffix = 0;
        while (suffix < minLen - prefix
                && lines1[m - 1 - suffix].equals(lines2[n - 1 - suffix])) {
            suffix++;
        }

        int m2 = m - prefix - suffix;
        int n2 = n - prefix - suffix;
        if (m2 == 0 && n2 == 0) return List.of();

        List<EditOp> ops;
        if (m2 == 0) {
            ops = new ArrayList<>(n2);
            for (int j = prefix; j < prefix + n2; j++) {
                ops.add(new EditOp(ChangeType.INSERTION, "", lines2[j]));
            }
        } else if (n2 == 0) {
            ops = new ArrayList<>(m2);
            for (int i = prefix; i < prefix + m2; i++) {
                ops.add(new EditOp(ChangeType.DELETION, lines1[i], ""));
            }
        } else {
            String[] a = Arrays.copyOfRange(lines1, prefix, prefix + m2);
            String[] b = Arrays.copyOfRange(lines2, prefix, prefix + n2);
            ops = myersDiff(a, b, MAX_EDIT_DISTANCE);
            if (ops == null) {
                int paired = Math.min(m2, n2);
                ops = new ArrayList<>(Math.max(m2, n2));
                for (int i = 0; i < paired; i++) {
                    ops.add(new EditOp(ChangeType.MODIFICATION, a[i], b[i]));
                }
                for (int i = paired; i < m2; i++) {
                    ops.add(new EditOp(ChangeType.DELETION, a[i], ""));
                }
                for (int i = paired; i < n2; i++) {
                    ops.add(new EditOp(ChangeType.INSERTION, "", b[i]));
                }
            }
        }
        return mergeOps(ops, pageIndex);
    }

    /**
     * Bounded Myers diff using O(D^2) trace storage independent of the grid dimensions.
     * Returns null when the edit distance exceeds maxD.
     */
    private static List<EditOp> myersDiff(String[] a, String[] b, int maxD) {
        int n = a.length;
        int m = b.length;
        int max = Math.min(maxD, n + m);
        int offset = max + 1;
        int[] v = new int[2 * max + 3];
        List<int[]> trace = new ArrayList<>();

        for (int d = 0; d <= max; d++) {
            int winStart = offset - d;
            trace.add(Arrays.copyOfRange(v, winStart, offset + d + 1));
            for (int k = -d; k <= d; k += 2) {
                int x;
                if (k == -d || (k != d && v[offset + k - 1] < v[offset + k + 1])) {
                    x = v[offset + k + 1];
                } else {
                    x = v[offset + k - 1] + 1;
                }
                int y = x - k;
                while (x < n && y < m && a[x].equals(b[y])) {
                    x++;
                    y++;
                }
                v[offset + k] = x;
                if (x >= n && y >= m) {
                    return backtrackMyers(trace, a, b, d);
                }
            }
        }
        return null;
    }

    private static List<EditOp> backtrackMyers(List<int[]> trace, String[] a, String[] b,
                                                int editDistance) {
        List<EditOp> reversed = new ArrayList<>();
        int x = a.length;
        int y = b.length;
        for (int d = editDistance; d > 0; d--) {
            int[] prev = trace.get(d);
            int k = x - y;
            int prevK;
            if (k == -d || (k != d && prev[d + k - 1] < prev[d + k + 1])) {
                prevK = k + 1;
            } else {
                prevK = k - 1;
            }
            int prevX = prev[d + prevK];
            int prevY = prevX - prevK;
            while (x > prevX && y > prevY) {
                x--;
                y--;
            }
            if (x == prevX) {
                y--;
                reversed.add(new EditOp(ChangeType.INSERTION, "", b[y]));
            } else {
                x--;
                reversed.add(new EditOp(ChangeType.DELETION, a[x], ""));
            }
            x = prevX;
            y = prevY;
        }
        Collections.reverse(reversed);
        return reversed;
    }

    private static List<TextChange> mergeOps(List<EditOp> ops, int pageIndex) {
        List<TextChange> changes = new ArrayList<>(ops.size());
        for (int k = 0; k < ops.size(); k++) {
            EditOp op = ops.get(k);
            if (op.type == ChangeType.DELETION && k + 1 < ops.size()
                    && ops.get(k + 1).type == ChangeType.INSERTION) {
                changes.add(new TextChange(pageIndex, ChangeType.MODIFICATION,
                        op.oldText, ops.get(k + 1).newText));
                k++;
            } else if (op.type == ChangeType.INSERTION && k + 1 < ops.size()
                    && ops.get(k + 1).type == ChangeType.DELETION) {
                changes.add(new TextChange(pageIndex, ChangeType.MODIFICATION,
                        ops.get(k + 1).oldText, op.newText));
                k++;
            } else {
                changes.add(new TextChange(pageIndex, op.type, op.oldText, op.newText));
            }
        }
        return changes;
    }
}
