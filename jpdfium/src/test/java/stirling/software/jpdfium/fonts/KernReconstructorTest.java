package stirling.software.jpdfium.fonts;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.model.ShapedGlyph;
import stirling.software.jpdfium.panama.FontLib;
import stirling.software.jpdfium.panama.NativeRuntime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Kern pooling across embedded copies of one family.
 *
 * <p>Unit cases use synthetic single-face SFNT programs built below and only claim
 * what the pure-Java parser can see. The DejaVu Serif cases strip the committed
 * test font by renaming its directory tags, reconstruct from the intact copy, and
 * shape through HarfBuzz when the full native bridge is present; expected totals
 * live in {@code synth/kern-reconstruct/shaping.txt}.
 */
class KernReconstructorTest {

    // ---------- synthetic SFNT builder ----------

    private static byte[] sfnt(Map<String, byte[]> tables) {
        List<Map.Entry<String, byte[]>> entries = new ArrayList<>(tables.entrySet());
        int n = entries.size();
        int header = 12 + 16 * n;
        int cursor = header;
        int[] offsets = new int[n];
        for (int i = 0; i < n; i++) {
            cursor = (cursor + 3) & ~3;
            offsets[i] = cursor;
            cursor += entries.get(i).getValue().length;
        }
        ByteBuffer b = ByteBuffer.allocate(cursor);
        b.putInt(0x00010000);
        b.putShort((short) n);
        for (int i = 0; i < n; i++) {
            int record = 12 + i * 16;
            String tag = entries.get(i).getKey();
            for (int c = 0; c < 4; c++) b.put(record + c, (byte) tag.charAt(c));
            b.putInt(record + 8, offsets[i]);
            b.putInt(record + 12, entries.get(i).getValue().length);
            b.position(offsets[i]);
            b.put(entries.get(i).getValue());
        }
        return b.array();
    }

    private static byte[] cmapFormat4(Map<Integer, Integer> cpToGid) {
        // cmap table wrapper: version 0, one (3,1) record at offset 12, then format 4.
        List<Integer> cps = new ArrayList<>(new TreeMap<>(cpToGid).keySet());
        int segCount = cps.size() + 1;
        int subLength = 16 + 8 * segCount;
        ByteBuffer b = ByteBuffer.allocate(12 + subLength);
        b.putShort((short) 0);
        b.putShort((short) 1);
        b.putShort((short) 3);
        b.putShort((short) 1);
        b.putInt(12);
        b.position(12);
        int length = subLength;
        b.putShort((short) 4);
        b.putShort((short) length);
        b.putShort((short) 0);
        b.putShort((short) (2 * segCount));
        int endCodes = 12 + 14; // subtable starts after the 12-byte cmap wrapper
        int startCodes = endCodes + 2 * segCount + 2;
        int idDeltas = startCodes + 2 * segCount;
        for (int i = 0; i < segCount; i++) {
            boolean last = i == segCount - 1;
            int cp = last ? 0xFFFF : cps.get(i);
            int gid = last ? 1 : cpToGid.get(cp);
            b.putShort(endCodes + 2 * i, (short) cp);
            b.putShort(startCodes + 2 * i, (short) cp);
            b.putShort(idDeltas + 2 * i, (short) (gid - cp));
        }
        return b.array();
    }

    private static byte[] nameTable(Map<Integer, String> names) {
        List<Map.Entry<Integer, String>> entries = new ArrayList<>(names.entrySet());
        int count = entries.size();
        int stringsAt = 6 + 12 * count;
        int total = stringsAt;
        byte[][] encoded = new byte[count][];
        for (int i = 0; i < count; i++) {
            encoded[i] = entries.get(i).getValue().getBytes(StandardCharsets.UTF_16BE);
            total += encoded[i].length;
        }
        ByteBuffer b = ByteBuffer.allocate(total);
        b.putShort((short) 0);
        b.putShort((short) count);
        b.putShort((short) stringsAt);
        int offset = 0;
        for (int i = 0; i < count; i++) {
            int record = 6 + i * 12;
            b.putShort(record, (short) 3);
            b.putShort(record + 2, (short) 1);
            b.putShort(record + 4, (short) 0x409);
            b.putShort(record + 6, entries.get(i).getKey().shortValue());
            b.putShort(record + 8, (short) encoded[i].length);
            b.putShort(record + 10, (short) offset);
            offset += encoded[i].length;
        }
        b.position(stringsAt);
        for (byte[] data : encoded) b.put(data);
        return b.array();
    }

