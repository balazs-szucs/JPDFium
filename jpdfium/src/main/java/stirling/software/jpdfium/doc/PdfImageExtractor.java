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
import java.util.List;
import java.util.Map;

/**
 * Extract images from PDF pages via page object enumeration.
 *
 * <p>Extraction covers images placed directly on the page, inline images
 * ({@code BI}..{@code ID}..{@code EI}, which PDFium materializes as image
 * objects), and images nested inside Form XObjects (enumerated recursively,
 * depth-capped like the image optimizer; bounds for nested images are in
 * form space, not page space).
 *
 * <p>Each {@link ExtractedImage} carries the encoded stream bytes verbatim
 * ({@code rawBytes}, the lossless copy) whenever PDFium reports them, plus
 * pixel data: packed BGRA when {@code bitsPerPixel == 32} (the normal case:
 * the rendered-bitmap path, or source samples converted to BGRA), otherwise
 * the decoded source samples in the image's own color space. The reported
 * color space is always the image's own, never a hardcoded guess.
 */
public final class PdfImageExtractor {

    private static final int FPDF_PAGEOBJ_IMAGE = 3;
    private static final int FPDF_PAGEOBJ_FORM = 5;
    private static final int MAX_FORM_DEPTH = 8;

    /**
     * Default ceiling for the declared pixel count of an extracted image.
     * Extraction materializes decoded pixels in memory, so an image past
     * this count is skipped before native decode can allocate it (a
     * dimension lie such as 20000x20000 over a tiny stream otherwise forces
     * a multi-gigabyte bitmap). Override with {@code jpdfium.maxExtractPixels}
     * (0 disables the bound). A finite {@code jpdfium.maxRenderPixels} set
     * by the caller tightens the bound further.
     */
    private static final long DEFAULT_MAX_EXTRACT_PIXELS = 268_435_456L;

    /** Upper bound for the verbatim raw-stream copy held in memory. */
    private static final long MAX_RAW_BYTES = 1L << 29;

