package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression tests for QrEncoder spec tables and format-info placement
 * (IT25: wrong Group-2 block entries, reversed format-bit placement, and a
 * missing version-32 alignment step made ~50% of generated codes unscannable).
 */
class QrEncoderTest {

    @Test
    void blockTablesSumToTotalCodewords() throws Exception {
        for (String table : new String[]{"EC_PER_BLOCK", "NUM_BLOCKS_G1", "NUM_BLOCKS_G2",
                "DATA_CW_G1", "DATA_CW_G2"}) {
            var f = QrEncoder.class.getDeclaredField(table);
            f.setAccessible(true);
            assertEquals(40, ((int[][]) f.get(null)).length, table);
        }
        int[] total = intArray("TOTAL_CODEWORDS");
        int[][] ec = intTable("EC_PER_BLOCK");
        int[][] g1n = intTable("NUM_BLOCKS_G1");
        int[][] g2n = intTable("NUM_BLOCKS_G2");
        int[][] g1dc = intTable("DATA_CW_G1");
        int[][] g2dc = intTable("DATA_CW_G2");
        for (int v = 0; v < 40; v++) {
            for (int e = 0; e < 4; e++) {
                int sum = g1n[v][e] * g1dc[v][e] + g2n[v][e] * g2dc[v][e]
                        + ec[v][e] * (g1n[v][e] + g2n[v][e]);
                assertEquals(total[v], sum, "version " + (v + 1) + " eccIdx " + e);
            }
        }
    }

    @Test
    void formatInfoCopiesAgreeAndMatchTable() throws Exception {
        // Read format bits back at spec positions; value must be a table entry
        // for the requested ECC level, and all copies must agree.
        int[] formatInfo = intArray("FORMAT_INFO");
        String[] payloads = {"1234567890", "HELLO WORLD 12345", "https://example.com/it25",
                "A".repeat(1600), "a".repeat(60)};
        for (QrEncoder.EccLevel ecc : QrEncoder.EccLevel.values()) {
            for (String payload : payloads) {
                boolean[][] m = QrEncoder.encode(payload, ecc);
                int size = m.length;
                int tl = readFormatValue(m, size);
                int groupStart = ecc.formatBits * 8;
                boolean inGroup = false;
                for (int i = groupStart; i < groupStart + 8; i++) {
                    if (formatInfo[i] == tl) inGroup = true;
                }
                assertTrue(inGroup, "format value " + Integer.toHexString(tl)
                        + " not in table for ecc " + ecc + " payload len " + payload.length());
                int tr = readTopRightValue(m, size);
                int bl = readBottomLeftValue(m, size);
                assertEquals(tl & 0xFF, tr, "top-right copy mismatch ecc " + ecc);
                assertEquals(tl & ~0xFF, bl, "bottom-left copy mismatch ecc " + ecc);
                assertTrue(m[size - 8][8], "dark module must be set");
            }
        }
    }

    @Test
    void alignmentPositionsVersion32() throws Exception {
        Method method = QrEncoder.class.getDeclaredMethod("getAlignmentPositions", int.class);
        method.setAccessible(true);
        int[] v32 = (int[]) method.invoke(null, 32);
        assertTrue(Arrays.equals(new int[]{6, 34, 60, 86, 112, 138}, v32),
                "v32 alignment: " + Arrays.toString(v32));
    }

    /** Top-left copy: bits 0-5 at (0..5,8), bit 6 at (7,8), bit 7 at (8,8), bits 8-14 at (8,7),(8,5..0). */
    private static int readFormatValue(boolean[][] m, int size) {
        int bits = 0;
        for (int i = 0; i < 6; i++) if (m[i][8]) bits |= 1 << i;
        if (m[7][8]) bits |= 1 << 6;
        if (m[8][8]) bits |= 1 << 7;
        if (m[8][7]) bits |= 1 << 8;
        for (int i = 9; i < 15; i++) if (m[8][15 - i - 1]) bits |= 1 << i;
        return bits;
    }

    /** Top-right copy: bits 0-7 at row 8, columns size-1 down to size-8. */
    private static int readTopRightValue(boolean[][] m, int size) {
        int bits = 0;
        for (int i = 0; i < 8; i++) if (m[8][size - 1 - i]) bits |= 1 << i;
        return bits;
    }

    /** Bottom-left copy: bits 8-14 at column 8, rows size-7..size-1. */
    private static int readBottomLeftValue(boolean[][] m, int size) {
        int bits = 0;
        for (int i = 8; i < 15; i++) if (m[size - 15 + i][8]) bits |= 1 << i;
        return bits;
    }

    private static int[] intArray(String field) throws Exception {
        var f = QrEncoder.class.getDeclaredField(field);
        f.setAccessible(true);
        return (int[]) f.get(null);
    }

    private static int[][] intTable(String field) throws Exception {
        var f = QrEncoder.class.getDeclaredField(field);
        f.setAccessible(true);
        return (int[][]) f.get(null);
    }
}