    private static byte[] head(int unitsPerEm) {
        ByteBuffer b = ByteBuffer.allocate(54);
        b.putInt(8, 0);
        b.putShort(18, (short) unitsPerEm);
        return b.array();
    }

    private static byte[] kernFormat0(Map<Long, Integer> pairs) {
        return kernFormat0(pairs, pairs.size());
    }

    private static byte[] kernFormat0(Map<Long, Integer> pairs, int declaredPairs) {
        // uint16 version 0, uint16 nTables, then subtable: version, length, coverage,
        // nPairs, searchRange, entrySelector, rangeShift, pairs.
        ByteBuffer b = ByteBuffer.allocate(18 + 6 * pairs.size());
        b.putShort((short) 0);
        b.putShort((short) 1);
        b.putShort((short) 0);
        b.putShort((short) (14 + 6 * pairs.size()));
        b.putShort((short) 1);
        b.putShort((short) declaredPairs);
        b.position(18); // skip searchRange/entrySelector/rangeShift (zero-filled)
        for (Map.Entry<Long, Integer> pair : pairs.entrySet()) {
            b.putShort((short) (pair.getKey() >> 32));
            b.putShort((short) pair.getKey().longValue());
            b.putShort(pair.getValue().shortValue());
        }
        return b.array();
    }

    private static long pack(int left, int right) {
        return ((long) left << 32) | (right & 0xFFFF_FFFFL);
    }

    private static byte[] font(
            String family, String subfamily, String postScript, int unitsPerEm,
            Map<Integer, Integer> cpToGid, Map<Long, Integer> kernPairs) {
        Map<String, byte[]> tables = new HashMap<>();
        tables.put("cmap", cmapFormat4(cpToGid));
        tables.put("head", head(unitsPerEm));
        Map<Integer, String> names = new HashMap<>();
        names.put(1, family);
        names.put(2, subfamily);
        names.put(4, postScript);
        names.put(6, postScript);
        tables.put("name", nameTable(names));
        tables.put("maxp", new byte[6]);
        if (kernPairs != null) tables.put("kern", kernFormat0(new TreeMap<>(kernPairs)));
        return sfnt(tables);
    }

    /** Minimal GPOS carrying only a kern feature record. */
    private static byte[] gposWithKernFeature() {
        ByteBuffer b = ByteBuffer.allocate(24);
        // Header: scriptList offset at +4, featureList at +6, lookupList at +8.
        b.putShort(0, (short) 1);
        b.putShort(2, (short) 0);
        b.putShort(4, (short) 0); // scriptList offset
        b.putShort(6, (short) 10); // featureList offset
        b.putShort(8, (short) 0); // lookupList offset
        b.putShort(10, (short) 1); // feature count (featureList starts at 10)
        b.put(12, (byte) 'k');
        b.put(13, (byte) 'e');
        b.put(14, (byte) 'r');
        b.put(15, (byte) 'n');
        b.putShort(16, (short) 6);
        return b.array();
    }

    // ---------- independent test-side kern reader ----------

