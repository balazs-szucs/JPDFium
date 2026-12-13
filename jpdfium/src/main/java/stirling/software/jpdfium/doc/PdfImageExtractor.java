package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.model.ColorSpaceType;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.panama.ImageObjBindings;
import stirling.software.jpdfium.panama.PageEditBindings;
import stirling.software.jpdfium.panama.FfmHelper;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Extract images from PDF pages via page object enumeration.
 *
 * <p>Decoded payloads are cached per document (see {@link DecodedImageCache}):
 * the same image XObject placed on many pages, or extracted repeatedly, is
 * decoded and rendered once and then served from the cache. The cache is
 * keyed by the document handle segment's identity (a fresh segment is minted
 * whenever the native handle is replaced, which is the generation barrier),
 * and within a document by a fingerprint of everything observable before
 * decoding that can change the result: the raw stream bytes (SHA-256),
 * pixel size, metadata bits-per-pixel and colour-space family, the filter
 * chain, the placement matrix and the object bounds.
 *
 * <p>Only images whose decode is fully determined by that fingerprint are
 * cached: opaque, unclipped, DeviceGray/DeviceRGB/DeviceCMYK images. Indexed
 * (palette), ICCBased, Cal* and Lab colour spaces carry dictionary parameters
 * the fingerprint cannot see; soft/hard masks add streams outside the raw
 * bytes; and a clip path reshapes the rendered bitmap without changing the
 * image. Those keep the previous decode-per-call behaviour. Dictionary
 * entries with no pre-decode probe at all (chiefly {@code /Decode} and
 * {@code /Interpolate}) remain a documented residual for distinct XObjects
 * with byte-identical streams: a shared XObject, the common repeated case,
 * always carries the same dictionary.
 */
public final class PdfImageExtractor {

    /** System property bounding the per-document decoded-image cache, in bytes. */
    public static final String CACHE_BYTES_PROPERTY = "jpdfium.imageExtractCacheBytes";

    private static final long DEFAULT_CACHE_BYTES = 64L * 1024 * 1024;
    private static final long MAX_CACHE_BYTES = 1024L * 1024 * 1024;
    /** Raw streams larger than this are not fingerprinted (the copy would dominate). */
    private static final long MAX_FINGERPRINT_RAW_BYTES = 128L * 1024 * 1024;

    private PdfImageExtractor() {}

    // ------------------------------------------------------------------
    // Per-document cache registry, keyed by raw document segment identity.
    // Keys are weak: a scope disappears when its segment is unreachable.
    // ------------------------------------------------------------------

    private static final ReferenceQueue<MemorySegment> SEGMENT_QUEUE = new ReferenceQueue<>();
    private static final Map<SegmentRef, DecodedImageCache> CACHES = new LinkedHashMap<>();

    private static final class SegmentRef extends WeakReference<MemorySegment> {
        private final int hash;

        SegmentRef(MemorySegment segment, boolean enqueue) {
            super(segment, enqueue ? SEGMENT_QUEUE : null);
            this.hash = System.identityHashCode(segment);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof SegmentRef that && get() != null && get() == that.get();
        }
    }

    private static long cacheBytesBound() {
        String value = System.getProperty(CACHE_BYTES_PROPERTY);
        if (value == null) return DEFAULT_CACHE_BYTES;
        try {
            long parsed = Long.parseLong(value.trim());
            if (parsed <= 0) return 0;
            return Math.min(parsed, MAX_CACHE_BYTES);
        } catch (NumberFormatException ignored) {
            return DEFAULT_CACHE_BYTES;
        }
    }

    private static void expungeStaleScopes() {
        SegmentRef stale;
        while ((stale = (SegmentRef) SEGMENT_QUEUE.poll()) != null) {
            CACHES.remove(stale);
        }
    }

    /** Returns (creating if needed) the cache scoped to this exact document segment, or null when disabled. */
    private static synchronized DecodedImageCache cacheFor(MemorySegment rawDoc) {
        if (rawDoc == null || rawDoc.equals(MemorySegment.NULL)) return null;
        long bound = cacheBytesBound();
        if (bound <= 0) return null;
        expungeStaleScopes();
        SegmentRef probe = new SegmentRef(rawDoc, false);
        DecodedImageCache cache = CACHES.get(probe);
        if (cache == null) {
            cache = new DecodedImageCache(bound);
            CACHES.put(new SegmentRef(rawDoc, true), cache);
        }
        return cache;
    }

