package stirling.software.jpdfium.fonts;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDFontDescriptor;
import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.panama.FontLib;
import stirling.software.jpdfium.panama.NativeRuntime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Kern preservation through font subsetting.
 *
 * <p>The synth trio under {@code synth/kern-subset/} embeds one Liberation Serif program per
 * mechanism: input-kern-only.pdf carries its pairs only in the legacy kern table, and
 * input-gpos-only.pdf only in GPOS PairPos, with identical values (output.txt). Subsetting must
 * keep every retained pair's advance adjustment in both mechanisms.
 */
class KernSubsetSynthTest {

    private static final String[] VARIANTS = {"kern-only", "gpos-only"};
    private static final String[][] PAIRS = {
        {"A", "V"}, {"A", "T"}, {"T", "o"}, {"V", "e"}, {"W", "a"},
        {"Y", "o"}, {"A", "y"}, {"L", "T"}, {"T", "e"}
    };
    private static final int[] CODEPOINTS =
            "ALTVWYaefopy.,- ".codePoints().distinct().toArray();
    private static final float TOLERANCE = 1.5f;

    // ---------- pure-Java fixture checks (run even against the stub native) ----------

    @Test
    void fixtureProgramsCarryExpectedMechanism() throws Exception {
        Map<String, Integer> expected = expectedKern();
        for (String variant : VARIANTS) {
            byte[] program = embeddedProgram("input-" + variant + ".pdf");
            assertTrue(isSfnt(program), variant + " program must be SFNT");
            if (variant.equals("kern-only")) {
                for (String[] pair : PAIRS) {
                    assertEquals(
                            expected.get(variant + " " + pair[0] + "-" + pair[1]).intValue(),
                            kernTableKern(program, pair[0].charAt(0), pair[1].charAt(0)),
                            variant + " " + pair[0] + "-" + pair[1] + " kern-table value");
                }
            } else {
                // GPOS-only fixture: no legacy table to double-apply kerning from.
                assertEquals(0, kernTableKern(program, 'A', 'V'),
                        "gpos-only fixture must not carry a legacy kern table");
            }
        }
    }

    // ---------- integration: subset the extracted programs, measure advances ----------