    private static Map<Long, Integer> kernPairsOf(byte[] font) {
        ByteBuffer b = ByteBuffer.wrap(font);
        int numTables = b.getShort(4) & 0xFFFF;
        int kernOffset = -1;
        int kernLength = 0;
        for (int i = 0; i < numTables; i++) {
            int record = 12 + i * 16;
            if (b.getInt(record) == 0x6B65726E) { // 'kern'
                kernOffset = b.getInt(record + 8);
                kernLength = b.getInt(record + 12);
            }
        }
        assertTrue(kernOffset >= 0, "font must carry a kern table");
        assertEquals(0, b.getShort(kernOffset), "kern version 0 (uint16)");
        assertEquals(1, b.getShort(kernOffset + 2) & 0xFFFF, "one subtable");
        int subLength = b.getShort(kernOffset + 6) & 0xFFFF;
        assertEquals(4 + subLength, kernLength, "single subtable fills the kern table");
        assertEquals(1, b.getShort(kernOffset + 8) & 0xFFFF, "coverage: horizontal format 0");
        int nPairs = b.getShort(kernOffset + 10) & 0xFFFF;
        Map<Long, Integer> pairs = new TreeMap<>();
        long previousKey = -1;
        for (int i = 0; i < nPairs; i++) {
            int at = kernOffset + 18 + i * 6;
            long key = pack(b.getShort(at) & 0xFFFF, b.getShort(at + 2) & 0xFFFF);
            assertTrue(key > previousKey, "pairs sorted by left then right glyph id");
            previousKey = key;
            pairs.put(key, (int) b.getShort(at + 4));
        }
        return pairs;
    }

    // ---------- pooling ----------

    @Test
    void poolsPairsAcrossCopiesWithDifferentGlyphIds() {
        // Target subset glyph ids: A=36 V=57 T=55. Donor ids differ; first donor wins conflicts.
        byte[] targetEmptyKern = font("Arial", "Regular", "ABCDEF+ArialMT", 2048,
                Map.of(65, 36, 86, 57, 84, 55), Map.of());
        byte[] donor1 = font("Arial", "Regular", "ArialMT", 2048,
                Map.of(65, 10, 86, 11, 84, 12), Map.of(pack(10, 11), -152, pack(11, 12), -80));
        byte[] donor2 = font("Arial", "Regular", "ArialMT", 2048,
                Map.of(65, 20, 86, 21), Map.of(pack(20, 21), -999));

        byte[] rebuilt = KernReconstructor.reconstruct(targetEmptyKern, donor1, donor2);

        assertEquals(Map.of(pack(36, 57), -152, pack(57, 55), -80), kernPairsOf(rebuilt));
    }

    @Test
    void scalesPairValuesToTargetUnitsPerEm() {
        byte[] target = font("Arial", "Regular", "ArialMT", 2048,
                Map.of(65, 36, 86, 57), null);
        byte[] donor = font("Arial", "Regular", "ArialMT", 1000,
                Map.of(65, 10, 86, 11), Map.of(pack(10, 11), -100));

        byte[] rebuilt = KernReconstructor.reconstruct(target, donor);

        assertEquals(Map.of(pack(36, 57), -205), kernPairsOf(rebuilt));
    }

    @Test
    void reconstructAllPoolsAcrossDocumentCopies() {
        byte[] stripped1 = font("Arial", "Regular", "AAAAAA+ArialMT", 2048,
                Map.of(65, 36, 86, 57), null);
        byte[] donor = font("Arial", "Regular", "ArialMT", 2048,
                Map.of(65, 10, 86, 11), Map.of(pack(10, 11), -152));
        byte[] stripped2 = font("Arial", "Regular", "BBBBBB+ArialMT", 2048,
                Map.of(65, 7, 86, 9), null);

        byte[][] out = KernReconstructor.reconstructAll(new byte[][] {stripped1, donor, stripped2});

        assertEquals(Map.of(pack(36, 57), -152), kernPairsOf(out[0]));
        assertArrayEquals(donor, out[1], "donor copy stays untouched");
        assertEquals(Map.of(pack(7, 9), -152), kernPairsOf(out[2]));
    }

    @Test
    void alreadyKernedTargetIsReturnedUnchanged() {
        byte[] target = font("Arial", "Regular", "ArialMT", 2048,
                Map.of(65, 36, 86, 57), Map.of(pack(36, 57), -140));
        byte[] donor = font("Arial", "Regular", "ArialMT", 2048,
                Map.of(65, 10, 86, 11), Map.of(pack(10, 11), -152));

        byte[] rebuilt = KernReconstructor.reconstruct(target, donor);

        assertArrayEquals(target, rebuilt);
        assertNotSame(target, rebuilt, "returned unchanged font is a copy");
    }

