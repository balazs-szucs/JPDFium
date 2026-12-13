package stirling.software.jpdfium.fonts;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.exception.PdfCorruptException;
import stirling.software.jpdfium.model.FontType;
import stirling.software.jpdfium.panama.NativeRuntime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests for {@link FontNormalizer}.
 *
 * <p>The stub library returns default/empty results, so these tests verify
 * the Java-layer parsing, record construction, and API correctness.
 */
class FontNormalizerTest {

    private static final byte[] EMPTY_BYTES = new byte[0];

    @Test
    void resultRecordProperties() {
        var result = new FontNormalizer.Result(10, 3, 2, 1, 4);
        assertEquals(10, result.fontsProcessed());
        assertEquals(3, result.toUnicodeFixed());
        assertEquals(2, result.widthsRepaired());
        assertEquals(1, result.type1Converted());
        assertEquals(4, result.resubset());
    }

    @Test
    void fontClassificationRecordProperties() {
        var fc = new FontNormalizer.FontClassification(
                FontType.TRUETYPE, true, true, 256, 2048, true, false, "Arial");
        assertEquals(FontType.TRUETYPE, fc.type());
        assertTrue(fc.sfnt());
        assertTrue(fc.hasCmap());
        assertEquals(256, fc.numGlyphs());
        assertEquals(2048, fc.unitsPerEm());
        assertTrue(fc.hasKerning());
        assertFalse(fc.isSubset());
        assertEquals("Arial", fc.family());
    }

    @Test
    void classifyEmptyFontDataRejects() {
        // The real bridge must fail closed on empty font data: FreeType rejects
        // it and classify surfaces that as PdfCorruptException. The stub
        // returns a default, so the pin only runs against the real library.
        assumeTrue(NativeRuntime.isFull(), "classify contract requires the real native library");
        assertThrows(PdfCorruptException.class, () -> FontNormalizer.classify(EMPTY_BYTES));
    }

    // --- sfntHasKerningData: synthetic sfnt directories (no native needed) ---

    /** Minimal sfnt: header plus directory records pointing at the given tables. */
    private static byte[] sfnt(Map<String, byte[]> tables) {
        int num = tables.size();
        int dataStart = 12 + 16 * num;
        Map<String, Integer> offsets = new LinkedHashMap<>();
        int cursor = dataStart;
        for (Map.Entry<String, byte[]> e : tables.entrySet()) {
            offsets.put(e.getKey(), cursor);
            cursor += e.getValue().length;
        }
        ByteBuffer buf = ByteBuffer.allocate(cursor);
        buf.put("OTTO".getBytes(StandardCharsets.US_ASCII));
        buf.putShort((short) num);
        buf.position(12);
        for (Map.Entry<String, byte[]> e : tables.entrySet()) {
            buf.put(e.getKey().getBytes(StandardCharsets.US_ASCII));
            buf.putInt(0);
            buf.putInt(offsets.get(e.getKey()));
            buf.putInt(e.getValue().length);
        }
        for (byte[] table : tables.values()) buf.put(table);
        return buf.array();
    }

    /** GPOS v1.0 table: 10-byte header, feature list at offset 10 listing the given tags. */
    private static byte[] gposWithFeatures(String... tags) {
        ByteBuffer buf = ByteBuffer.allocate(10 + 2 + 6 * tags.length);
        buf.putInt(0x00010000);
        buf.putShort((short) 0); // scriptList
        buf.putShort((short) 10); // featureList
        buf.putShort((short) 0); // lookupList
        buf.putShort((short) tags.length);
        for (String tag : tags) {
            buf.put(tag.getBytes(StandardCharsets.US_ASCII));
            buf.putShort((short) 0);
        }
        return buf.array();
    }

    private static Map<String, byte[]> tables(String tag, byte[] data) {
        Map<String, byte[]> m = new LinkedHashMap<>();
        m.put(tag, data);
        return m;
    }

    @Test
    void kernTableReportsKerningData() {
        assertTrue(FontNormalizer.sfntHasKerningData(sfnt(tables("kern", new byte[4]))));
    }

    @Test
    void gposKernFeatureReportsKerningData() {
        assertTrue(FontNormalizer.sfntHasKerningData(sfnt(tables("GPOS", gposWithFeatures("kern")))));
    }