    /**
     * Drops the decoded-image cache for a document handle. Called by
     * {@code PdfDocument} when the native handle is replaced or the document
     * is closed; raw-handle callers may call it after mutating a document
     * through the handle. The next extraction starts a fresh generation.
     */
    public static synchronized void invalidateDecodedImageCache(MemorySegment rawDoc) {
        if (rawDoc == null) return;
        expungeStaleScopes();
        CACHES.remove(new SegmentRef(rawDoc, false));
    }

    /** Test/diagnostic access to the cache scoped to a document segment (null when disabled or absent). */
    static synchronized DecodedImageCache decodedImageCacheFor(MemorySegment rawDoc) {
        if (rawDoc == null) return null;
        expungeStaleScopes();
        return CACHES.get(new SegmentRef(rawDoc, false));
    }

    /**
     * Extract all images from a page.
     *
     * @param rawDoc  raw FPDF_DOCUMENT
     * @param rawPage raw FPDF_PAGE
     * @param pageIndex 0-based page index
     * @return extracted images with metadata and pixel data
     */
    public static List<ExtractedImage> extract(MemorySegment rawDoc, MemorySegment rawPage, int pageIndex) {
        int objCount;
        try {
            objCount = (int) PageEditBindings.FPDFPage_CountObjects.invokeExact(rawPage);
        } catch (Throwable t) { return Collections.emptyList(); }

        List<ExtractedImage> images = new ArrayList<>();
        int imgIndex = 0;

        for (int i = 0; i < objCount; i++) {
            MemorySegment obj;
            try {
                obj = (MemorySegment) PageEditBindings.FPDFPage_GetObject.invokeExact(rawPage, i);
            } catch (Throwable t) { continue; }
            if (obj.equals(MemorySegment.NULL)) continue;

            int type;
            try {
                type = (int) PageEditBindings.FPDFPageObj_GetType.invokeExact(obj);
            } catch (Throwable t) { continue; }
            if (type != 3) continue; // 3 = IMAGE

            ExtractedImage img = extractOne(rawDoc, rawPage, obj, imgIndex, pageIndex, i);
            if (img != null) {
                images.add(img);
                imgIndex++;
            }
        }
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
     */
    public static ImageStats stats(MemorySegment rawPage) {
        int objCount;
        try {
            objCount = (int) PageEditBindings.FPDFPage_CountObjects.invokeExact(rawPage);
        } catch (Throwable t) { return new ImageStats(0, 0, Map.of()); }

        int total = 0;
        long totalRawBytes = 0;
        Map<String, Integer> formats = new HashMap<>();

        for (int i = 0; i < objCount; i++) {
            MemorySegment obj;
            try {
                obj = (MemorySegment) PageEditBindings.FPDFPage_GetObject.invokeExact(rawPage, i);
            } catch (Throwable t) { continue; }
            if (obj.equals(MemorySegment.NULL)) continue;

            int type;
            try { type = (int) PageEditBindings.FPDFPageObj_GetType.invokeExact(obj); }
            catch (Throwable t) { continue; }
            if (type != 3) continue;

            total++;
            String filter = getFirstFilter(obj);
            formats.merge(filter, 1, Integer::sum);

            try {
                long rawSize = (long) ImageObjBindings.FPDFImageObj_GetImageDataRaw.invokeExact(
                        obj, MemorySegment.NULL, 0L);
                totalRawBytes += rawSize;
            } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
        }

        return new ImageStats(total, totalRawBytes, Collections.unmodifiableMap(formats));
    }

    /** Pre-decode observables used for cache eligibility and the cache key. */
    private record Probe(
            int pixelWidth,
            int pixelHeight,
            boolean metaOk,
            int metaWidth,
            int metaHeight,
            int metaBitsPerPixel,
            int metaColorSpace,
            List<String> filters,
            String firstFilter,
            boolean hasTransparency,
            boolean transparencyKnown,
            int clipPaths,
            boolean matrixOk,
            float[] matrix,
            Rect bounds) {

        boolean eligible() {
            return metaOk
                    && pixelWidth > 0
                    && pixelHeight > 0
                    && metaWidth == pixelWidth
                    && metaHeight == pixelHeight
                    && metaBitsPerPixel > 0
                    && (metaColorSpace == ColorSpaceType.DEVICE_GRAY.code()
                            || metaColorSpace == ColorSpaceType.DEVICE_RGB.code()
                            || metaColorSpace == ColorSpaceType.DEVICE_CMYK.code())
                    && transparencyKnown
                    && !hasTransparency
                    && (clipPaths == -1 || clipPaths == 0) // -1: no clip reference; -2: probe unavailable
                    && matrixOk;
        }

        DecodedImageCache.Key key(int variant, byte[] rawBytes) {
            String hash = sha256Hex(rawBytes);
            return new DecodedImageCache.Key(
                    variant,
                    hash,
                    rawBytes.length,
                    pixelWidth,
                    pixelHeight,
                    metaBitsPerPixel,
                    metaColorSpace,
                    String.join("+", filters),
                    Float.floatToIntBits(matrix[0]),
                    Float.floatToIntBits(matrix[1]),
                    Float.floatToIntBits(matrix[2]),
                    Float.floatToIntBits(matrix[3]),
                    Float.floatToIntBits(matrix[4]),
                    Float.floatToIntBits(matrix[5]),
                    Float.floatToIntBits(bounds.x()),
                    Float.floatToIntBits(bounds.y()),
                    Float.floatToIntBits(bounds.width()),
                    Float.floatToIntBits(bounds.height()));
        }
    }

    private static final ThreadLocal<MessageDigest> SHA256 = ThreadLocal.withInitial(() -> {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    });

    private static String sha256Hex(byte[] bytes) {
        MessageDigest digest = SHA256.get();
        digest.reset();
        return HexFormat.of().formatHex(digest.digest(bytes));
    }

    private static Probe probe(MemorySegment obj, MemorySegment rawPage) {
        int pixelWidth = 0;
        int pixelHeight = 0;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment w = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment h = arena.allocate(ValueLayout.JAVA_INT);
            int ok = (int) ImageObjBindings.FPDFImageObj_GetImagePixelSize.invokeExact(obj, w, h);
            if (ok != 0) {
                pixelWidth = w.get(ValueLayout.JAVA_INT, 0);
                pixelHeight = h.get(ValueLayout.JAVA_INT, 0);
            }
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
        }

        boolean metaOk = false;
        int metaWidth = 0;
        int metaHeight = 0;
        int metaBpp = 0;
        int metaCs = ColorSpaceType.UNKNOWN.code();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment metaSeg = arena.allocate(ImageObjBindings.IMAGE_METADATA_LAYOUT);
            int ok = (int) ImageObjBindings.FPDFImageObj_GetImageMetadata.invokeExact(obj, rawPage, metaSeg);
            if (ok != 0) {
                metaOk = true;
                metaWidth = metaSeg.get(ValueLayout.JAVA_INT, 0);
                metaHeight = metaSeg.get(ValueLayout.JAVA_INT, 4);
                metaBpp = metaSeg.get(ValueLayout.JAVA_INT, 16);
                metaCs = metaSeg.get(ValueLayout.JAVA_INT, 20);
            }
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
        }