    @Test
    void gposKernFeatureTargetIsReturnedUnchanged() {
        Map<String, byte[]> tables = new HashMap<>();
        tables.put("cmap", cmapFormat4(Map.of(65, 36, 86, 57)));
        tables.put("head", head(2048));
        tables.put("name", nameTable(Map.of(1, "Arial", 2, "Regular", 6, "ArialMT")));
        tables.put("GPOS", gposWithKernFeature());
        byte[] target = sfnt(tables);
        byte[] donor = font("Arial", "Regular", "ArialMT", 2048,
                Map.of(65, 10, 86, 11), Map.of(pack(10, 11), -152));

        assertTrue(KernReconstructor.hasKerning(target), "GPOS kern feature counts as kerning");
        assertArrayEquals(target, KernReconstructor.reconstruct(target, donor));
    }

    @Test
    void differentFamilyDonorDoesNotPool() {
        byte[] target = font("Arial", "Regular", "ArialMT", 2048,
                Map.of(65, 36, 86, 57), null);
        byte[] donor = font("Times New Roman", "Regular", "TimesNewRomanPSMT", 2048,
                Map.of(65, 10, 86, 11), Map.of(pack(10, 11), -152));

        byte[] rebuilt = KernReconstructor.reconstruct(target, donor);

        assertArrayEquals(target, rebuilt);
        assertFalse(KernReconstructor.hasKerning(rebuilt));
    }

    @Test
    void hasKerningCoversKernTableGposAndNeither() {
        byte[] withKern = font("Arial", "Regular", "ArialMT", 2048,
                Map.of(65, 36, 86, 57), Map.of(pack(36, 57), -140));
        byte[] stripped = font("Arial", "Regular", "ArialMT", 2048,
                Map.of(65, 36, 86, 57), null);

        assertTrue(KernReconstructor.hasKerning(withKern));
        assertFalse(KernReconstructor.hasKerning(stripped));
        assertFalse(KernReconstructor.hasKerning(null));
        assertFalse(KernReconstructor.hasKerning(new byte[0]));
        assertFalse(KernReconstructor.hasKerning(new byte[] {1, 2, 3}));
    }

    @Test
    void malformedInputs() {
        assertThrows(IllegalArgumentException.class, () -> KernReconstructor.reconstruct(null));
        assertThrows(IllegalArgumentException.class, () -> KernReconstructor.reconstruct(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> KernReconstructor.reconstructAll(null));
        assertThrows(IllegalArgumentException.class,
                () -> KernReconstructor.reconstructAll(new byte[][] {null}));

        byte[] garbage = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12};
        assertArrayEquals(garbage, KernReconstructor.reconstruct(garbage, garbage));

        byte[] ttc = new byte[16];
        ttc[0] = 't';
        ttc[1] = 't';
        ttc[2] = 'c';
        ttc[3] = 'f';
        assertArrayEquals(ttc, KernReconstructor.reconstruct(ttc));

        byte[] target = font("Arial", "Regular", "ArialMT", 2048,
                Map.of(65, 36, 86, 57), null);
        byte[] rebuilt = KernReconstructor.reconstruct(target, null, new byte[0], garbage);
        assertArrayEquals(target, rebuilt, "unusable donors are ignored, target stays unkerned");
    }

    // ---------- DejaVu Serif end-to-end (synth trio) ----------

    private static byte[] dejavuSerif() throws Exception {
        try (InputStream in = KernReconstructorTest.class.getResourceAsStream("/fonts/DejaVuSerif.ttf")) {
            assertTrue(in != null, "DejaVuSerif.ttf test fixture missing");
            return in.readAllBytes();
        }
    }

