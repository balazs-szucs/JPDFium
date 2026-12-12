package stirling.software.jpdfium.internal;

import java.util.Optional;

/**
 * Pure-Java header pre-screens for JPX (JPEG 2000) and JBIG2 codestreams.
 *
 * <p>Both decoders used downstream (PDFium's {@code CJPX_Decoder} /
 * {@code CJBig2_Context} and the OpenJPEG bridge) allocate their work buffers
 * from dimensions declared inside the codestream itself (JPX SIZ, JBIG2
 * page-info / region segments), before any Java-side check on the PDF image
 * dictionary can run. A stream whose dictionary says 8x8 but whose codestream
 * declares 20000x20000 therefore allocates gigabytes natively from a
 * ~1.4 KB file (measured against the bundled natives) while every
 * dictionary-based gate passes. These guards parse only the declared headers
 * so callers can refuse such streams before handing bytes to a decoder.
 *
 * <p>The JPX scan mirrors pdf.js {@code JpxImage.parseImageProperties}
 * (anchored on the SOC+SIZ marker pair and validated against the declared
 * SIZ segment length) and the JBIG2 scan mirrors the segment-header walk in
 * PDFium's {@code CJBig2_Context::ParseSegmentHeader}, including skipping an
 * optional T.88 Annex D.4 file header exactly as pdf.js
 * {@code Jbig2Stream.stripFileHeader} does. Headers that cannot be found or
 * validated fail open (empty / -1): the downstream decoder remains the judge
 * of malformed-but-small streams, and only positively-declared oversize or
 * subsampled streams are refused here.
 *
 * <p>This class has no native dependencies and loads no natives, so it is
 * safe to use from class-initialization-sensitive paths and unit tests.
 */
public final class ImageStreamGuards {

    /** Parsed JPX main-header facts. Width/height are unsigned SIZ extents. */
    public record JpxHeader(long width, long height, int components, boolean subsampled,
                            int maxPrecision) {}

    private ImageStreamGuards() {}

    // ------------------------------------------------------------------ JPX

    /**
     * Locate and parse the SIZ segment of a raw (J2K) or JP2-boxed codestream.
     * The scan anchors on the SOC marker immediately followed by SIZ, so a
     * bare 0xFF51 inside entropy/box payload is not mistaken for SIZ unless a
     * SOC precedes it, and the declared segment length must match
     * {@code 38 + 3 * Csiz} exactly.
     */
    public static Optional<JpxHeader> jpxHeader(byte[] data) {
        if (data == null || data.length < 10) return Optional.empty();
        for (int i = 0; i + 1 < data.length; i++) {
            if ((data[i] & 0xFF) != 0xFF || (data[i + 1] & 0xFF) != 0x4F) continue;
            JpxHeader h = parseSiz(data, i + 2);
            if (h != null) return Optional.of(h);
        }
        return Optional.empty();
    }

    private static JpxHeader parseSiz(byte[] d, int p) {
        // FF51 Lsiz(2) Rsiz(2) Xsiz Ysiz XOsiz YOsiz XTsiz YTsiz TXOsiz TYOsiz Csiz(2) comps...
        if (p + 4 > d.length) return null;
        if ((d[p] & 0xFF) != 0xFF || (d[p + 1] & 0xFF) != 0x51) return null;
        int lsiz = u16(d, p + 2);
        if (lsiz < 38 + 3 || p + 2 + lsiz > d.length) return null;
        long xsiz = u32(d, p + 6), ysiz = u32(d, p + 10);
        long xosiz = u32(d, p + 14), yosiz = u32(d, p + 18);
        int csiz = u16(d, p + 38);
        if (csiz <= 0 || lsiz != 38 + 3 * csiz) return null;
        if (xsiz <= xosiz || ysiz <= yosiz) return null;
        boolean subsampled = false;
        int maxPrec = 0;
        for (int c = 0; c < csiz; c++) {
            int off = p + 40 + 3 * c;
            int ssiz = d[off] & 0xFF;
            maxPrec = Math.max(maxPrec, (ssiz & 0x7F) + 1);
            if ((d[off + 1] & 0xFF) != 1 || (d[off + 2] & 0xFF) != 1) subsampled = true;
        }
        return new JpxHeader(xsiz - xosiz, ysiz - yosiz, csiz, subsampled, maxPrec);
    }

    /** True when a parseable JPX header declares more than {@code capPixels} pixels. */
    public static boolean jpxExceedsPixelCap(byte[] data, long capPixels) {
        if (capPixels <= 0) return false;
        Optional<JpxHeader> h = jpxHeader(data);
        if (h.isEmpty()) return false;
        long w = h.get().width(), ht = h.get().height();
        return w > capPixels / ht;
    }

    /** True when any JPX component is subsampled relative to the image grid. */
    public static boolean jpxSubsampled(byte[] data) {
        return jpxHeader(data).map(JpxHeader::subsampled).orElse(false);
    }

    // ---------------------------------------------------------------- JBIG2

