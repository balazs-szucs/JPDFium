package stirling.software.jpdfium.doc;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDFontDescriptor;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.fonts.FontNormalizer;
import stirling.software.jpdfium.model.ShapedGlyph;
import stirling.software.jpdfium.panama.FontLib;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * PDF/A font embedding subsets simple TrueType fonts to the glyphs in use.
 * Neither subsetter (HarfBuzz hb-subset, skera) carries the legacy {@code kern}
 * table, so a font whose only kerning data is that table lost every kern pair
 * its retained glyphs needed: shaping the embedded subset moved kerned pairs
 * apart versus shaping the source. GPOS-kerned fonts were unaffected because
 * the subsetters retain the GPOS {@code kern} feature. These tests pin the
 * pruned legacy-{@code kern} retention for retained glyphs.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfaKernSubsetTest {

    private static final String TEXT = "AVAVA ToYo";
    private static final String KERN_ONLY = "synth/pdfa-kern/DejaVuSerif-kernonly.ttf";
    private static final String FULL = "fonts/DejaVuSerif.ttf";

    @Test
    void kernOnlySourceKernsThroughLegacyTable() throws Exception {
        byte[] src = resource(KERN_ONLY);
        assumeTrue(table(src, "GPOS") == null, "synth font must have no GPOS table");
        assertFalse(kernPairs(src).isEmpty(), "synth font must carry legacy kern pairs");
        List<ShapedGlyph> shaped = FontLib.shapeText(src, TEXT, 100f);
        assertTrue(shaped.stream().anyMatch(g -> g.offsetX() != 0f),
                "legacy kern must move glyphs in the source: " + shaped);
    }

    @Test
    void subsetRetainsPrunedKernForRetainedGlyphs() throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native font subsetting unavailable");
        byte[] src = resource(KERN_ONLY);
        byte[] subset = FontNormalizer.subset(src, codepoints(TEXT), true);
        Map<Long, Integer> srcPairs = kernPairs(src);
        Map<Long, Integer> subsetPairs = kernPairs(subset);
        assertFalse(subsetPairs.isEmpty(), "subset must retain a kern table (was dropped)");
        int gidA = glyphId(src, 'A');
        int gidV = glyphId(src, 'V');
        long av = pairKey(gidA, gidV);
        assertEquals(srcPairs.get(av), subsetPairs.get(av),
                "AV kern value must survive subsetting at the retained GIDs");
        assertTrue(subsetPairs.size() < srcPairs.size(),
                "kern table must be pruned to retained glyphs, not copied whole");
        for (long key : subsetPairs.keySet()) {
            assertTrue(isRetainedGlyph(src, TEXT, (int) (key >> 32))
                            && isRetainedGlyph(src, TEXT, (int) key),
                    "every retained kern pair must name glyphs the text uses");
        }
        assertEquals(advanceKeys(src, TEXT), advanceKeys(subset, TEXT),
                "shaping the subset must match shaping the source");
    }

    @Test
    void subsetWithoutRetainGidsRemapsKernPairs() throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native font subsetting unavailable");
        byte[] src = resource(KERN_ONLY);
        byte[] subset = FontNormalizer.subset(src, codepoints(TEXT), false);
        Map<Long, Integer> subsetPairs = kernPairs(subset);
        assertFalse(subsetPairs.isEmpty(), "renumbered subset must retain a kern table");
        int newA = glyphId(subset, 'A');
        int newV = glyphId(subset, 'V');
        assertEquals(kernPairs(src).get(pairKey(glyphId(src, 'A'), glyphId(src, 'V'))),
                subsetPairs.get(pairKey(newA, newV)),
                "AV kern value must be remapped to the new GIDs");
        assertEquals(advanceKeys(src, TEXT), advanceKeys(subset, TEXT),
                "shaping the renumbered subset must match shaping the source");
    }

    @Test
    void gposFontSubsetKeepsKernedAdvances() throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native font subsetting unavailable");
        byte[] src = resource(FULL);
        byte[] subset = FontNormalizer.subset(src, codepoints(TEXT), true);
        assertEquals(advanceKeys(src, TEXT), advanceKeys(subset, TEXT),
                "control arm: GPOS kern must keep shaping unchanged without the fix");
        assertFalse(kernPairs(subset).isEmpty(),
                "subset must retain the legacy kern pairs for retained glyphs");
    }

    @Test
    void pdfaEmbeddingOfKernedPairTextRetainsKern(@TempDir Path temp) throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font embedding unavailable");
        byte[] src = resource(KERN_ONLY);
        Path fontDir = Files.createDirectory(temp.resolve("fonts"));
        Files.write(fontDir.resolve("DejaVuSerif.ttf"), src);
        byte[] pdf = dejavuSerifPage();
        PdfFontEmbedder.Result result = PdfFontEmbedder.embedMissing(pdf, fontDir);
        assertEquals(List.of("DejaVuSerif"), result.embedded());
        byte[] embedded = embeddedFontFile(result.pdf());
        assertNotNull(embedded, "embedded output must carry a font program");
        assertTrue(embedded.length < src.length,
                "embedded program must be a subset, not the whole donor font");
        assertFalse(kernPairs(embedded).isEmpty(),
                "PDF/A-bound embedded subset must retain pruned legacy kern");
        assertEquals(advanceKeys(src, TEXT), advanceKeys(embedded, TEXT),
                "embedded subset must shape kerned pairs like the source font");
    }

    private static byte[] dejavuSerifPage() throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.TIMES_ROMAN), 12);
                content.newLineAtOffset(72, 720);
                content.showText(TEXT);
                content.endText();
            }
            COSDictionary font = (COSDictionary) doc.getPage(0).getResources()
                    .getCOSObject().getDictionaryObject(COSName.FONT);
            for (COSName key : font.keySet()) {
                COSDictionary dict = (COSDictionary) font.getDictionaryObject(key);
                dict.setItem(COSName.BASE_FONT, COSName.getPDFName("DejaVuSerif"));
            }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] embeddedFontFile(byte[] pdf) throws IOException {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            List<PDFont> fonts = new ArrayList<>();
            for (COSName name : doc.getPage(0).getResources().getFontNames()) {
                fonts.add(doc.getPage(0).getResources().getFont(name));
            }
            for (PDFont font : fonts) {
                PDFontDescriptor desc = font.getFontDescriptor();
                if (desc != null && desc.getFontFile2() != null) {
                    try (InputStream in = desc.getFontFile2().createInputStream()) {
                        return in.readAllBytes();
                    }
                }
            }
        }
        return null;
    }

    private static byte[] resource(String name) throws IOException {
        try (InputStream in = PdfaKernSubsetTest.class.getResourceAsStream("/" + name)) {
            assertNotNull(in, "missing test resource " + name);
            return in.readAllBytes();
        }
    }

    private static int[] codepoints(String text) {
        Set<Integer> seen = new LinkedHashSet<>();
        text.codePoints().forEach(seen::add);
        return seen.stream().mapToInt(Integer::intValue).toArray();
    }

    private static int glyphId(byte[] font, char c) {
        return FontLib.shapeText(font, String.valueOf(c), 100f).get(0).glyphId();
    }

    private static boolean isRetainedGlyph(byte[] src, String text, int gid) {
        for (int i = 0; i < text.length(); i++) {
            if (glyphId(src, text.charAt(i)) == gid) return true;
        }
        return false;
    }

    private static List<String> advanceKeys(byte[] font, String text) {
        List<String> keys = new ArrayList<>();
        for (ShapedGlyph g : FontLib.shapeText(font, text, 100f)) {
            keys.add(Math.round(g.advanceX() * 1000) + ":" + Math.round(g.offsetX() * 1000));
        }
        return keys;
    }

    private static long pairKey(int left, int right) {
        return ((long) left << 32) | (right & 0xFFFF_FFFFL);
    }

    /** Bytes of one sfnt table of the first face, or null when absent. */
    private static byte[] table(byte[] font, String tag) {
        ByteBuffer buf = ByteBuffer.wrap(font);
        int face = buf.getInt(0) == 0x74746366 ? buf.getInt(12) : 0;
        int count = buf.getShort(face + 4) & 0xFFFF;
        for (int i = 0; i < count; i++) {
            int record = face + 12 + 16 * i;
            byte[] name = new byte[4];
            buf.get(record, name);
            if (tag.equals(new String(name, java.nio.charset.StandardCharsets.US_ASCII))) {
                int offset = buf.getInt(record + 8);
                int length = buf.getInt(record + 12);
                return java.util.Arrays.copyOfRange(font, offset, offset + length);
            }
        }
        return null;
    }

    /** Legacy format-0 kern pairs keyed by retained-glyph pair. */
    private static Map<Long, Integer> kernPairs(byte[] font) {
        Map<Long, Integer> pairs = new HashMap<>();
        byte[] kern = table(font, "kern");
        if (kern == null) return pairs;
        ByteBuffer buf = ByteBuffer.wrap(kern);
        if (buf.remaining() < 4 || buf.getShort(0) != 0) return pairs;
        int subtables = buf.getShort(2) & 0xFFFF;
        int at = 4;
        for (int s = 0; s < subtables && at + 6 <= kern.length; s++) {
            int length = buf.getShort(at + 2) & 0xFFFF;
            int format = (buf.getShort(at + 4) & 0xFFFF) >> 8;
            if (format == 0 && at + 14 <= kern.length) {
                int nPairs = buf.getShort(at + 6) & 0xFFFF;
                for (int i = 0; i < nPairs; i++) {
                    int p = at + 14 + 6 * i;
                    if (p + 6 > kern.length) break;
                    int left = buf.getShort(p) & 0xFFFF;
                    int right = buf.getShort(p + 2) & 0xFFFF;
                    int value = buf.getShort(p + 4);
                    pairs.put(pairKey(left, right), value);
                }
            }
            if (length <= 0) break;
            at += length;
        }
        return pairs;
    }
}
