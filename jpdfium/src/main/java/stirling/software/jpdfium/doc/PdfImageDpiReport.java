package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.panama.ImageObjBindings;
import stirling.software.jpdfium.panama.PageEditBindings;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Report effective DPI for each embedded image and flag over-resolution images.
 *
 * <p>For each image object on each page, reports the native pixel dimensions,
 * the display size in points, and the effective DPI. Flags images above a threshold.
 *
 * <pre>{@code
 * try (PdfDocument doc = PdfDocument.open(Path.of("photos.pdf"))) {
 *     var report = PdfImageDpiReport.analyze(doc);
 *     report.images().forEach(System.out::println);
 * }
 * }</pre>
 */
public final class PdfImageDpiReport {

    private PdfImageDpiReport() {}

    /** DPI information for a single embedded image. */
    public record ImageDpi(
            int pageIndex,
            int objectIndex,
            int pixelWidth,
            int pixelHeight,
            float displayWidthPt,
            float displayHeightPt,
            float effectiveDpiX,
            float effectiveDpiY,
            boolean overResolution
    ) {
        @Override
        public String toString() {
            return String.format("page=%d obj=%d native=%dx%d display=%.0fx%.0fpt dpi=%.0fx%.0f%s",
                    pageIndex, objectIndex, pixelWidth, pixelHeight,
                    displayWidthPt, displayHeightPt, effectiveDpiX, effectiveDpiY,
                    overResolution ? " [OVER-RES]" : "");
        }
    }

    /** Report of all images in a document. */
    public record DpiReport(List<ImageDpi> images, int totalImages, int overResImages,
                             float maxDpi) {}

    /**
     * Analyze all pages for image DPI.
     *
     * @param doc          document to analyze
     * @param dpiThreshold images above this DPI are flagged as over-resolution
     * @return DPI report
     */
    public static DpiReport analyze(PdfDocument doc, float dpiThreshold) {
        List<ImageDpi> images = new ArrayList<>();

        for (int p = 0; p < doc.pageCount(); p++) {
            try (PdfPage page = doc.page(p)) {
                MemorySegment rawPage = page.rawHandleForRead();
                int objCount;
                try {
                    objCount = (int) PageEditBindings.FPDFPage_CountObjects.invokeExact(rawPage);
                } catch (Throwable t) { continue; }
                collect(rawPage, p, objCount, i -> {
                    try {
                        return (MemorySegment) PageEditBindings.FPDFPage_GetObject.invokeExact(rawPage, i);
                    } catch (Throwable t) { return MemorySegment.NULL; }
                }, 0, new java.util.HashSet<>(), dpiThreshold, images);
            }
        }

        int overRes = 0;
        float maxDpi = 0;
        for (ImageDpi img : images) {
            if (img.overResolution()) overRes++;
            maxDpi = Math.max(maxDpi, Math.max(img.effectiveDpiX(), img.effectiveDpiY()));
        }
        return new DpiReport(Collections.unmodifiableList(images), images.size(), overRes, maxDpi);
    }

    private interface ObjectGetter { MemorySegment get(int index); }

    private static void collect(MemorySegment rawPage, int pageIndex, int count, ObjectGetter getter,
                                int depth, java.util.Set<Long> path, float dpiThreshold, List<ImageDpi> out) {
        for (int i = 0; i < count; i++) {
            MemorySegment obj = getter.get(i);
            if (obj == null || obj.equals(MemorySegment.NULL)) continue;
            int type;
            try { type = (int) PageEditBindings.FPDFPageObj_GetType.invokeExact(obj); }
            catch (Throwable t) { continue; }
            if (type == 5 && depth < 32 && PageEditBindings.formTraversalAvailable()) {
                long identity = PageEditBindings.formObjectNumber(obj);
                if (identity == 0) identity = obj.address();
                if (!path.add(identity)) continue;
                try {
                    int children;
                    try {
                        children = (int) PageEditBindings.FPDFFormObj_CountObjects.invokeExact(obj);
                    } catch (Throwable t) { children = 0; }
                    if (children > 0) {
                        MemorySegment form = obj;
                        collect(rawPage, pageIndex, children, idx -> PageEditBindings.formObject(form, idx),
                                depth + 1, path, dpiThreshold, out);
                    }
                } finally {
                    path.remove(identity);
                }
                continue;
            }
            if (type != 3) continue;

            ImageDpi dpi = readImageDpi(obj, pageIndex, i, dpiThreshold);
            if (dpi != null) out.add(dpi);
        }
    }

    private static ImageDpi readImageDpi(MemorySegment obj, int pageIndex, int objectIndex, float dpiThreshold) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment widthSeg = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment heightSeg = arena.allocate(ValueLayout.JAVA_INT);
            int pixOk;
            try {
                pixOk = (int) ImageObjBindings.FPDFImageObj_GetImagePixelSize.invokeExact(
                        obj, widthSeg, heightSeg);
            } catch (Throwable t) { return null; }
            if (pixOk == 0) return null;

            int pixW = widthSeg.get(ValueLayout.JAVA_INT, 0);
            int pixH = heightSeg.get(ValueLayout.JAVA_INT, 0);

            MemorySegment left = arena.allocate(ValueLayout.JAVA_FLOAT);
            MemorySegment bottom = arena.allocate(ValueLayout.JAVA_FLOAT);
            MemorySegment right = arena.allocate(ValueLayout.JAVA_FLOAT);
            MemorySegment top = arena.allocate(ValueLayout.JAVA_FLOAT);
            try {
                int bOk = (int) PageEditBindings.FPDFPageObj_GetBounds.invokeExact(
                        obj, left, bottom, right, top);
                if (bOk == 0) return null;
            } catch (Throwable t) { return null; }

            float dispW = right.get(ValueLayout.JAVA_FLOAT, 0) - left.get(ValueLayout.JAVA_FLOAT, 0);
            float dispH = top.get(ValueLayout.JAVA_FLOAT, 0) - bottom.get(ValueLayout.JAVA_FLOAT, 0);
            if (dispW <= 0 || dispH <= 0) return null;

            float dpiX = pixW / (dispW / 72f);
            float dpiY = pixH / (dispH / 72f);
            boolean over = Math.max(dpiX, dpiY) > dpiThreshold;
            return new ImageDpi(pageIndex, objectIndex, pixW, pixH, dispW, dispH, dpiX, dpiY, over);
        }
    }

    /** Analyze with default 300 DPI threshold. */
    public static DpiReport analyze(PdfDocument doc) {
        return analyze(doc, 300f);
    }
}