    @Test
    void gposWithoutKernFeatureReportsNoKerningData() {
        assertFalse(FontNormalizer.sfntHasKerningData(
                sfnt(tables("GPOS", gposWithFeatures("liga", "ccmp")))));
    }

    @Test
    void cffOnlySfntReportsNoKerningData() {
        // OTTO shell with a bare CFF table but no kern/GPOS: nothing carries kern pairs.
        assertFalse(FontNormalizer.sfntHasKerningData(sfnt(tables("CFF ", new byte[] {1, 0, 4, 4}))));
    }

    @Test
    void bareCffAndGarbageReportNoKerningData() {
        assertFalse(FontNormalizer.sfntHasKerningData(new byte[] {1, 0, 4, 4, 1, 2, 3}));
        assertFalse(FontNormalizer.sfntHasKerningData(new byte[0]));
        assertFalse(FontNormalizer.sfntHasKerningData(null));
        // Truncated directory claiming tables past the end must not throw.
        byte[] truncated = sfnt(tables("kern", new byte[4]));
        assertFalse(FontNormalizer.sfntHasKerningData(
                java.util.Arrays.copyOf(truncated, truncated.length - 2)));
    }

    @Test
    void ttcSecondFaceGposKernReportsKerningData() {
        byte[] face0 = sfnt(tables("CFF ", new byte[] {1, 0, 4, 4}));
        byte[] face1 = sfnt(tables("GPOS", gposWithFeatures("kern")));
        // Directory offsets in a TTC are absolute from file start, so the
        // second face's GPOS record offset must be rebased by its face offset.
        int off0 = 12 + 8;
        int off1 = off0 + face0.length;
        ByteBuffer face1Buf = ByteBuffer.wrap(face1);
        face1Buf.putInt(12 + 8, face1Buf.getInt(12 + 8) + off1);
        ByteBuffer buf = ByteBuffer.allocate(12 + 8 + face0.length + face1.length);
        buf.put("ttcf".getBytes(StandardCharsets.US_ASCII));
        buf.putInt(0x00020000);
        buf.putInt(2);
        buf.putInt(off0);
        buf.putInt(off1);
        buf.put(face0);
        buf.put(face1);
        assertTrue(FontNormalizer.sfntHasKerningData(buf.array()));
    }

    @Test
    void classifyOttoWithGposKernReportsKerning() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "classify contract requires the real native library");
        File otf = new File("/System/Library/Fonts/Supplemental/STIXGeneral.otf");
        assumeTrue(otf.isFile(), "no system OTTO font");
        var fc = FontNormalizer.classify(Files.readAllBytes(otf.toPath()));
        assertEquals(FontType.CFF, fc.type());
        // FreeType reports has_kerning=false here (no legacy kern interface);
        // the GPOS 'kern' feature must still surface as kerning data.
        assertTrue(fc.hasKerning(), "GPOS kern feature must report hasKerning");
    }

    @Test
    void classifyBareCffReportsNoKerning() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "classify contract requires the real native library");
        File otf = new File("/System/Library/Fonts/Supplemental/STIXGeneral.otf");
        assumeTrue(otf.isFile(), "no system OTTO font");
        byte[] sfnt = Files.readAllBytes(otf.toPath());
        ByteBuffer dir = ByteBuffer.wrap(sfnt);
        int numTables = dir.getShort(4) & 0xffff;
        byte[] bare = null;
        for (int i = 0; i < numTables; i++) {
            int record = 12 + i * 16;
            if (dir.getInt(record) == 0x43464620) { // 'CFF '
                int off = dir.getInt(record + 8);
                int len = dir.getInt(record + 12);
                bare = java.util.Arrays.copyOfRange(sfnt, off, off + len);
            }
        }
        assumeTrue(bare != null, "OTTO has no CFF table");
        var fc = FontNormalizer.classify(bare);
        assertFalse(fc.hasKerning(), "bare CFF carries no kerning data");
    }

    @Test
    void classifyNonFontDataRejectsGracefully() {
        // Random bytes are not a font in any format FreeType recognizes; the
        // real bridge must reject them instead of reporting a classification.
        assumeTrue(NativeRuntime.isFull(), "classify contract requires the real native library");
        assertThrows(PdfCorruptException.class,
                () -> FontNormalizer.classify(new byte[] {0x00, 0x01, 0x02, 0x03}));
    }
}
