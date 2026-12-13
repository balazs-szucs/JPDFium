package stirling.software.jpdfium.internal;

import java.util.Set;

/**
 * Pure-Java segment-header walk for JBIG2 codestreams, used to refuse
 * count/size bombs before the bytes reach PDFium's JBIG2 decoder.
 *
 * <p>PDFium's {@code CJBig2_Context} allocates one segment object (plus map
 * entries) per segment header it parses and retains global segments for the
 * whole decode. The headers are only ~11 bytes each, so a ~1.6 MB crafted
 * stream can declare 150k segments, and a {@code /JBIG2Globals} stream can
 * declare a single global segment of 70 MB inside a 19-byte file. Neither
 * fact is visible in the PDF image dictionary, so dictionary-based checks
 * alone cannot stop them; this walk reads only the declared headers
 * (segment number, flags, referred-to count, page association, length -
 * T.88 section 7.2) and never segment contents.
 *
 * <p>Semantics: a walk that completes cleanly within the caps returns no
 * violation. A walk that exceeds a cap, or whose declared lengths overrun
 * the buffer after at least one segment header was parsed confidently,
 * reports a violation. Callers that hold bytes which may not be a bare
 * embedded-organisation JBIG2 stream at all (for example a still-filtered
 * stream) should fail open when no segment could be counted, because then
 * the walk proved nothing about the stream; see {@code PdfImageExtractor}.
 * {@link #validateGlobalsStream(byte[])} is the strict variant for streams
 * that are globals by construction.
 *
 * <p>This class has no native dependencies and loads no natives.
 */
public final class Jbig2GlobalsGuard {

    /** Hard cap on segments walked in one JBIG2 stream. */
    public static final int MAX_SEGMENTS = 100_000;

    /** Hard cap on retained global segments in one stream. */
    public static final int MAX_GLOBAL_SEGMENTS = 4_096;

    /** Hard cap on cumulative declared length of global segments. */
    public static final long MAX_GLOBAL_DECLARED_BYTES = 64L * 1024 * 1024;

    /** Hard cap on one segment header's referred-to segment count. */
    public static final long MAX_REFERRED_PER_SEGMENT = 1_000_000L;

    private static final long UNKNOWN_LENGTH = 0xFFFF_FFFFL;

    private static final byte[] JBIG2_MAGIC = {
        (byte) 0x97, 0x4A, 0x42, 0x32, 0x0D, 0x0A, 0x1A, 0x0A
    };

    // Segment types PDFium retains as globals across pages: symbol
    // dictionary (0), pattern dictionary (16), and the profiles/tables/
    // colour-palette group (52-54). The total-segment and declared-length
    // caps below bound any other retained type regardless of this list.
    private static final Set<Integer> GLOBAL_TYPES = Set.of(0, 16, 52, 53, 54);

    /**
     * Outcome of a header walk. {@code violation} is {@code null} when the
     * stream stayed within every cap and its declared lengths fitted the
     * buffer; otherwise it names the first cap or structural failure.
     * {@code segmentCount} counts only fully parsed headers.
     */
    public record Walk(int segmentCount, int globalSegmentCount,
                       long declaredBytes, long globalDeclaredBytes,
                       boolean complete, String violation) {}

    private Jbig2GlobalsGuard() {}

    /** Walk a main (page) JBIG2 stream the way {@code PdfImageExtractor} does. */
    public static Walk inspect(byte[] data) {
        return inspect(data, false);
    }