    private static final byte[] JBIG2_MAGIC = {
        (byte) 0x97, 0x4A, 0x42, 0x32, 0x0D, 0x0A, 0x1A, 0x0A
    };
    private static final int SEG_PAGE_INFORMATION = 48;
    private static final int SEG_END_OF_STRIPE = 50;
    private static final int MAX_SEGMENTS = 100_000;

    /**
     * Length of an optional JBIG2 file header (T.88 Annex D.4): 9 bytes, or 13
     * when the flags byte says a page-count field follows. Zero when absent.
     * Mirrors pdf.js {@code Jbig2Stream.stripFileHeader}.
     */
    public static int jbig2FileHeaderLength(byte[] data) {
        if (data == null || data.length < 9) return 0;
        for (int i = 0; i < JBIG2_MAGIC.length; i++) {
            if (data[i] != JBIG2_MAGIC[i]) return 0;
        }
        return (data[8] & 2) == 0 ? 13 : 9;
    }

    /**
     * Largest pixel count declared by any JBIG2 page-information or region
     * segment, saturated at {@link Long#MAX_VALUE}; -1 when no dimension
     * could be read. Unknown-height (striped) pages contribute via their
     * end-of-stripe bottom once seen. A file header, when present, is skipped
     * first: without the skip the magic parses as a bogus segment and the
     * scan silently reports nothing (the SOC ImageBudget bypass class).
     *
     * <p>Note: PDFium allocates its JBIG2 bitmap from the PDF dictionary
     * dimensions, so a segment-vs-dictionary mismatch alone does not imply a
     * native allocation of this size; use this only where the consumer
     * allocates from segment dimensions, or as a diagnostic.
     */
    public static long jbig2LargestBitmapPixels(byte[] data) {
        if (data == null || data.length == 0) return -1;
        int pos = Math.min(jbig2FileHeaderLength(data), data.length);
        long largest = -1;
        long pageWidth = 0, pageBottom = 0;
        for (int s = 0; s < MAX_SEGMENTS; s++) {
            // Segment number (4 bytes, as PDFium/SOC read it) + flags byte.
            if (pos + 6 > data.length) break;
            long number = u32(data, pos);
            int flags = data[pos + 4] & 0xFF;
            int type = flags & 0x3F;
            pos += 5;
            // Referred-to segment count: 3-bit field, 7 escapes to long format.
            if (pos >= data.length) break;
            int first = data[pos++] & 0xFF;
            long refs = first >>> 5;
            if (refs == 7) {
                if (pos + 4 > data.length) break;
                refs = u32(data, pos) & 0x1FFF_FFFFL;
                pos += 4;
                long retention = (refs + 8) / 8; // ceil((1 + refs) / 8)
                if (pos + retention > data.length) break;
                pos += (int) retention;
            }
            int refSize = number > 65536 ? 4 : number > 256 ? 2 : 1;
            if (pos + refs * refSize > data.length) break;
            pos += (int) (refs * refSize);
            int pageAssocSize = (flags & 0x40) != 0 ? 4 : 1;
            if (pos + pageAssocSize + 4 > data.length) break;
            pos += pageAssocSize;
            long length = u32(data, pos);
            pos += 4;
            // Dimensions are peeked, not consumed: the segment step below
            // advances past the full declared data length from data start.
            if (type == SEG_PAGE_INFORMATION && pos + 8 <= data.length) {
                pageWidth = u32(data, pos);
                long height = u32(data, pos + 4);
                pageBottom = height == 0xFFFF_FFFFL ? 0 : height;
            } else if (type == SEG_END_OF_STRIPE && pos + 4 <= data.length) {
                pageBottom = Math.max(pageBottom, u32(data, pos) + 1);
            } else if (isRegion(type) && pos + 8 <= data.length) {
                largest = Math.max(largest, saturatedPixels(u32(data, pos), u32(data, pos + 4)));
            }
            if (pageWidth > 0 && pageBottom > 0) {
                largest = Math.max(largest, saturatedPixels(pageWidth, pageBottom));
            }
            if (length == 0xFFFF_FFFFL || pos + length > data.length) break;
            pos += (int) length;
        }
        return largest;
    }

    /** True when a JBIG2 stream declares a bitmap larger than {@code capPixels}. */
    public static boolean jbig2ExceedsPixelCap(byte[] data, long capPixels) {
        if (capPixels <= 0) return false;
        return jbig2LargestBitmapPixels(data) > capPixels;
    }

    private static boolean isRegion(int type) {
        return switch (type) {
            case 4, 6, 7, 20, 22, 23, 36, 38, 39, 40, 42, 43 -> true;
            default -> false;
        };
    }

    private static long saturatedPixels(long w, long h) {
        if (w <= 0 || h <= 0) return 0;
        return h > Long.MAX_VALUE / w ? Long.MAX_VALUE : w * h;
    }

    // ------------------------------------------------------------- helpers

    private static int u16(byte[] d, int p) {
        return ((d[p] & 0xFF) << 8) | (d[p + 1] & 0xFF);
    }

    private static long u32(byte[] d, int p) {
        return ((d[p] & 0xFFL) << 24) | ((d[p + 1] & 0xFFL) << 16)
                | ((d[p + 2] & 0xFFL) << 8) | (d[p + 3] & 0xFFL);
    }
}