        List<String> filters = new ArrayList<>();
        String firstFilter;
        boolean filterError = false;
        try {
            int filterCount = (int) ImageObjBindings.FPDFImageObj_GetImageFilterCount.invokeExact(obj);
            for (int f = 0; f < filterCount; f++) {
                filters.add(getFilterName(obj, f));
            }
            firstFilter = filterCount <= 0 ? "none" : filters.get(0);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            filterError = true;
            firstFilter = "unknown";
        }
        if (filterError) filters = List.of("unknown");

        boolean transparencyKnown = ImageObjBindings.FPDFImageObj_HasTransparency != null;
        boolean hasTransparency = true; // unknown is treated as present (ineligible)
        if (transparencyKnown) {
            try {
                hasTransparency = (int) ImageObjBindings.FPDFImageObj_HasTransparency.invokeExact(obj) == 1;
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                transparencyKnown = false;
            }
        }

        int clipPaths = PageEditBindings.clipPathCount(obj);

        boolean matrixOk = false;
        float[] matrix = new float[6];
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment seg = arena.allocate(6 * Float.BYTES);
            int ok = (int) PageEditBindings.FPDFPageObj_GetMatrix.invokeExact(obj, seg);
            if (ok != 0) {
                matrixOk = true;
                for (int k = 0; k < 6; k++) {
                    matrix[k] = seg.get(ValueLayout.JAVA_FLOAT, (long) k * Float.BYTES);
                }
            }
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
        }

        Rect bounds = getObjBounds(obj);

        return new Probe(pixelWidth, pixelHeight, metaOk, metaWidth, metaHeight, metaBpp, metaCs,
                List.copyOf(filters), firstFilter, hasTransparency, transparencyKnown, clipPaths,
                matrixOk, matrix, bounds);
    }

    private static String getFilterName(MemorySegment obj, int index) throws Throwable {
        try (Arena arena = Arena.ofConfined()) {
            long needed = (long) ImageObjBindings.FPDFImageObj_GetImageFilter.invokeExact(
                    obj, index, MemorySegment.NULL, 0L);
            if (needed <= 1) return "none";
            MemorySegment buf = arena.allocate(needed);
            long written = (long) ImageObjBindings.FPDFImageObj_GetImageFilter.invokeExact(
                    obj, index, buf, needed);
            return FfmHelper.fromByteString(buf, written);
        }
    }

    /** Fetches the raw (still-filtered) stream bytes, or null when there are none / the size is refused. */
    private static byte[] fetchRawBytes(MemorySegment obj, long maxBytes) {
        try {
            long rawSize = ImageObjBindings.imageDataRawLength(obj);
            if (rawSize <= 0 || rawSize > maxBytes) return null;
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment rawBuf = arena.allocate(rawSize);
                long written = (long) ImageObjBindings.FPDFImageObj_GetImageDataRaw.invokeExact(
                        obj, rawBuf, rawSize);
                if (written < 0) written = 0;
                return rawBuf.asSlice(0, written).toArray(ValueLayout.JAVA_BYTE);
            }
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return null;
        }
    }

    private static ExtractedImage extractOne(MemorySegment rawDoc, MemorySegment rawPage,
                                              MemorySegment obj, int imgIndex, int pageIndex, int objIndex) {
        DecodedImageCache cache = cacheFor(rawDoc);
        Probe probe = cache != null ? probe(obj, rawPage) : null;

        DecodedImageCache.Key renderedKey = null;
        DecodedImageCache.Key decodedKey = null;
        byte[] rawForKey = null;
        if (cache != null && probe != null && probe.eligible()) {
            rawForKey = fetchRawBytes(obj, MAX_FINGERPRINT_RAW_BYTES);
            if (rawForKey != null && rawForKey.length > 0) {
                renderedKey = probe.key(DecodedImageCache.VARIANT_RENDERED, rawForKey);
                decodedKey = probe.key(DecodedImageCache.VARIANT_DECODED_SAMPLES, rawForKey);
                DecodedImageCache.Entry hit = cache.lookup(renderedKey, decodedKey);
                if (hit != null) {
                    // Defensive copies: the caller owns the returned arrays and may mutate them.
                    return new ExtractedImage(imgIndex, pageIndex, objIndex,
                            hit.width(), hit.height(), hit.bitsPerPixel(), hit.colorSpace(),
                            hit.filter(), hit.bounds(),
                            hit.rawBytes() == null ? null : hit.rawBytes().clone(),
                            hit.decodedBytes() == null ? null : hit.decodedBytes().clone());
                }
            } else {
                rawForKey = null;
            }
        }

        try (Arena arena = Arena.ofConfined()) {
            int width = 0;
            int height = 0;
            int bpp = 0;
            ColorSpaceType colorSpace = ColorSpaceType.UNKNOWN;
            byte[] decodedBytes = null;
            byte[] rawBytes = null;
            boolean rendered = false;

            // Primary method: use FPDFImageObj_GetRenderedBitmap for reliable pixel extraction
            try {
                MemorySegment bmp = (MemorySegment) ImageObjBindings.FPDFImageObj_GetRenderedBitmap
                        .invokeExact(rawDoc, rawPage, obj);
                if (!bmp.equals(MemorySegment.NULL)) {
                    try {
                        int bmpW = (int) PageEditBindings.FPDFBitmap_GetWidth.invokeExact(bmp);
                        int bmpH = (int) PageEditBindings.FPDFBitmap_GetHeight.invokeExact(bmp);
                        int stride = (int) PageEditBindings.FPDFBitmap_GetStride.invokeExact(bmp);
                        if (bmpW > 0 && bmpH > 0 && stride > 0) {
                            MemorySegment buf = (MemorySegment) PageEditBindings.FPDFBitmap_GetBuffer.invokeExact(bmp);
                            decodedBytes = buf.reinterpret((long) stride * bmpH)
                                    .toArray(ValueLayout.JAVA_BYTE);
                            width = bmpW;
                            height = bmpH;
                            bpp = 32; // RGBA bitmap is always 32 bpp
                            colorSpace = ColorSpaceType.DEVICE_RGB;
                            rendered = true;
                        }
                    } finally {
                        PageEditBindings.FPDFBitmap_Destroy.invokeExact(bmp);
                    }
                }
            } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }

            // If rendered bitmap failed, try metadata + raw data
            if (width == 0 || decodedBytes == null) {
                if (probe != null && probe.metaOk()) {
                    width = probe.metaWidth();
                    height = probe.metaHeight();
                    bpp = probe.metaBitsPerPixel();
                    colorSpace = ColorSpaceType.fromCode(probe.metaColorSpace());
                } else if (probe == null) {
                    MemorySegment metaSeg = arena.allocate(ImageObjBindings.IMAGE_METADATA_LAYOUT);
                    int metaOk;
                    try {
                        metaOk = (int) ImageObjBindings.FPDFImageObj_GetImageMetadata.invokeExact(obj, rawPage, metaSeg);
                    } catch (Throwable t) { metaOk = 0; }

                    if (metaOk != 0) {
                        width = metaSeg.get(ValueLayout.JAVA_INT, 0);
                        height = metaSeg.get(ValueLayout.JAVA_INT, 4);
                        bpp = metaSeg.get(ValueLayout.JAVA_INT, 16);
                        int cs = metaSeg.get(ValueLayout.JAVA_INT, 20);
                        colorSpace = ColorSpaceType.fromCode(cs);
                    }
                }

                // Raw data (reuse the fingerprint copy when one was fetched)
                if (rawForKey != null) {
                    rawBytes = rawForKey;
                } else {
                    rawBytes = fetchRawBytes(obj, Long.MAX_VALUE);
                }

                // Decoded data (pixels)
                try {
                    long decSize = (long) ImageObjBindings.FPDFImageObj_GetImageDataDecoded.invokeExact(
                            obj, MemorySegment.NULL, 0L);
                    if (decSize > 0) {
                        MemorySegment decBuf = arena.allocate(decSize);
                        long written = (long) ImageObjBindings.FPDFImageObj_GetImageDataDecoded.invokeExact(obj, decBuf, decSize);
                        decodedBytes = decBuf.asSlice(0, written).toArray(ValueLayout.JAVA_BYTE);
                    }
                } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            }

            // Bounds (if not already retrieved)
            Rect bounds = probe != null ? probe.bounds() : getObjBounds(obj);

            // Filter name (if not already retrieved)
            String filter = probe != null ? probe.firstFilter() : getFirstFilter(obj);

            // Skip images with no valid dimensions
            if (width <= 0 || height <= 0) {
                return null;
            }

            if (cache != null && decodedBytes != null) {
                DecodedImageCache.Key storeKey = rendered ? renderedKey : decodedKey;
                if (storeKey != null) {
                    cache.put(storeKey, new DecodedImageCache.Entry(
                            width, height, bpp, colorSpace, filter, bounds, rawBytes, decodedBytes));
                }
            }

            return new ExtractedImage(imgIndex, pageIndex, objIndex, width, height, bpp,
                    colorSpace, filter, bounds, rawBytes, decodedBytes);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return null;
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
        try {
            int filterCount = (int) ImageObjBindings.FPDFImageObj_GetImageFilterCount.invokeExact(obj);
            if (filterCount <= 0) return "none";
            return getFilterName(obj, 0);
        } catch (Throwable t) { return "unknown"; }
    }
}