    @Test
    void subsetPreservesKernAdvancesInBothMechanisms() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "subset/shaping require the real native library");
        Map<String, Integer> expected = expectedKern();
        for (String variant : VARIANTS) {
            byte[] program = embeddedProgram("input-" + variant + ".pdf");
            for (boolean retainGids : new boolean[] {false, true}) {
                byte[] subset = FontNormalizer.subset(program, CODEPOINTS, retainGids);
                assertTrue(isSfnt(subset), variant + " subset must be SFNT");
                for (String[] pair : PAIRS) {
                    String label = variant + " retainGids=" + retainGids
                            + " pair=" + pair[0] + "-" + pair[1];
                    int want = expected.get(variant + " " + pair[0] + "-" + pair[1]);
                    float pre = shapedKern(program, pair[0], pair[1]);
                    float post = shapedKern(subset, pair[0], pair[1]);
                    assertEquals(pre, post, TOLERANCE, label + ": shaped kern changed");
                    if (variant.equals("gpos-only")) {
                        assertEquals(want, post, TOLERANCE, label + ": GPOS kern value");
                        assertEquals(0, kernTableKern(subset, pair[0].charAt(0), pair[1].charAt(0)),
                                label + ": GPOS font must not gain a legacy kern table");
                    } else {
                        assertEquals(want,
                                kernTableKern(subset, pair[0].charAt(0), pair[1].charAt(0)),
                                label + ": legacy kern-table value after subset");
                    }
                }
            }
        }
    }

    // ---------- helpers ----------

    private static Map<String, Integer> expectedKern() throws Exception {
        Map<String, Integer> expected = new LinkedHashMap<>();
        try (InputStream in = KernSubsetSynthTest.class.getResourceAsStream(
                "/synth/kern-subset/output.txt")) {
            assertNotNull(in, "synth/kern-subset/output.txt missing from test resources");
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList()) {
                line = line.strip();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] parts = line.split("\\s+");
                assertEquals(3, parts.length, "output.txt line: " + line);
                expected.put(parts[0] + " " + parts[1], Integer.parseInt(parts[2]));
            }
        }
        return expected;
    }

    private static byte[] embeddedProgram(String name) throws Exception {
        byte[] pdf;
        try (InputStream in = KernSubsetSynthTest.class.getResourceAsStream("/synth/kern-subset/" + name)) {
            assertNotNull(in, "synth/kern-subset/" + name + " missing from test resources");
            pdf = in.readAllBytes();
        }
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            PDPage page = doc.getPage(0);
            PDFont font = page.getResources().getFont(COSName.getPDFName("F1"));
            assertNotNull(font, name + " must use font F1");
            PDFontDescriptor descriptor = font.getFontDescriptor();
            assertNotNull(descriptor, name + " font needs a descriptor");
            assertNotNull(descriptor.getFontFile2(), name + " font must embed FontFile2");
            try (InputStream in = descriptor.getFontFile2().createInputStream()) {
                return in.readAllBytes();
            }
        }
    }

    /**
     * Kern adjustment for a pair: displacement of the second glyph's origin in the pair
     * minus the first glyph's solo advance. HarfBuzz reports GPOS kern entirely as an
     * advance cut on the first glyph, but splits legacy kern-table values between that
     * glyph's advance and the next glyph's x-offset, so both terms are needed.
     */
    private static float shapedKern(byte[] font, String first, String second) {
        float size = unitsPerEm(font);
        List<stirling.software.jpdfium.model.ShapedGlyph> pairGlyphs =
                FontLib.shapeText(font, first + second, size);
        List<stirling.software.jpdfium.model.ShapedGlyph> solo =
                FontLib.shapeText(font, first, size);
        assertTrue(!pairGlyphs.isEmpty() && !solo.isEmpty(), "shaping produced no glyphs");
        assertEquals(2, pairGlyphs.size(),
                "pair " + first + second + " must shape to two glyphs (no ligature)");
        return pairGlyphs.get(0).advanceX() + pairGlyphs.get(1).offsetX()
                - solo.get(0).advanceX();
    }

    private static boolean isSfnt(byte[] font) {
        return font.length >= 12
                && (font[0] == 0 && font[1] == 1)
                || (font[0] == 'O' && font[1] == 'T');
    }

    private static int unitsPerEm(byte[] font) {
        long[] head = tableRange(font, "head");
        assertNotNull(head, "font has no head table");
        return ByteBuffer.wrap(font).getShort((int) head[0] + 18) & 0xFFFF;
    }

    /** Legacy kern-table adjustment for a codepoint pair, 0 when absent. */
    private static int kernTableKern(byte[] font, char first, char second) {
        long[] kern = tableRange(font, "kern");
        if (kern == null) return 0;
        int left = glyphForCodepoint(font, first);
        int right = glyphForCodepoint(font, second);
        ByteBuffer b = ByteBuffer.wrap(font);
        int off = (int) kern[0];
        if (b.getShort(off) != 0) return 0;
        int sub = off + 4;
        while (sub + 14 <= kern[0] + kern[1]) {
            int length = b.getShort(sub + 2) & 0xFFFF;
            int coverage = b.getShort(sub + 4) & 0xFFFF;
            if (length < 14) break;
            if ((coverage & 0x0007) == 0x0001) {
                int nPairs = b.getShort(sub + 6) & 0xFFFF;
                for (int i = 0; i < nPairs; i++) {
                    int p = sub + 14 + 6 * i;
                    if ((b.getShort(p) & 0xFFFF) == left
                            && (b.getShort(p + 2) & 0xFFFF) == right) {
                        return b.getShort(p + 4);
                    }
                }
            }
            sub += length;
        }
        return 0;
    }

    private static int glyphForCodepoint(byte[] font, int codepoint) {
        ByteBuffer b = ByteBuffer.wrap(font);
        long[] cmap = tableRange(font, "cmap");
        assertNotNull(cmap, "font has no cmap");
        int base = (int) cmap[0];
        int nTables = b.getShort(base + 2) & 0xFFFF;
        int bestFormat4 = -1;
        int bestFormat12 = -1;
        for (int i = 0; i < nTables; i++) {
            int rec = base + 4 + 8 * i;
            int format = b.getShort(base + (b.getInt(rec + 4))) & 0xFFFF;
            int sub = base + b.getInt(rec + 4);
            if (format == 12) bestFormat12 = sub;
            else if (format == 4 && bestFormat4 < 0) bestFormat4 = sub;
        }
        if (bestFormat12 >= 0) {
            int groups = b.getInt(bestFormat12 + 12);
            for (int i = 0; i < groups; i++) {
                int g = bestFormat12 + 16 + 12 * i;
                int start = b.getInt(g);
                int end = b.getInt(g + 4);
                if (codepoint >= start && codepoint <= end) {
                    return (b.getInt(g + 8) + (codepoint - start)) & 0xFFFF;
                }
            }
            return 0;
        }
        assertTrue(bestFormat4 >= 0, "font cmap has no format 4/12 subtable");
        int segCount = (b.getShort(bestFormat4 + 6) & 0xFFFF) / 2;
        int endOff = bestFormat4 + 14;
        int startOff = endOff + 2 * segCount + 2;
        int deltaOff = startOff + 2 * segCount;
        int rangeOff = deltaOff + 2 * segCount;
        for (int i = 0; i < segCount; i++) {
            int end = b.getShort(endOff + 2 * i) & 0xFFFF;
            int start = b.getShort(startOff + 2 * i) & 0xFFFF;
            if (codepoint < start || codepoint > end) continue;
            int delta = b.getShort(deltaOff + 2 * i);
            int glyphIndexOff = rangeOff + 2 * i;
            int glyphRange = b.getShort(glyphIndexOff) & 0xFFFF;
            if (glyphRange == 0) return (codepoint + delta) & 0xFFFF;
            int pos = glyphIndexOff + glyphRange + 2 * (codepoint - start);
            int gid = b.getShort(pos) & 0xFFFF;
            return gid == 0 ? 0 : (gid + delta) & 0xFFFF;
        }
        return 0;
    }

    /** {offset, length} of an SFNT table (single face), or null when absent. */
    private static long[] tableRange(byte[] font, String tag) {
        if (font.length < 12) return null;
        ByteBuffer b = ByteBuffer.wrap(font);
        int face = 0;
        if (b.getInt(0) == 0x74746366) { // 'ttcf'
            face = b.getInt(12);
        }
        int n = b.getShort(face + 4) & 0xFFFF;
        for (int i = 0; i < n; i++) {
            int rec = face + 12 + 16 * i;
            byte[] raw = new byte[4];
            b.get(rec, raw);
            if (new String(raw, StandardCharsets.US_ASCII).equals(tag)) {
                return new long[] {b.getInt(rec + 8) & 0xFFFFFFFFL, b.getInt(rec + 12) & 0xFFFFFFFFL};
            }
        }
        return null;
    }
}