    /**
     * Walk a JBIG2 stream. When {@code globalsStream} is true every segment
     * counts as global, matching the PDF rule that a {@code /JBIG2Globals}
     * stream contains only global segments.
     */
    public static Walk inspect(byte[] data, boolean globalsStream) {
        if (data == null || data.length == 0) {
            return new Walk(0, 0, 0, 0, true, null);
        }
        int pos = 0;
        int header = fileHeaderLength(data);
        if (header < 0) {
            return new Walk(0, 0, 0, 0, false, "truncated JBIG2 file header");
        }
        pos = header;

        int segments = 0;
        int globals = 0;
        long declared = 0;
        long globalDeclared = 0;

        while (pos < data.length) {
            // Segment number (4 bytes) + flags (1) is the minimum header.
            if (pos + 6 > data.length) {
                return new Walk(segments, globals, declared, globalDeclared, false,
                        "truncated segment header at offset " + pos);
            }
            long number = u32(data, pos);
            int flags = data[pos + 4] & 0xFF;
            int type = flags & 0x3F;
            pos += 5;

            int first = data[pos++] & 0xFF;
            long refs = first >>> 5;
            if (refs == 7) {
                if (pos + 4 > data.length) {
                    return new Walk(segments, globals, declared, globalDeclared, false,
                            "truncated referred-to count at offset " + pos);
                }
                refs = u32(data, pos) & 0x1FFF_FFFFL;
                pos += 4;
                if (refs > MAX_REFERRED_PER_SEGMENT) {
                    return new Walk(segments, globals, declared, globalDeclared, false,
                            "segment " + number + " declares " + refs
                                    + " referred-to segments (cap " + MAX_REFERRED_PER_SEGMENT + ")");
                }
                long retention = (refs + 8) / 8; // ceil((refs + 1) / 8)
                if (pos + retention > data.length) {
                    return new Walk(segments, globals, declared, globalDeclared, false,
                            "retention flags for segment " + number + " overrun the stream");
                }
                pos += (int) retention;
            }
            int refSize = number > 65536 ? 4 : number > 256 ? 2 : 1;
            if (pos + refs * refSize > data.length) {
                return new Walk(segments, globals, declared, globalDeclared, false,
                        "referred-to segment numbers for segment " + number + " overrun the stream");
            }
            pos += (int) (refs * refSize);

            int pageAssocSize = (flags & 0x40) != 0 ? 4 : 1;
            if (pos + pageAssocSize + 4 > data.length) {
                return new Walk(segments, globals, declared, globalDeclared, false,
                        "truncated length field for segment " + number);
            }
            pos += pageAssocSize;
            long length = u32(data, pos);
            pos += 4;

            segments++;
            boolean global = globalsStream || GLOBAL_TYPES.contains(type);
            long effective = length == UNKNOWN_LENGTH ? (data.length - pos) : length;
            declared += effective;
            if (global) {
                globals++;
                globalDeclared += effective;
            }
            if (segments > MAX_SEGMENTS) {
                return new Walk(segments, globals, declared, globalDeclared, false,
                        "segment count exceeds " + MAX_SEGMENTS);
            }
            if (globals > MAX_GLOBAL_SEGMENTS) {
                return new Walk(segments, globals, declared, globalDeclared, false,
                        "global segment count exceeds " + MAX_GLOBAL_SEGMENTS);
            }
            if (global && globalDeclared > MAX_GLOBAL_DECLARED_BYTES) {
                return new Walk(segments, globals, declared, globalDeclared, false,
                        "global segments declare " + globalDeclared
                                + " bytes (cap " + MAX_GLOBAL_DECLARED_BYTES + ")");
            }
            if (length == UNKNOWN_LENGTH) {
                return new Walk(segments, globals, declared, globalDeclared, true, null);
            }
            if (pos + length > data.length) {
                return new Walk(segments, globals, declared, globalDeclared, false,
                        "segment " + number + " declares " + length
                                + " bytes but only " + (data.length - pos) + " remain");
            }
            pos += (int) length;
        }
        return new Walk(segments, globals, declared, globalDeclared, true, null);
    }

    /**
     * Strict validation for a stream that is globals by construction
     * (a PDF {@code /JBIG2Globals} stream): every segment counts as global
     * and any structural failure is a violation.
     */
    public static String validateGlobalsStream(byte[] globals) {
        return inspect(globals, true).violation();
    }

    /** True when a main JBIG2 stream must be refused before native decode. */
    public static boolean exceedsCaps(byte[] data) {
        Walk walk = inspect(data, false);
        return walk.violation() != null && walk.segmentCount() > 0;
    }

    /**
     * Length of an optional T.88 Annex D.4 file header: 13 bytes when the
     * flags byte says a page-count field follows, otherwise 9; 0 when no
     * file header is present; -1 when the magic starts but is truncated.
     */
    static int fileHeaderLength(byte[] data) {
        if (data == null || data.length < JBIG2_MAGIC.length) return 0;
        for (int i = 0; i < JBIG2_MAGIC.length; i++) {
            if (data[i] != JBIG2_MAGIC[i]) return 0;
        }
        if (data.length < 9) return -1;
        int len = (data[8] & 2) == 0 ? 13 : 9;
        return data.length < len ? -1 : len;
    }

    private static long u32(byte[] d, int p) {
        return ((d[p] & 0xFFL) << 24) | ((d[p + 1] & 0xFFL) << 16)
                | ((d[p + 2] & 0xFFL) << 8) | (d[p + 3] & 0xFFL);
    }
}
