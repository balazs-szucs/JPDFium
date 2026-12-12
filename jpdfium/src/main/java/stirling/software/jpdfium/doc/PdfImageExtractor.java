package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.model.ColorSpaceType;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.panama.ImageObjBindings;
import stirling.software.jpdfium.panama.JpdfiumLib;
import stirling.software.jpdfium.panama.PageEditBindings;
import stirling.software.jpdfium.panama.FfmHelper;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Extract images from PDF pages via page object enumeration.
 *
 * <p>Images are reported per placement, including images nested in form XObjects
 * (recursed to depth 32, cycle-guarded) and inline images, which PDFium exposes
 * as page objects. See {@link ExtractedImage} for the exact byte-field semantics:
 * stored {@code rawBytes} and stored-orientation {@code decodedBytes} always,
 * plus the placement-rendered {@code renderedBytes} bitmap when available.
 * Filter names are those PDFium reports; PDFium strips ASCII85/ASCIIHex
 * pre-filters, so a multi-filter image may report only its last filter.
 */
public final class PdfImageExtractor {

    private PdfImageExtractor() {}

    private static final int MAX_FORM_DEPTH = 32;

    /** Refuse to materialise a single encoded stream larger than this */
    private static final long MAX_RAW_BYTES = 1L << 29;

    /**
     * Extract all images from a page, recursing into form XObjects.
     *
     * @param rawDoc raw FPDF_DOCUMENT (may be used for the rendered bitmap)
     * @param rawPage raw FPDF_PAGE
     * @param pageIndex 0-based page index
     * @return extracted images with metadata and pixel data, in visit order
     */
    public static List<ExtractedImage> extract(MemorySegment rawDoc, MemorySegment rawPage, int pageIndex) {
        List<ExtractedImage> images = new ArrayList<>();
        walk(rawPage, obj -> {
            ExtractedImage img = extractOne(rawDoc, rawPage, obj.segment(), images.size(), pageIndex, obj.index());
            if (img != null) images.add(img);
        });
        return Collections.unmodifiableList(images);
    }

    /** @deprecated the document handle is unused; use {@link #stats(MemorySegment)}. */
    @Deprecated(since = "1.3.3", forRemoval = true)
    @SuppressWarnings("unused")
    public static ImageStats stats(MemorySegment rawDoc, MemorySegment rawPage) {
        return stats(rawPage);
    }

    /**
     * Get image statistics for a page without extracting pixel data.
     * Recurses into form XObjects, matching {@link #extract}.
     */
    public static ImageStats stats(MemorySegment rawPage) {
        int[] total = {0};
        long[] totalRawBytes = {0};
        Map<String, Integer> formats = new HashMap<>();
        walk(rawPage, obj -> {
            total[0]++;
            formats.merge(getFirstFilter(obj.segment()), 1, Integer::sum);
            try {
                long rawSize = ImageObjBindings.imageDataRawLength(obj.segment());
                if (rawSize > 0) totalRawBytes[0] += rawSize;
            } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
        });
        return new ImageStats(total[0], totalRawBytes[0], Collections.unmodifiableMap(formats));
    }

    private record FoundImage(MemorySegment segment, int index) {}

    private interface ImageVisitor { void visit(FoundImage image); }

    /** Depth-first walk of page objects, recursing into form XObjects */
    private static void walk(MemorySegment rawPage, ImageVisitor visitor) {
        int objCount;
        try {
            objCount = (int) PageEditBindings.FPDFPage_CountObjects.invokeExact(rawPage);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return;
        }
        if (objCount < 0) return;
        walkObjects(rawPage, objCount, i -> {
            try {
                return (MemorySegment) PageEditBindings.FPDFPage_GetObject.invokeExact(rawPage, i);
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                return null;
            }
        }, 0, new HashSet<>(), visitor);
    }

    private interface ObjectGetter { MemorySegment get(int index); }