    /**
     * Producer-style stripped copy: the {@code kern} table entry is removed (directory
     * rebuilt, still tag-sorted, renaming a tag in place breaks the sorted directory
     * and the Rust shaper rejects the font) and the GPOS {@code kern} feature tag is
     * renamed, leaving the GPOS skeleton intact. Checksums are repaired after mutation.
     */
    private static byte[] strippedOf(byte[] font, String... tags) {
        boolean dropKern = false;
        boolean renameGposKern = false;
        for (String tag : tags) {
            if (tag.equals("kern")) dropKern = true;
            if (tag.equals("GPOS")) renameGposKern = true;
        }
        byte[] copy = font.clone();
        ByteBuffer in = ByteBuffer.wrap(copy);
        int numTables = in.getShort(4) & 0xFFFF;
        record Entry(String tag, int checksum, int offset, int length) {}
        List<Entry> entries = new ArrayList<>();
        boolean sawKern = false;
        boolean sawGpos = false;
        for (int i = 0; i < numTables; i++) {
            int record = 12 + i * 16;
            String tag = new String(copy, record, 4, StandardCharsets.ISO_8859_1);
            int offset = in.getInt(record + 8);
            int length = in.getInt(record + 12);
            int checksum = in.getInt(record + 4);
            if (tag.equals("kern")) sawKern = true;
            if (tag.equals("GPOS")) {
                sawGpos = true;
                if (renameGposKern) {
                    int featureList = offset + (in.getShort(offset + 6) & 0xFFFF);
                    int count = in.getShort(featureList) & 0xFFFF;
                    boolean renamedFeature = false;
                    for (int f = 0; f < count; f++) {
                        int featureRecord = featureList + 2 + f * 6;
                        if (in.getInt(featureRecord) == 0x6B65726E) { // 'kern'
                            in.put(featureRecord, (byte) 'z');
                            in.put(featureRecord + 1, (byte) 'z');
                            in.put(featureRecord + 2, (byte) 'z');
                            in.put(featureRecord + 3, (byte) 'z');
                            renamedFeature = true;
                        }
                    }
                    assertTrue(renamedFeature, "fixture GPOS must carry a kern feature");
                    checksum = tableChecksum(copy, offset, length);
                }
            }
            if (!(dropKern && tag.equals("kern"))) {
                entries.add(new Entry(tag, checksum, offset, length));
            }
        }
        assertTrue(!dropKern || sawKern, "fixture font must carry a kern table");
        assertTrue(!renameGposKern || sawGpos, "fixture font must carry a GPOS table");

        int n = entries.size();
        int header = 12 + 16 * n;
        int cursor = header;
        int[] offsets = new int[n];
        for (int i = 0; i < n; i++) {
            cursor = (cursor + 3) & ~3;
            offsets[i] = cursor;
            cursor += entries.get(i).length();
        }
        ByteBuffer out = ByteBuffer.allocate(cursor);
        out.putInt(in.getInt(0));
        out.putShort((short) n);
        int power = 31 - Integer.numberOfLeadingZeros(n);
        out.putShort((short) (16 * (1 << power)));
        out.putShort((short) power);
        out.putShort((short) (16 * n - 16 * (1 << power)));
        for (int i = 0; i < n; i++) {
            Entry entry = entries.get(i);
            int record = 12 + i * 16;
            for (int c = 0; c < 4; c++) out.put(record + c, (byte) entry.tag().charAt(c));
            out.putInt(record + 4, entry.checksum());
            out.putInt(record + 8, offsets[i]);
            out.putInt(record + 12, entry.length());
            out.position(offsets[i]);
            out.put(copy, entry.offset(), entry.length());
        }
        byte[] rebuilt = out.array();
        fixCheckSumAdjustment(rebuilt);
        return rebuilt;
    }

    private static int tableChecksum(byte[] font, int offset, int length) {
        int sum = 0;
        int end = offset + length;
        int i = offset;
        while (i + 4 <= end) {
            sum += ByteBuffer.wrap(font, i, 4).getInt();
            i += 4;
        }
        int tail = 0;
        for (int shift = 24; i < end; i++, shift -= 8) {
            tail |= (font[i] & 0xFF) << shift;
        }
        return sum + tail;
    }

