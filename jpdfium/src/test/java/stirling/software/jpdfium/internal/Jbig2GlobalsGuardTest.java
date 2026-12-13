package stirling.software.jpdfium.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import org.junit.jupiter.api.Test;

/**
 * Crafted JBIG2 segment-header probes for {@link Jbig2GlobalsGuard}: count
 * bombs, declared-size bombs, referred-to bombs and truncation, plus the
 * legitimate shapes that must keep passing.
 */
class Jbig2GlobalsGuardTest {

    @Test
    void legitSegmentsPassBothModes() {
        byte[] data = concat(segment(0, 48, 19), segment(1, 38, 45));
        Jbig2GlobalsGuard.Walk walk = Jbig2GlobalsGuard.inspect(data);
        assertNull(walk.violation(), walk.toString());
        assertTrue(walk.complete());
        assertEquals(2, walk.segmentCount());
        assertEquals(0, walk.globalSegmentCount());
        assertFalse(Jbig2GlobalsGuard.exceedsCaps(data));
        assertNull(Jbig2GlobalsGuard.validateGlobalsStream(data));
    }

    @Test
    void bilevelFixturePasses() throws IOException {
        byte[] data;
        try (InputStream in = getClass().getResourceAsStream("/images/redact-codecs/bilevel.jbig2")) {
            assertNotNull(in);
            data = in.readAllBytes();
        }
        assertEquals(2, Jbig2GlobalsGuard.inspect(data).segmentCount());
        assertNull(Jbig2GlobalsGuard.inspect(data).violation());
        assertFalse(Jbig2GlobalsGuard.exceedsCaps(data));
    }

    @Test
    void emptyAndNullPass() {
        assertNull(Jbig2GlobalsGuard.inspect(null).violation());
        assertNull(Jbig2GlobalsGuard.inspect(new byte[0]).violation());
        assertFalse(Jbig2GlobalsGuard.exceedsCaps(null));
    }

    @Test
    void unknownLengthLastSegmentPasses() {
        byte[] data = concat(segment(0, 48, 19), segmentUnknown(1, 38, 7));
        Jbig2GlobalsGuard.Walk walk = Jbig2GlobalsGuard.inspect(data);
        assertNull(walk.violation(), walk.toString());
        assertTrue(walk.complete());
        assertEquals(2, walk.segmentCount());
    }

    @Test
    void globalsCountBombRejected() {
        // 5000 symbol-dictionary (global) segments in 55 KB.
        byte[] data = repeated(segmentTemplate(0), 5000);
        assertNotNull(Jbig2GlobalsGuard.validateGlobalsStream(data));
        assertTrue(Jbig2GlobalsGuard.exceedsCaps(data),
                Jbig2GlobalsGuard.inspect(data).toString());
        assertTrue(Jbig2GlobalsGuard.inspect(data, true).globalSegmentCount()
                > Jbig2GlobalsGuard.MAX_GLOBAL_SEGMENTS);
    }

    @Test
    void mainSegmentCountBombRejected() {
        // 100001 empty page-information segments in ~1.1 MB.
        byte[] data = repeated(segmentTemplate(48), Jbig2GlobalsGuard.MAX_SEGMENTS + 1);
        Jbig2GlobalsGuard.Walk walk = Jbig2GlobalsGuard.inspect(data);
        assertNotNull(walk.violation());
        assertTrue(walk.violation().contains("segment count"), walk.toString());
        assertTrue(Jbig2GlobalsGuard.exceedsCaps(data));
    }

    @Test
    void globalsDeclaredSizeBombRejected() {
        // One global segment declaring 70 MB in a 19-byte stream.
        byte[] data = segment(0, 0, 70_000_000, 8);
        assertNotNull(Jbig2GlobalsGuard.validateGlobalsStream(data));
        assertTrue(Jbig2GlobalsGuard.exceedsCaps(data),
                Jbig2GlobalsGuard.inspect(data).toString());
    }

    @Test
    void declaredLengthOverrunRejected() {
        byte[] data = segment(0, 48, 100, 3);
        assertNotNull(Jbig2GlobalsGuard.inspect(data).violation());
        assertTrue(Jbig2GlobalsGuard.exceedsCaps(data));
    }

    @Test
    void refsBombRejectedStrictAndAfterFirstSegment() {
        byte[] bomb = refsEscapeSegment(0, 0, 0x1FFF_FFFF, 16);
        assertNotNull(Jbig2GlobalsGuard.validateGlobalsStream(bomb));
        // After one confidently walked segment the extractor gate fires too.
        assertTrue(Jbig2GlobalsGuard.exceedsCaps(concat(segment(0, 48, 0), bomb)));
    }

    @Test
    void fileHeaderSkippedAndBombStillCaught() {
        byte[] legit = concat(fileHeader(true), segment(0, 48, 19), segment(1, 38, 45));
        assertNull(Jbig2GlobalsGuard.inspect(legit).violation(),
                Jbig2GlobalsGuard.inspect(legit).toString());
        byte[] bomb = concat(fileHeader(false), repeated(segmentTemplate(0), 5000));
        assertNotNull(Jbig2GlobalsGuard.validateGlobalsStream(bomb));
        assertTrue(Jbig2GlobalsGuard.exceedsCaps(bomb));
    }

    // --- crafted segment builders (embedded organisation, no refs) ---

    private static byte[] segment(int number, int type, int declaredLength) {
        return segment(number, type, declaredLength, declaredLength);
    }

    private static byte[] segment(int number, int type, int declaredLength, int payloadBytes) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeU32(out, number);
        out.write(type);
        out.write(0); // referred-to count 0
        out.write(0); // page association 0
        writeU32(out, declaredLength);
        out.writeBytes(new byte[payloadBytes]);
        return out.toByteArray();
    }

    private static byte[] segmentUnknown(int number, int type, int payloadBytes) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeU32(out, number);
        out.write(type);
        out.write(0);
        out.write(0);
        writeU32(out, 0xFFFF_FFFFL);
        out.writeBytes(new byte[payloadBytes]);
        return out.toByteArray();
    }

    private static byte[] refsEscapeSegment(int number, int type, long refs, int trailingBytes) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeU32(out, number);
        out.write(type);
        out.write(0xE0); // referred-to count 7 = escape to long format
        writeU32(out, refs);
        out.writeBytes(new byte[trailingBytes]);
        return out.toByteArray();
    }

    /** One 11-byte empty segment template; numbers are filled in per copy. */
    private static byte[] segmentTemplate(int type) {
        return segment(0, type, 0);
    }

    private static byte[] repeated(byte[] segment, int times) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < times; i++) {
            byte[] copy = segment.clone();
            copy[0] = (byte) (i >>> 24);
            copy[1] = (byte) (i >>> 16);
            copy[2] = (byte) (i >>> 8);
            copy[3] = (byte) i;
            out.writeBytes(copy);
        }
        return out.toByteArray();
    }

    private static byte[] fileHeader(boolean unknownPages) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[] {(byte) 0x97, 0x4A, 0x42, 0x32, 0x0D, 0x0A, 0x1A, 0x0A});
        out.write(unknownPages ? 0x02 : 0x00); // bit 1 set = no page-count field follows
        out.write(0); // organisation type: sequential
        if (!unknownPages) {
            writeU32(out, 1);
        }
        return out.toByteArray();
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    private static void writeU32(ByteArrayOutputStream out, long value) {
        out.write((byte) (value >>> 24));
        out.write((byte) (value >>> 16));
        out.write((byte) (value >>> 8));
        out.write((byte) value);
    }
}
