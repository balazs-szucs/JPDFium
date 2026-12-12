package stirling.software.jpdfium.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.util.Optional;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.RepairLib;

/**
 * Header pre-screen guards for JPX/JBIG2 codestreams. Streams are synthesized
 * byte-by-byte in the exact on-disk layouts the downstream decoders parse
 * (JPX SIZ per ISO 15444-1, JBIG2 segment headers per T.88 / PDFium).
 */
class ImageStreamGuardsTest {

    private static final long CAP = 268_435_456L; // JpdfiumLib.HARD_MAX_RENDER_PIXELS

    // ------------------------------------------------------------ builders

    private static void u16(ByteArrayOutputStream b, int v) {
        b.write((v >>> 8) & 0xFF);
        b.write(v & 0xFF);
    }

    private static void u32(ByteArrayOutputStream b, long v) {
        b.write((int) (v >>> 24) & 0xFF);
        b.write((int) (v >>> 16) & 0xFF);
        b.write((int) (v >>> 8) & 0xFF);
        b.write((int) v & 0xFF);
    }

    /** SOC + SIZ with one component spec per {precision, xRsiz, yRsiz} row. */
    private static byte[] jpx(long xsiz, long ysiz, long xosiz, long yosiz, int[][] comps) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(0xFF);
        b.write(0x4F);
        b.write(0xFF);
        b.write(0x51);
        u16(b, 38 + 3 * comps.length);
        u16(b, 0); // Rsiz (2 bytes)
        u32(b, xsiz);
        u32(b, ysiz);
        u32(b, xosiz);
        u32(b, yosiz);
        u32(b, xsiz); // XTsiz
        u32(b, ysiz); // YTsiz
        u32(b, 0); // TXOsiz
        u32(b, 0); // TYOsiz
        u16(b, comps.length);
        for (int[] c : comps) {
            b.write(c[0] - 1); // Ssiz: precision-1, unsigned
            b.write(c[1]);
            b.write(c[2]);
        }
        return b.toByteArray();
    }

    /** One JBIG2 segment: number(4) flags refs pageAssoc length data. */
    private static byte[] jbig2Segment(long number, int type, byte[] data) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        u32(b, number);
        b.write(type & 0x3F);
        b.write(0); // referred-to count 0
        b.write(0); // page association (1 byte)
        u32(b, data.length);
        b.write(data, 0, data.length);
        return b.toByteArray();
    }

    private static byte[] pageInfo(long w, long h) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        u32(b, w);
        u32(b, h);
        b.write(new byte[11], 0, 11); // resolution/flags/striping fields
        return b.toByteArray();
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (byte[] p : parts) b.write(p, 0, p.length);
        return b.toByteArray();
    }

    private static byte[] jbig2FileHeader(boolean withPageCount) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(new byte[] {(byte) 0x97, 0x4A, 0x42, 0x32, 0x0D, 0x0A, 0x1A, 0x0A}, 0, 8);
        b.write(withPageCount ? 0x01 : 0x02);
        if (withPageCount) u32(b, 1);
        return b.toByteArray();
    }

    // ---------------------------------------------------------------- JPX

    @Test
    void jpxHeaderParsesSiz() {
        Optional<ImageStreamGuards.JpxHeader> h =
                ImageStreamGuards.jpxHeader(jpx(1200, 900, 0, 0, new int[][] {{8, 1, 1}}));
        assertTrue(h.isPresent());
        assertEquals(1200, h.get().width());
        assertEquals(900, h.get().height());
        assertEquals(1, h.get().components());
        assertFalse(h.get().subsampled());
        assertEquals(8, h.get().maxPrecision());
    }

    @Test
    void jpxHeaderParsesRealCodestreamPrefix() {
        // First 45 bytes of a real OpenJPEG-produced 1200x900 1-component
        // codestream (SOC+SIZ, Rsiz is 2 bytes): anchors the field offsets
        // to the wire format rather than to the synth builder above.
        byte[] real = {
            (byte) 0xFF, 0x4F, (byte) 0xFF, 0x51, 0x00, 0x29, 0x00, 0x00,
            0x00, 0x00, 0x04, (byte) 0xB0, 0x00, 0x00, 0x03, (byte) 0x84,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x04, (byte) 0xB0, 0x00, 0x00, 0x03, (byte) 0x84,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x01, 0x07, 0x01, 0x01
        };
        Optional<ImageStreamGuards.JpxHeader> h = ImageStreamGuards.jpxHeader(real);
        assertTrue(h.isPresent());
        assertEquals(1200, h.get().width());
        assertEquals(900, h.get().height());
        assertEquals(1, h.get().components());
        assertFalse(h.get().subsampled());
        assertEquals(8, h.get().maxPrecision());
    }

    @Test
    void jpxHeaderFoundAfterJp2BoxPrefixAndWithOrigin() {
        byte[] prefixed = concat(new byte[64], jpx(100, 80, 10, 10, new int[][] {{8, 1, 1}, {8, 1, 1}, {8, 1, 1}}));
        Optional<ImageStreamGuards.JpxHeader> h = ImageStreamGuards.jpxHeader(prefixed);
        assertTrue(h.isPresent());
        assertEquals(90, h.get().width());
        assertEquals(70, h.get().height());
        assertEquals(3, h.get().components());
    }

    @Test
    void jpxSizLieExceedsCap() {
        // Dictionary says 8x8; SIZ declares 20000x20000 valid-zero tiles.
        byte[] lie = jpx(20000, 20000, 0, 0, new int[][] {{8, 1, 1}});
        assertTrue(ImageStreamGuards.jpxExceedsPixelCap(lie, CAP));
        assertFalse(ImageStreamGuards.jpxExceedsPixelCap(jpx(1200, 900, 0, 0, new int[][] {{8, 1, 1}}), CAP));
        assertFalse(ImageStreamGuards.jpxExceedsPixelCap(lie, 0)); // non-positive cap disables
    }

    @Test
    void jpxSubsampledComponentDetected() {
        byte[] sub = jpx(32, 32, 0, 0, new int[][] {{8, 1, 1}, {8, 2, 1}, {8, 2, 1}});
        assertTrue(ImageStreamGuards.jpxSubsampled(sub));
        assertFalse(ImageStreamGuards.jpxSubsampled(jpx(32, 32, 0, 0, new int[][] {{8, 1, 1}})));
    }

    @Test
    void jpxHeaderRejectsMalformed() {
        assertTrue(ImageStreamGuards.jpxHeader(new byte[] {1, 2, 3}).isEmpty());
        byte[] bad = jpx(10, 10, 0, 0, new int[][] {{8, 1, 1}});
        bad[5] = 0x7F; // corrupt Lsiz -> inconsistent with Csiz
        assertTrue(ImageStreamGuards.jpxHeader(bad).isEmpty());
        // Xsiz <= XOsiz is not a positive extent.
        assertTrue(ImageStreamGuards.jpxHeader(jpx(10, 10, 10, 0, new int[][] {{8, 1, 1}})).isEmpty());
        assertTrue(ImageStreamGuards.jpxHeader(null).isEmpty());
    }

    // --------------------------------------------------------------- JBIG2

    @Test
    void jbig2PageInfoPixels() {
        byte[] stream = jbig2Segment(1, 48, pageInfo(200, 80));
        assertEquals(16_000, ImageStreamGuards.jbig2LargestBitmapPixels(stream));
        assertFalse(ImageStreamGuards.jbig2ExceedsPixelCap(stream, CAP));
    }

    @Test
    void jbig2HugePageInfoExceedsCap() {
        byte[] stream = jbig2Segment(1, 48, pageInfo(100_000, 100_000));
        assertEquals(10_000_000_000L, ImageStreamGuards.jbig2LargestBitmapPixels(stream));
        assertTrue(ImageStreamGuards.jbig2ExceedsPixelCap(stream, CAP));
    }

    @Test
    void jbig2FileHeaderIsSkippedNotMisparsed() {
        byte[] body = jbig2Segment(1, 48, pageInfo(100_000, 100_000));
        byte[] with13 = concat(jbig2FileHeader(true), body);
        byte[] with9 = concat(jbig2FileHeader(false), body);
        assertEquals(13, ImageStreamGuards.jbig2FileHeaderLength(with13));
        assertEquals(9, ImageStreamGuards.jbig2FileHeaderLength(with9));
        assertEquals(0, ImageStreamGuards.jbig2FileHeaderLength(body));
        // Without the skip the magic desyncs the scan and reports nothing;
        // both header forms must size exactly like the bare stream.
        assertEquals(10_000_000_000L, ImageStreamGuards.jbig2LargestBitmapPixels(with13));
        assertEquals(10_000_000_000L, ImageStreamGuards.jbig2LargestBitmapPixels(with9));
    }

    @Test
    void jbig2UnknownLengthAndTruncationStopScan() {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        u32(b, 1);
        b.write(48);
        b.write(0);
        b.write(0);
        u32(b, 0xFFFF_FFFFL);
        b.write(pageInfo(200, 80), 0, 19);
        assertEquals(16_000, ImageStreamGuards.jbig2LargestBitmapPixels(b.toByteArray()));
        assertEquals(-1, ImageStreamGuards.jbig2LargestBitmapPixels(new byte[] {0, 0}));
        assertEquals(-1, ImageStreamGuards.jbig2LargestBitmapPixels(null));
    }

    @Test
    void jbig2SecondSegmentFoundAfterFirst() {
        byte[] stream = concat(
                jbig2Segment(1, 48, pageInfo(10, 10)),
                jbig2Segment(2, 48, pageInfo(500, 400)));
        assertEquals(200_000, ImageStreamGuards.jbig2LargestBitmapPixels(stream));
    }

    // -------------------------------------------------- RepairLib wiring

    // RepairLib's class init loads the native library; where no natives are
    // built (bare worktrees) these two wiring tests abort instead of failing.
    // In stub/CI builds they run normally (the refusal happens pre-native).
    private static void assumeNativeLoaded() {
        try {
            NativeLoader.ensureLoaded();
        } catch (Throwable t) {
            Assumptions.abort("no loadable natives in this environment: " + t);
        }
    }

    @Test
    void repairLibRefusesSizLieBeforeNativeDecode() {
        assumeNativeLoaded();
        byte[] lie = jpx(20000, 20000, 0, 0, new int[][] {{8, 1, 1}});
        String json = RepairLib.validateJpxStream(lie);
        assertTrue(json != null && json.contains("\"status\":\"unreadable\""), json);
        assertTrue(json.contains("exceeds the hard ceiling"), json);
        assertNull(RepairLib.jpxToRaw(lie));
    }

    @Test
    void repairLibRefusesSubsampledJpxToRaw() {
        assumeNativeLoaded();
        byte[] sub = jpx(32, 32, 0, 0, new int[][] {{8, 1, 1}, {8, 2, 2}, {8, 2, 2}});
        assertNull(RepairLib.jpxToRaw(sub));
    }
}