    private static void walkObjects(MemorySegment unusedPage, int count, ObjectGetter getter,
                                    int depth, Set<Long> path, ImageVisitor visitor) {
        for (int i = 0; i < count; i++) {
            MemorySegment obj = getter.get(i);
            if (obj == null || obj.equals(MemorySegment.NULL)) continue;
            int type;
            try { type = (int) PageEditBindings.FPDFPageObj_GetType.invokeExact(obj); }
            catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                continue;
            }
            if (type == 3) {
                visitor.visit(new FoundImage(obj, i));
            } else if (type == 5 && depth < MAX_FORM_DEPTH && PageEditBindings.formTraversalAvailable()) {
                long identity = PageEditBindings.formObjectNumber(obj);
                if (identity == 0) identity = obj.address();
                if (!path.add(identity)) continue;
                try {
                    int children;
                    try {
                        children = (int) PageEditBindings.FPDFFormObj_CountObjects.invokeExact(obj);
                    } catch (Throwable t) {
                        NativeRuntime.rethrowFatal(t);
                        children = 0;
                    }
                    if (children > 0) {
                        MemorySegment form = obj;
                        walkObjects(unusedPage, children, idx -> PageEditBindings.formObject(form, idx),
                                depth + 1, path, visitor);
                    }
                } finally {
                    path.remove(identity);
                }
            }
        }
    }

    private static ExtractedImage extractOne(MemorySegment rawDoc, MemorySegment rawPage,
                                              MemorySegment obj, int imgIndex, int pageIndex, int objIndex) {
        try (Arena arena = Arena.ofConfined()) {
            int width = 0;
            int height = 0;
            int bpp = 0;
            ColorSpaceType colorSpace = ColorSpaceType.UNKNOWN;
            long maxPixels = JpdfiumLib.maxRenderPixels();
            long cap = maxPixels > 0 ? maxPixels : JpdfiumLib.HARD_MAX_RENDER_PIXELS;

            boolean metaOk = false;
            try {
                MemorySegment metaSeg = arena.allocate(ImageObjBindings.IMAGE_METADATA_LAYOUT);
                int ok = (int) ImageObjBindings.FPDFImageObj_GetImageMetadata.invokeExact(obj, rawPage, metaSeg);
                if (ok != 0) {
                    metaOk = true;
                    width = metaSeg.get(ValueLayout.JAVA_INT, 0);
                    height = metaSeg.get(ValueLayout.JAVA_INT, 4);
                    bpp = metaSeg.get(ValueLayout.JAVA_INT, 16);
                    colorSpace = ColorSpaceType.fromCode(metaSeg.get(ValueLayout.JAVA_INT, 20));
                    if (width > 0 && height > 0 && width > cap / height) {
                        return null;
                    }
                }
            } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }

            List<String> filters = getFilters(obj);
            String filter = filters.isEmpty() ? "none" : filters.getFirst();

            byte[] rawBytes = readRaw(obj, arena);

            if (metaOk && width > 0 && height > 0 && !isCodestreamFilter(filter)) {
                long decLen = decodedLength(obj);
                long pixels = (long) width * height;
                if (decLen > 0 && pixels > 0 && (decLen * 8) % pixels == 0) {
                    long derived = decLen * 8 / pixels;
                    if (derived >= 1 && derived <= 64 && isWholeBpp(derived) && derived != bpp) {
                        bpp = (int) derived;
                    }
                }
            }

            boolean hasTransparency = hasTransparency(obj);

            byte[] decodedBytes = null;
            boolean decodedIsNormalizedBitmap = false;
            BitmapCopy bitmap = readBitmap(obj, arena, ImageObjBindings.FPDFImageObj_GetBitmap, cap);
            if (bitmap.bytes() != null) {
                decodedBytes = bitmap.bytes();
                decodedIsNormalizedBitmap = true;
                if (width <= 0) width = bitmap.width();
                if (height <= 0) height = bitmap.height();
            }
            if (decodedBytes == null) {
                decodedBytes = readDecodedSamples(obj, arena);
            }

            byte[] renderedBytes = null;
            if (rawDoc != null && !rawDoc.equals(MemorySegment.NULL)) {
                renderedBytes = readBitmap(obj, arena, ImageObjBindings.FPDFImageObj_GetRenderedBitmap,
                        cap, rawDoc, rawPage).bytes();
            }

            if (width <= 0 || height <= 0) {
                return null;
            }

            Rect bounds = getObjBounds(obj);
            return new ExtractedImage(imgIndex, pageIndex, objIndex, width, height, bpp,
                    colorSpace, filter, bounds, rawBytes, decodedBytes,
                    filters, hasTransparency, renderedBytes, decodedIsNormalizedBitmap);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return null;
        }
    }

    private record BitmapCopy(int width, int height, byte[] bytes) {}

    private static boolean isCodestreamFilter(String filter) {
        return "DCTDecode".equals(filter) || "JPXDecode".equals(filter) || "JBIG2Decode".equals(filter);
    }

    private static boolean isWholeBpp(long derived) {
        return switch ((int) derived) {
            case 1, 2, 4, 8, 16, 24, 32, 48, 64 -> true;
            default -> false;
        };
    }

    private static long decodedLength(MemorySegment obj) {
        try {
            long len = ImageObjBindings.imageDataDecodedLength(obj);
            return Math.max(len, 0);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return 0;
        }
    }

    private static boolean hasTransparency(MemorySegment obj) {
        try {
            if (ImageObjBindings.FPDFImageObj_HasTransparency == null) return false;
            return (int) ImageObjBindings.FPDFImageObj_HasTransparency.invokeExact(obj) != 0;
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return false;
        }
    }

    private static byte[] readRaw(MemorySegment obj, Arena arena) {
        try {
            long rawSize = ImageObjBindings.imageDataRawLength(obj);
            if (rawSize <= 0 || rawSize > MAX_RAW_BYTES) return null;
            MemorySegment rawBuf = arena.allocate(rawSize);
            long written = (long) ImageObjBindings.FPDFImageObj_GetImageDataRaw.invokeExact(obj, rawBuf, rawSize);
            if (written <= 0) return null;
            return rawBuf.asSlice(0, Math.min(written, rawSize)).toArray(ValueLayout.JAVA_BYTE);
        } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                return null;
            }
    }

    private static byte[] readDecodedSamples(MemorySegment obj, Arena arena) {
        try {
            long decSize = ImageObjBindings.imageDataDecodedLength(obj);
            if (decSize <= 0 || decSize > MAX_RAW_BYTES) return null;
            MemorySegment decBuf = arena.allocate(decSize);
            long written = (long) ImageObjBindings.FPDFImageObj_GetImageDataDecoded.invokeExact(obj, decBuf, decSize);
            if (written <= 0) return null;
            return decBuf.asSlice(0, Math.min(written, decSize)).toArray(ValueLayout.JAVA_BYTE);
        } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                return null;
            }
    }

    private static BitmapCopy readBitmap(MemorySegment obj, Arena arena, java.lang.invoke.MethodHandle handle, long cap) {
        return readBitmap(obj, arena, handle, cap, null, null);
    }

    private static BitmapCopy readBitmap(MemorySegment obj, Arena arena, java.lang.invoke.MethodHandle handle,
                                         long cap, MemorySegment rawDoc, MemorySegment rawPage) {
        MemorySegment bmp = MemorySegment.NULL;
        try {
            bmp = rawDoc == null
                    ? (MemorySegment) handle.invokeExact(obj)
                    : (MemorySegment) handle.invokeExact(rawDoc, rawPage, obj);
            if (bmp.equals(MemorySegment.NULL)) return new BitmapCopy(0, 0, null);
            int w = (int) PageEditBindings.FPDFBitmap_GetWidth.invokeExact(bmp);
            int h = (int) PageEditBindings.FPDFBitmap_GetHeight.invokeExact(bmp);
            int stride = (int) PageEditBindings.FPDFBitmap_GetStride.invokeExact(bmp);
            if (w <= 0 || h <= 0 || stride <= 0) return new BitmapCopy(w, h, null);
            if (w > cap / h) return new BitmapCopy(w, h, null);
            MemorySegment buf = (MemorySegment) PageEditBindings.FPDFBitmap_GetBuffer.invokeExact(bmp);
            byte[] bytes = buf.reinterpret((long) stride * h).toArray(ValueLayout.JAVA_BYTE);
            return new BitmapCopy(w, h, bytes);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return new BitmapCopy(0, 0, null);
        } finally {
            if (!bmp.equals(MemorySegment.NULL)) {
                try { PageEditBindings.FPDFBitmap_Destroy.invokeExact(bmp); }
                catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            }
        }
    }

    private static Rect getObjBounds(MemorySegment obj) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment l = arena.allocate(ValueLayout.JAVA_FLOAT);
            MemorySegment b = arena.allocate(ValueLayout.JAVA_FLOAT);
            MemorySegment r = arena.allocate(ValueLayout.JAVA_FLOAT);
            MemorySegment t = arena.allocate(ValueLayout.JAVA_FLOAT);
            int ok = (int) PageEditBindings.FPDFPageObj_GetBounds.invokeExact(obj, l, b, r, t);
            if (ok == 0) return new Rect(0, 0, 0, 0);
            float left = l.get(ValueLayout.JAVA_FLOAT, 0);
            float bottom = b.get(ValueLayout.JAVA_FLOAT, 0);
            float right = r.get(ValueLayout.JAVA_FLOAT, 0);
            float top = t.get(ValueLayout.JAVA_FLOAT, 0);
            return new Rect(left, bottom, right - left, top - bottom);
        } catch (Throwable e) { return new Rect(0, 0, 0, 0); }
    }

    private static String getFirstFilter(MemorySegment obj) {
        List<String> filters = getFilters(obj);
        return filters.isEmpty() ? "none" : filters.getFirst();
    }

    private static List<String> getFilters(MemorySegment obj) {
        try {
            int filterCount = (int) ImageObjBindings.FPDFImageObj_GetImageFilterCount.invokeExact(obj);
            if (filterCount <= 0) return List.of();
            List<String> filters = new ArrayList<>(filterCount);
            try (Arena arena = Arena.ofConfined()) {
                for (int i = 0; i < filterCount; i++) {
                    long needed = (long) ImageObjBindings.FPDFImageObj_GetImageFilter.invokeExact(
                            obj, i, MemorySegment.NULL, 0L);
                    if (needed <= 1) continue;
                    MemorySegment buf = arena.allocate(needed);
                    long written = (long) ImageObjBindings.FPDFImageObj_GetImageFilter.invokeExact(obj, i, buf, needed);
                    if (written > 1) filters.add(FfmHelper.fromByteString(buf, written));
                }
            }
            return Collections.unmodifiableList(filters);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return List.of();
        }
    }
}
