package stirling.software.jpdfium.fonts;

import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.model.FontType;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Colour-font subsetting must retain the paint tables (COLR/CPAL): HarfBuzz
 * hb-subset keeps them when the base glyphs survive, and dropping them would
 * silently render colour glyphs blank. Pins that contract against the real
 * native library (skipped under the stub).
 */
class FontNormalizerColourTest {

    private static byte[] liberation() throws Exception {
        try (InputStream in = FontNormalizerColourTest.class
                .getResourceAsStream("/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf")) {
            if (in == null) {
                return null;
            }
            return in.readAllBytes();
        }
    }

    private static Set<String> tags(byte[] font) {
        Set<String> tags = new TreeSet<>();
        ByteBuffer b = ByteBuffer.wrap(font);
        int n = b.getShort(4) & 0xFFFF;
        for (int i = 0; i < n; i++) {
            tags.add(new String(font, 12 + 16 * i, 4, StandardCharsets.ISO_8859_1));
        }
        return tags;
    }

    private static int checksum(byte[] table) {
        int sum = 0;
        for (int i = 0; i < (table.length + 3 & ~3); i += 4) {
            int v = 0;
            for (int k = 0; k < 4; k++) {
                v = v << 8 | (i + k < table.length ? table[i + k] & 0xFF : 0);
            }
            sum += v;
        }
        return sum;
    }

    private static byte[] withColourTables(byte[] font) throws Exception {
        Map<String, byte[]> tables = new LinkedHashMap<>();
        ByteBuffer b = ByteBuffer.wrap(font);
        for (int i = 0; i < (b.getShort(4) & 0xFFFF); i++) {
            int r = 12 + 16 * i;
            String tag = new String(font, r, 4, StandardCharsets.ISO_8859_1);
            tables.put(tag, java.util.Arrays.copyOfRange(font, b.getInt(r + 8), b.getInt(r + 8) + b.getInt(r + 12)));
        }
        int gidA;
        int gidB;
        try (org.apache.fontbox.ttf.TrueTypeFont parsed = new org.apache.fontbox.ttf.TTFParser(true)
                .parse(new org.apache.pdfbox.io.RandomAccessReadBuffer(font))) {
            gidA = parsed.nameToGID("A");
            gidB = parsed.nameToGID("B");
        }
        ByteBuffer colr = ByteBuffer.allocate(14 + 12 + 8);
        colr.putShort((short) 0).putShort((short) 2).putInt(14).putInt(26).putShort((short) 2);
        colr.putShort((short) gidA).putShort((short) 0).putShort((short) 1);
        colr.putShort((short) gidB).putShort((short) 1).putShort((short) 1);
        colr.putShort((short) gidA).putShort((short) 0);
        colr.putShort((short) gidB).putShort((short) 1);
        ByteBuffer cpal = ByteBuffer.allocate(22);
        cpal.putShort((short) 0).putShort((short) 2).putShort((short) 1).putShort((short) 2)
                .putInt(14).putShort((short) 0);
        cpal.put((byte) 0).put((byte) 0).put((byte) 255).put((byte) 255);
        cpal.put((byte) 255).put((byte) 0).put((byte) 0).put((byte) 255);
        tables.put("COLR", colr.array());
        tables.put("CPAL", cpal.array());
        java.util.List<String> tags = new java.util.ArrayList<>(tables.keySet());
        java.util.Collections.sort(tags);
        int count = tags.size();
        int entry = 31 - Integer.numberOfLeadingZeros(count);
        int size = 12 + 16 * count;
        for (byte[] t : tables.values()) {
            size += (t.length + 3) & ~3;
        }
        ByteBuffer out = ByteBuffer.allocate(size);
        out.putInt(0, b.getInt(0)).putShort(4, (short) count)
                .putShort(6, (short) (16 << entry)).putShort(8, (short) entry)
                .putShort(10, (short) (count * 16 - (16 << entry)));
        int at = 12 + 16 * count;
        int headAt = -1;
        for (int i = 0; i < count; i++) {
            String tag = tags.get(i);
            byte[] table = tables.get(tag);
            if (tag.equals("head")) {
                table = table.clone();
                java.util.Arrays.fill(table, 8, 12, (byte) 0);
                headAt = at;
            }
            int r = 12 + 16 * i;
            out.put(r, tag.getBytes(StandardCharsets.ISO_8859_1))
                    .putInt(r + 4, checksum(table)).putInt(r + 8, at).putInt(r + 12, table.length);
            out.put(at, table);
            at += (table.length + 3) & ~3;
        }
        if (headAt >= 0) {
            out.putInt(headAt + 8, 0xB1B0AFBA - checksum(out.array()));
        }
        return out.array();
    }

    @Test
    void subsetRetainsColourTables() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "colour subsetting requires the real native library");
        byte[] liberation = liberation();
        assumeTrue(liberation != null, "Liberation Sans test font missing");
        byte[] colour = withColourTables(liberation);
        assertEquals(FontType.TRUETYPE, FontNormalizer.classify(colour).type());
        byte[] subset = FontNormalizer.subset(colour, new int[] {'A', 'B'}, true);
        assertNotNull(subset, "hb-subset returned null for a colour TrueType font");
        Set<String> tags = tags(subset);
        assertTrue(tags.contains("COLR"), "COLR dropped by subset: " + tags);
        assertTrue(tags.contains("CPAL"), "CPAL dropped by subset: " + tags);
        assertEquals(FontType.TRUETYPE, FontNormalizer.classify(subset).type());
    }
}