    /** Renaming directory tags changes the whole-font checksum; restore head adjustment. */
    private static void fixCheckSumAdjustment(byte[] font) {
        ByteBuffer b = ByteBuffer.wrap(font);
        int numTables = b.getShort(4) & 0xFFFF;
        int headAt = -1;
        for (int i = 0; i < numTables; i++) {
            int record = 12 + i * 16;
            if (b.getInt(record) == 0x68656164) { // 'head'
                headAt = b.getInt(record + 8);
            }
        }
        assertTrue(headAt >= 0, "fixture font must carry a head table");
        b.putInt(headAt + 8, 0);
        int sum = 0;
        for (int i = 0; i + 4 <= font.length; i += 4) {
            sum += b.getInt(i);
        }
        int tail = 0;
        for (int i = font.length - font.length % 4, shift = 24; i < font.length; i++, shift -= 8) {
            tail |= (font[i] & 0xFF) << shift;
        }
        b.putInt(headAt + 8, 0xB1B0AFBA - (sum + tail));
    }

    private static float shapedTotal(byte[] font, String text, float size) {
        float total = 0;
        for (ShapedGlyph glyph : FontLib.shapeText(font, text, size)) total += glyph.advanceX();
        return total;
    }

    @Test
    void dejavuSerifKernTableRebuiltFromIntactCopy() throws Exception {
        byte[] full = dejavuSerif();
        byte[] stripped = strippedOf(full, "kern", "GPOS");

        assertTrue(KernReconstructor.hasKerning(full));
        assertFalse(KernReconstructor.hasKerning(stripped));

        byte[] rebuilt = KernReconstructor.reconstruct(stripped, full);
        assertTrue(KernReconstructor.hasKerning(rebuilt));
        assertEquals(kernPairsOf(full).size(), kernPairsOf(rebuilt).size(),
                "same glyph ids: every donor pair transfers");
        assertEquals(kernPairsOf(full), kernPairsOf(rebuilt));
    }

    @Test
    void dejavuSerifShapingMatchesTrioTotals() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real native library");
        byte[] full = dejavuSerif();
        byte[] stripped = strippedOf(full, "kern", "GPOS");
        byte[] rebuilt = KernReconstructor.reconstruct(stripped, full);

        String trio;
        try (InputStream in = KernReconstructorTest.class.getResourceAsStream(
                "/synth/kern-reconstruct/shaping.txt")) {
            assertTrue(in != null, "synth/kern-reconstruct/shaping.txt missing");
            trio = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        float size = 12f;
        int checked = 0;
        for (String line : trio.split("\n")) {
            if (line.isBlank() || line.startsWith("#")) continue;
            String[] columns = line.split("\t");
            assertEquals(3, columns.length, "trio line: text, kerned pt, stripped pt");
            String text = columns[0];
            float kerned = Float.parseFloat(columns[1]);
            float unkerned = Float.parseFloat(columns[2]);
            assertEquals(kerned, shapedTotal(full, text, size), 0.05f, "full: " + text);
            assertEquals(unkerned, shapedTotal(stripped, text, size), 0.05f, "stripped: " + text);
            assertEquals(kerned, shapedTotal(rebuilt, text, size), 0.05f, "rebuilt: " + text);
            checked++;
        }
        assertTrue(checked >= 3, "trio must cover kern-sensitive and control strings");
    }

    @Test
    void dejavuSerifRebuiltFontClassifiesWithKerning() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real native library");
        byte[] full = dejavuSerif();
        byte[] stripped = strippedOf(full, "kern", "GPOS");
        byte[] rebuilt = KernReconstructor.reconstruct(stripped, full);

        assertTrue(FontNormalizer.classify(full).hasKerning());
        assertFalse(FontNormalizer.classify(stripped).hasKerning());
        assertTrue(FontNormalizer.classify(rebuilt).hasKerning(),
                "rebuilt font reports kerning through FreeType FT_HAS_KERNING");
    }
}