    private PdfImageExtractor() {}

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
        int[] nextIndex = {0};
        for (int i = 0; i < objCount; i++) {
            MemorySegment obj;
            try {
                obj = (MemorySegment) PageEditBindings.FPDFPage_GetObject.invokeExact(rawPage, i);
            } catch (Throwable t) { continue; }
            collect(rawDoc, rawPage, obj, 0, pageIndex, i, nextIndex, images);
        }
        return Collections.unmodifiableList(images);
    }

    private static void collect(MemorySegment rawDoc, MemorySegment rawPage, MemorySegment obj, int depth,
                                int pageIndex, int objIndex, int[] nextIndex, List<ExtractedImage> images) {
        if (obj == null || obj.equals(MemorySegment.NULL)) return;

        int type;
        try {
            type = (int) PageEditBindings.FPDFPageObj_GetType.invokeExact(obj);
        } catch (Throwable t) { return; }

        if (type == FPDF_PAGEOBJ_IMAGE) {
            ExtractedImage img = extractOne(rawDoc, rawPage, obj, nextIndex[0], pageIndex, objIndex);
            if (img != null) {
                images.add(img);
                nextIndex[0]++;
            }
            return;
        }
        if (type == FPDF_PAGEOBJ_FORM && depth < MAX_FORM_DEPTH
                && PageEditBindings.formTraversalAvailable()) {
            int children;
            try {
                children = (int) PageEditBindings.FPDFFormObj_CountObjects.invokeExact(obj);
            } catch (Throwable t) { NativeRuntime.rethrowFatal(t); return; }
            if (children < 0) return;
            for (int i = 0; i < children; i++) {
                MemorySegment child = PageEditBindings.formObject(obj, i);
                collect(rawDoc, rawPage, child, depth + 1, pageIndex, i, nextIndex, images);
            }
        }
    }

    /** @deprecated the document handle is unused; use {@link #stats(MemorySegment)}. */
    @Deprecated(since = "1.3.3", forRemoval = true)
    @SuppressWarnings("unused")
    public static ImageStats stats(MemorySegment rawDoc, MemorySegment rawPage) {
        return stats(rawPage);
    }

    /**
     * Get image statistics for a page without extracting pixel data.
     * Counts include images nested in Form XObjects; the format breakdown
     * is keyed by the full filter chain (e.g. {@code ASCII85Decode,DCTDecode}).
     */
    public static ImageStats stats(MemorySegment rawPage) {
        int objCount;
        try {
            objCount = (int) PageEditBindings.FPDFPage_CountObjects.invokeExact(rawPage);
        } catch (Throwable t) { return new ImageStats(0, 0, Map.of()); }

        int[] total = {0};
        long[] totalRawBytes = {0};
        Map<String, Integer> formats = new HashMap<>();

        for (int i = 0; i < objCount; i++) {
            MemorySegment obj;
            try {
                obj = (MemorySegment) PageEditBindings.FPDFPage_GetObject.invokeExact(rawPage, i);
            } catch (Throwable t) { continue; }
            collectStats(obj, 0, total, totalRawBytes, formats);
        }

        return new ImageStats(total[0], totalRawBytes[0], Collections.unmodifiableMap(formats));
    }

    private static void collectStats(MemorySegment obj, int depth, int[] total, long[] totalRawBytes,
                                     Map<String, Integer> formats) {
        if (obj == null || obj.equals(MemorySegment.NULL)) return;

        int type;
        try { type = (int) PageEditBindings.FPDFPageObj_GetType.invokeExact(obj); }
        catch (Throwable t) { return; }

        if (type == FPDF_PAGEOBJ_FORM && depth < MAX_FORM_DEPTH
                && PageEditBindings.formTraversalAvailable()) {
            int children;
            try {
                children = (int) PageEditBindings.FPDFFormObj_CountObjects.invokeExact(obj);
            } catch (Throwable t) { NativeRuntime.rethrowFatal(t); return; }
            if (children < 0) return;
            for (int i = 0; i < children; i++) {
                collectStats(PageEditBindings.formObject(obj, i), depth + 1, total, totalRawBytes, formats);
            }
            return;
        }
        if (type != FPDF_PAGEOBJ_IMAGE) return;

        total[0]++;
        String filter = getFilterChain(obj);
        formats.merge(filter, 1, Integer::sum);

        try {
            long rawSize = (long) ImageObjBindings.FPDFImageObj_GetImageDataRaw.invokeExact(
                    obj, MemorySegment.NULL, 0L);
            if (rawSize > 0) totalRawBytes[0] += rawSize;
        } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
    }

    /** Effective extraction pixel ceiling: caller render budget if set, else the extraction default. */
    static long maxExtractPixels() {
        long renderCap = JpdfiumLib.maxRenderPixels();
        long extractCap = Long.getLong("jpdfium.maxExtractPixels", DEFAULT_MAX_EXTRACT_PIXELS);
        if (extractCap < 0) {
            throw new IllegalStateException(
                    "invalid jpdfium.maxExtractPixels=" + extractCap + " (use 0 for unlimited)");
        }
        if (extractCap == 0) return renderCap;
        if (renderCap == 0) return extractCap;
        return Math.min(renderCap, extractCap);
    }

    private static ExtractedImage extractOne(MemorySegment rawDoc, MemorySegment rawPage,
                                             MemorySegment obj, int imgIndex, int pageIndex, int objIndex) {
        try (Arena arena = Arena.ofConfined()) {
            int width = 0;
            int height = 0;
            int metaBpp = 0;
            ColorSpaceType colorSpace = ColorSpaceType.UNKNOWN;
            boolean metaOk = false;

            // Metadata first: it is free to read, tells the truth about the
            // image's own dimensions/depth/color space, and lets the
            // declared-size gate refuse dimension lies before any decode
            // allocates at the declared size.
            try {
                MemorySegment metaSeg = arena.allocate(ImageObjBindings.IMAGE_METADATA_LAYOUT);
                int ok = (int) ImageObjBindings.FPDFImageObj_GetImageMetadata.invokeExact(obj, rawPage, metaSeg);
                if (ok != 0) {
                    metaOk = true;
                    width = metaSeg.get(ValueLayout.JAVA_INT, 0);
                    height = metaSeg.get(ValueLayout.JAVA_INT, 4);
                    metaBpp = metaSeg.get(ValueLayout.JAVA_INT, 16);
                    colorSpace = ColorSpaceType.fromCode(metaSeg.get(ValueLayout.JAVA_INT, 20));
                    long cap = maxExtractPixels();
                    if (cap > 0 && width > 0 && height > 0 && width > cap / height) {
                        return null;
                    }
                }
            } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }

            // Lossless stream copy, always: the encoded bytes exactly as
            // stored (for a single DCT/JPX filter these are a usable JPEG /
            // JPEG 2000 codestream; for chained filters they are the encoded
            // intermediate, and ExtractedImage.save() declines the raw copy).
            byte[] rawBytes = fetchRawBytes(arena, obj);

            byte[] decodedBytes = null;
            int bpp = metaBpp;

            // Primary method: rendered bitmap (color-converted, SMask as
            // alpha, stencil painted in its content-stream color).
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
                            byte[] bitmapBytes = buf.reinterpret((long) stride * bmpH)
                                    .toArray(ValueLayout.JAVA_BYTE);
                            decodedBytes = repackRows(bitmapBytes, bmpW, bmpH, stride);
                            width = bmpW;
                            height = bmpH;
                            bpp = 32; // decodedBytes are packed BGRA on this path
                        }
                    } finally {
                        PageEditBindings.FPDFBitmap_Destroy.invokeExact(bmp);
                    }
                }
            } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }

            // Fallback: decoded source samples, normalized to packed BGRA
            // when the color space/depth combination is understood.
            if (decodedBytes == null) {
                byte[] samples = fetchDecodedSamples(arena, obj);
                if (samples != null && width > 0 && height > 0) {
                    byte[] converted = samplesToBgra(samples, width, height, metaBpp, colorSpace);
                    if (converted != null) {
                        decodedBytes = converted;
                        bpp = 32;
                    } else {
                        decodedBytes = samples;
                    }
                }
            }

            Rect bounds = getObjBounds(obj);
            String filter = getFilterChain(obj);

            if (width <= 0 || height <= 0) {
                return null;
            }
            if (!metaOk) {
                // No metadata: decodedBytes (if any) are BGRA from the
                // rendered bitmap; bpp already reflects that when set.
                if (bpp == 0 && decodedBytes != null) bpp = 32;
            }

            return new ExtractedImage(imgIndex, pageIndex, objIndex, width, height, bpp,
                    colorSpace, filter, bounds, rawBytes, decodedBytes);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return null;
        }
    }

    private static byte[] fetchRawBytes(Arena arena, MemorySegment obj) {
        try {
            long rawSize = (long) ImageObjBindings.FPDFImageObj_GetImageDataRaw.invokeExact(
                    obj, MemorySegment.NULL, 0L);
            if (rawSize <= 0 || rawSize > MAX_RAW_BYTES) return null;
            MemorySegment rawBuf = arena.allocate(rawSize);
            long written = (long) ImageObjBindings.FPDFImageObj_GetImageDataRaw.invokeExact(obj, rawBuf, rawSize);
            if (written <= 0) return null;
            return rawBuf.asSlice(0, Math.min(written, rawSize)).toArray(ValueLayout.JAVA_BYTE);
        } catch (Throwable t) { NativeRuntime.rethrowFatal(t); return null; }
    }

    private static byte[] fetchDecodedSamples(Arena arena, MemorySegment obj) {
        try {
            long decSize = (long) ImageObjBindings.FPDFImageObj_GetImageDataDecoded.invokeExact(
                    obj, MemorySegment.NULL, 0L);
            if (decSize <= 0) return null;
            long cap = maxExtractPixels();
            // Decoded size is derived from declared dimensions by PDFium;
            // the metadata gate already bounded those, but never trust a
            // size that disagrees wildly with the pixel ceiling.
            if (cap > 0 && decSize > cap * 8L) return null;
            MemorySegment decBuf = arena.allocate(decSize);
            long written = (long) ImageObjBindings.FPDFImageObj_GetImageDataDecoded.invokeExact(obj, decBuf, decSize);
            if (written <= 0) return null;
            return decBuf.asSlice(0, Math.min(written, decSize)).toArray(ValueLayout.JAVA_BYTE);
        } catch (Throwable t) { NativeRuntime.rethrowFatal(t); return null; }
    }

    /** Repack stride-padded bitmap rows into packed BGRA (no-op copy when already packed). */
    static byte[] repackRows(byte[] data, int width, int height, int stride) {
        int rowBytes = width * 4;
        if (stride == rowBytes) return data;
        if (stride < rowBytes || data.length < stride * height) return data;
        byte[] packed = new byte[rowBytes * height];
        for (int y = 0; y < height; y++) {
            System.arraycopy(data, y * stride, packed, y * rowBytes, rowBytes);
        }
        return packed;
    }

    /**
     * Convert decoded source samples to packed BGRA (alpha 255), or return
     * {@code null} when the color space/depth is not understood here
     * (indexed, separation, device-n, lab, pattern), leaving the caller to
     * expose the raw samples with their true metadata instead.
     *
     * <p>Supported: DeviceGray/CalGray (1 component), DeviceRGB/CalRGB
     * (3 components), DeviceCMYK (4 components, naive ink conversion:
     * {@code R=(255-C)(255-K)/255}), and ICCBased with 1/3/4 components,
     * at bits-per-component 1, 2, 4, 8, or 16. Rows are byte-aligned, as
     * the PDF image model requires.
     *
     * <p>The bundled PDFium metadata carries no bits-per-component (see
     * {@code ImageObjBindings.IMAGE_METADATA_LAYOUT}), and its
     * bits-per-pixel is not reliable for every color space (it reports 24
     * for DeviceCMYK/8 in this build), so the depth is derived here: the
     * candidate matching {@code bpp / components} wins when it fits;
     * otherwise the candidate whose byte-aligned row size matches the
     * sample length exactly (8, 1, 2, 4, 16 in that order); otherwise the
     * first fitting candidate. This is a last-resort path: the rendered
     * bitmap is only unavailable when native decode already failed.
     */
    static byte[] samplesToBgra(byte[] samples, int width, int height, int bpp, ColorSpaceType cs) {
        if (samples == null || width <= 0 || height <= 0) return null;
        int components = switch (cs) {
            case DEVICE_GRAY, CAL_GRAY -> 1;
            case DEVICE_RGB, CAL_RGB -> 3;
            case DEVICE_CMYK -> 4;
            case ICC_BASED -> (bpp == 8 || bpp == 16) ? 1
                    : (bpp == 24 || bpp == 3) ? 3
                    : (bpp == 32 || bpp == 4) ? 4
                    : -1;
            default -> -1;
        };
        if (components != 1 && components != 3 && components != 4) return null;
        int bpc = deriveBitsPerComponent(samples.length, width, height, components, bpp);
        if (bpc < 0) return null;

        long rowBits = (long) width * components * bpc;
        long rowBytes = (rowBits + 7) / 8;
        if (rowBytes * height > samples.length) return null;
        if (rowBytes > Integer.MAX_VALUE) return null;

        byte[] out = new byte[width * height * 4];
        int maxVal = bpc == 16 ? 65535 : (1 << bpc) - 1;
        int[] comp = new int[4];
        for (int y = 0; y < height; y++) {
            int rowOff = (int) (y * rowBytes);
            for (int x = 0; x < width; x++) {
                for (int c = 0; c < components; c++) {
                    long bitPos = ((long) x * components + c) * bpc;
                    int byteIdx = rowOff + (int) (bitPos / 8);
                    int shift = (int) (8 - bpc - (bitPos % 8));
                    int v;
                    if (bpc == 16) {
                        int hi = samples[byteIdx] & 0xFF;
                        int lo = samples[byteIdx + 1] & 0xFF;
                        v = (hi << 8) | lo;
                    } else if (bpc == 8) {
                        v = samples[byteIdx] & 0xFF;
                    } else {
                        v = ((samples[byteIdx] & 0xFF) >> shift) & maxVal;
                    }
                    comp[c] = v * 255 / maxVal;
                }
                int o = (y * width + x) * 4;
                switch (components) {
                    case 1 -> {
                        out[o] = out[o + 1] = out[o + 2] = (byte) comp[0];
                    }
                    case 3 -> {
                        out[o] = (byte) comp[2];
                        out[o + 1] = (byte) comp[1];
                        out[o + 2] = (byte) comp[0];
                    }
                    case 4 -> {
                        out[o] = (byte) ((255 - comp[2]) * (255 - comp[3]) / 255);
                        out[o + 1] = (byte) ((255 - comp[1]) * (255 - comp[3]) / 255);
                        out[o + 2] = (byte) ((255 - comp[0]) * (255 - comp[3]) / 255);
                    }
                    default -> throw new IllegalStateException("unreachable");
                }
                out[o + 3] = (byte) 0xFF;
            }
        }
        return out;
    }

    /** Depth derivation for {@link #samplesToBgra}; -1 when no candidate depth fits the samples. */
    static int deriveBitsPerComponent(long sampleLength, int width, int height, int components, int bpp) {
        int[] candidates = {8, 1, 2, 4, 16};
        long implied = (components > 0 && bpp % components == 0) ? bpp / components : -1;
        for (int candidate : candidates) {
            if (candidate == implied && rowBytesFor(width, components, candidate) * height <= sampleLength) {
                return candidate;
            }
        }
        for (int candidate : candidates) {
            if (rowBytesFor(width, components, candidate) * height == sampleLength) {
                return candidate;
            }
        }
        for (int candidate : candidates) {
            if (rowBytesFor(width, components, candidate) * height <= sampleLength) {
                return candidate;
            }
        }
        return -1;
    }

    private static long rowBytesFor(int width, int components, int bpc) {
        return ((long) width * components * bpc + 7) / 8;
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

    /**
     * Full filter chain as a comma-joined string ({@code "none"} when the
     * image has no filter, {@code "unknown"} when it cannot be read). A
     * single-filter image therefore reports exactly its filter name, as
     * before; a chained image such as ASCII85+DCT reports
     * {@code "ASCII85Decode,DCTDecode"} instead of only the first stage.
     */
    static String getFilterChain(MemorySegment obj) {
        try {
            int filterCount = (int) ImageObjBindings.FPDFImageObj_GetImageFilterCount.invokeExact(obj);
            if (filterCount <= 0) return "none";
            List<String> names = new ArrayList<>(filterCount);
            try (Arena arena = Arena.ofConfined()) {
                for (int i = 0; i < filterCount; i++) {
                    long needed = (long) ImageObjBindings.FPDFImageObj_GetImageFilter.invokeExact(
                            obj, i, MemorySegment.NULL, 0L);
                    if (needed <= 1) {
                        names.add("unknown");
                        continue;
                    }
                    MemorySegment buf = arena.allocate(needed);
                    long written = (long) ImageObjBindings.FPDFImageObj_GetImageFilter.invokeExact(obj, i, buf, needed);
                    names.add(FfmHelper.fromByteString(buf, written));
                }
            }
            return String.join(",", names);
        } catch (Throwable t) { return "unknown"; }
    }
}
