package stirling.software.jpdfium.fonts;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.model.FontType;
import stirling.software.jpdfium.panama.FontLib;
import stirling.software.jpdfium.util.NativeJsonParser;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;

/**
 * Font normalization pipeline - fixes broken fonts that cause auto-redact failures,
 * garbled text extraction, and corrupted rendering after edits.
 *
 * <p>Broken fonts are the #1 reason auto-redact misses characters. The pipeline:
 * <pre>
 * Extract font -> Classify type -> Repair CMap ->
 * Re-subset -> Normalize to OTF/CFF -> Re-embed -> Repair /W table
 * </pre>
 *
 * <p>Each stage uses a strictly MIT-compatible native library:
 * <ul>
 *   <li><strong>FreeType</strong> (FTL/MIT) - extract, classify, width repair, Type1 parse</li>
 *   <li><strong>HarfBuzz hb-subset</strong> (MIT) - subset, layout table preservation, CFF2 output</li>
 *   <li><strong>ICU4C</strong> (Unicode License) - Unicode normalization (NFC/NFD) before CMap generation</li>
 *   <li><strong>qpdf</strong> (Apache 2.0) - stream replacement, incremental save, font dict edit</li>
 * </ul>
 *
 * <p><b>Usage</b></p>
 * <pre>{@code
 * try (PdfDocument doc = PdfDocument.open(path)) {
 *     for (int i = 0; i < doc.pageCount(); i++) {
 *         FontNormalizer.Result result = FontNormalizer.normalizePage(doc, i);
 *         System.out.printf("Page %d: %d fonts processed, %d ToUnicode fixed%n",
 *             i, result.fontsProcessed(), result.toUnicodeFixed());
 *     }
 *     RedactResult redactResult = PdfRedactor.redact(doc, opts);
 * }
 * }</pre>
 */
public final class FontNormalizer {

    private static final Logger LOG = System.getLogger(FontNormalizer.class.getName());

    private FontNormalizer() {}

    /**
     * Run the full font normalization pipeline on all fonts on a page.
     *
     * @param doc       open PDF document
     * @param pageIndex zero-based page index
     * @return normalization result with statistics
     */
    public static Result normalizePage(PdfDocument doc, int pageIndex) {
        LOG.log(Level.DEBUG, "Normalizing fonts on page {0}", pageIndex);
        String json = FontLib.normalizePage(doc.nativeHandle(), pageIndex);
        Result result = parseResultJson(json);
        LOG.log(Level.INFO,
                "Page {0}: {1} fonts processed, {2} ToUnicode fixed, {3} widths repaired, {4} Type1 converted, {5} re-subset",
                pageIndex, result.fontsProcessed, result.toUnicodeFixed,
                result.widthsRepaired, result.type1Converted, result.resubset);
        return result;
    }

    /**
     * Normalize all pages in the document.
     *
     * @param doc open PDF document
     * @return aggregated result across all pages
     */
    public static Result normalizeAll(PdfDocument doc) {
        LOG.log(Level.DEBUG, "Normalizing all {0} pages", doc.pageCount());
        int totalFonts = 0;
        int totalTuc = 0;
        int totalWidths = 0;
        int totalType1 = 0;
        int totalResubset = 0;
        for (int i = 0; i < doc.pageCount(); i++) {
            Result r = normalizePage(doc, i);
            totalFonts += r.fontsProcessed;
            totalTuc += r.toUnicodeFixed;
            totalWidths += r.widthsRepaired;
            totalType1 += r.type1Converted;
            totalResubset += r.resubset;
        }
        Result total = new Result(totalFonts, totalTuc, totalWidths, totalType1, totalResubset);
        LOG.log(Level.INFO,
                "Document total: {0} fonts processed, {1} ToUnicode fixed, {2} widths repaired",
                total.fontsProcessed, total.toUnicodeFixed, total.widthsRepaired);
        return total;
    }

    /**
     * Fix /ToUnicode CMap for all fonts on a page.
     *
     * <p>Wrong ToUnicode causes wrong text extraction, which causes patterns to miss,
     * which causes redact to silently fail. Uses FreeType to walk the font's internal
     * cmap table and generate a correct GID-&gt;Unicode map.
     *
     * @param doc       open PDF document
     * @param pageIndex zero-based page index
     * @return number of fonts repaired
     */
    public static int fixToUnicode(PdfDocument doc, int pageIndex) {
        int fixed = FontLib.fixToUnicode(doc.nativeHandle(), pageIndex);
        if (fixed > 0) {
            LOG.log(Level.INFO, "Page {0}: fixed /ToUnicode CMap for {1} font(s)", pageIndex, fixed);
        }
        return fixed;
    }

    /**
     * Repair /W (glyph width) tables using FreeType's authoritative advance widths.
     *
     * @param doc       open PDF document
     * @param pageIndex zero-based page index
     * @return number of fonts repaired
     */
    public static int repairWidths(PdfDocument doc, int pageIndex) {
        int repaired = FontLib.repairWidths(doc.nativeHandle(), pageIndex);
        if (repaired > 0) {
            LOG.log(Level.INFO, "Page {0}: repaired /W table for {1} font(s)", pageIndex, repaired);
        }
        return repaired;
    }

    /**
     * Classify a font from its raw bytes using FreeType.
     *
     * @param fontData raw font file bytes
     * @return font classification information
     */
    public static FontClassification classify(byte[] fontData) {
        String json = FontLib.classify(fontData);
        FontClassification parsed = parseClassificationJson(json);
        // FreeType's has_kerning only reports the legacy driver kerning
        // interface ('kern' table / Type1 AFM). OpenType-CFF fonts carry
        // kerning in the GPOS 'kern' feature instead, which FreeType does
        // not surface there, so OR in a direct sfnt table scan.
        if (!parsed.hasKerning() && sfntHasKerningData(fontData)) {
            return new FontClassification(parsed.type(), parsed.sfnt(), parsed.hasCmap(),
                    parsed.numGlyphs(), parsed.unitsPerEm(), true, parsed.isSubset(),
                    parsed.family());
        }
        return parsed;
    }

    /**
     * True when an sfnt program (including each face of a {@code ttc})
     * carries kerning data: a legacy {@code kern} table, or a GPOS
     * {@code kern} feature. Bare CFF/Type1 programs have no sfnt directory
     * and carry no kerning data, so they report false.
     */
    static boolean sfntHasKerningData(byte[] fontData) {
        if (fontData == null || fontData.length < 12) return false;
        if (fontData[0] == 't' && fontData[1] == 't' && fontData[2] == 'c' && fontData[3] == 'f') {
            long numFonts = u32(fontData, 8);
            if (numFonts < 0 || numFonts > 255) return false;
            for (int i = 0; i < numFonts; i++) {
                long face = u32(fontData, 12 + 4L * i);
                if (face >= 0 && sfntFaceHasKerningData(fontData, face)) return true;
            }
            return false;
        }
        return sfntFaceHasKerningData(fontData, 0);
    }

    private static boolean sfntFaceHasKerningData(byte[] fontData, long face) {
        long numTables = u16(fontData, face + 4);
        if (numTables < 0 || face + 12 + numTables * 16 > fontData.length) return false;
        for (int i = 0; i < numTables; i++) {
            long record = face + 12 + 16L * i;
            long tableOff = u32(fontData, record + 8);
            long tableLen = u32(fontData, record + 12);
            if (tableOff < 0 || tableLen < 0 || tableOff + tableLen > fontData.length) continue;
            if (tagEquals(fontData, record, new byte[] {'k', 'e', 'r', 'n'})) return true;
            if (tagEquals(fontData, record, new byte[] {'G', 'P', 'O', 'S'})
                    && gposHasKernFeature(fontData, tableOff, tableLen)) {
                return true;
            }
        }
        return false;
    }

    /** GPOS header feature-list offset (0x00010000 and 0x00010001 share the layout prefix). */
    private static boolean gposHasKernFeature(byte[] fontData, long gposOff, long gposLen) {
        if (gposLen < 10) return false;
        long featureList = u16(fontData, gposOff + 6);
        if (featureList < 0 || featureList + 2 > gposLen) return false;
        long count = u16(fontData, gposOff + featureList);
        if (count < 0 || featureList + 2 + count * 6 > gposLen) return false;
        for (int i = 0; i < count; i++) {
            long record = gposOff + featureList + 2 + 6L * i;
            if (tagEquals(fontData, record, new byte[] {'k', 'e', 'r', 'n'})) return true;
        }
        return false;
    }

    private static boolean tagEquals(byte[] data, long off, byte[] tag) {
        return off + 4 <= data.length
                && data[(int) off] == tag[0] && data[(int) off + 1] == tag[1]
                && data[(int) off + 2] == tag[2] && data[(int) off + 3] == tag[3];
    }

    private static int u16(byte[] data, long off) {
        if (off < 0 || off + 2 > data.length) return -1;
        return ((data[(int) off] & 0xff) << 8) | (data[(int) off + 1] & 0xff);
    }

    private static long u32(byte[] data, long off) {
        if (off < 0 || off + 4 > data.length) return -1;
        return ((data[(int) off] & 0xffL) << 24) | ((data[(int) off + 1] & 0xffL) << 16)
                | ((data[(int) off + 2] & 0xffL) << 8) | (data[(int) off + 3] & 0xffL);
    }

    /**
     * Re-subset a font using HarfBuzz hb-subset, retaining only the given codepoints.
     *
     * <p>Use {@code retainGids=true} to keep original glyph IDs so existing content streams
     * continue to reference correct glyphs after subsetting.
     *
     * @param fontData    raw font bytes
     * @param codepoints  Unicode codepoints to retain in the subset
     * @param retainGids  if true, keep original GIDs (HB_SUBSET_FLAGS_RETAIN_GIDS)
     * @return subsetted font bytes
     */
    public static byte[] subset(byte[] fontData, int[] codepoints, boolean retainGids) {
        return FontLib.subset(fontData, codepoints, retainGids);
    }

    /**
     * Extract raw font data from a page.
     *
     * @param pageHandle native page handle
     * @param fontIndex  zero-based index among distinct fonts on this page
     * @return raw font bytes
     */
    public static byte[] extractFontData(long pageHandle, int fontIndex) {
        return FontLib.getData(pageHandle, fontIndex);
    }

    /**
     * Result of font normalization.
     *
     * @param fontsProcessed total fonts analyzed
     * @param toUnicodeFixed fonts whose /ToUnicode CMap was repaired
     * @param widthsRepaired fonts whose /W table was corrected
     * @param type1Converted Type 1 fonts converted to CFF-flavored OTF
     * @param resubset       fonts re-subsetted with HarfBuzz hb-subset
     */
    public record Result(int fontsProcessed, int toUnicodeFixed, int widthsRepaired,
                          int type1Converted, int resubset) {}

    /**
     * Font classification information.
     *
     * @param type        font type (TrueType, CFF, CFF2, Type1)
     * @param sfnt        true if SFNT container
     * @param hasCmap     true if font has a character map
     * @param numGlyphs   number of glyphs in the font
     * @param unitsPerEm  font design units per em
     * @param hasKerning  true if font has kerning data: a legacy {@code kern}
     *                    table, or a GPOS {@code kern} feature (the usual
     *                    carrier in OpenType-CFF). Bare CFF/Type1 programs
     *                    carry no kerning data and report false here.
     * @param isSubset    true if font has a subset prefix (e.g., ABCDEF+Arial)
     * @param family      font family name
     */
    public record FontClassification(FontType type, boolean sfnt, boolean hasCmap,
                                      int numGlyphs, int unitsPerEm, boolean hasKerning,
                                      boolean isSubset, String family) {}

    private static Result parseResultJson(String json) {
        if (json == null || json.isEmpty()) return new Result(0, 0, 0, 0, 0);
        return new Result(
                NativeJsonParser.intField(json, "fonts_processed"),
                NativeJsonParser.intField(json, "tounicode_fixed"),
                NativeJsonParser.intField(json, "widths_repaired"),
                NativeJsonParser.intField(json, "type1_converted"),
                NativeJsonParser.intField(json, "resubset")
        );
    }

    private static FontClassification parseClassificationJson(String json) {
        if (json == null || json.isEmpty()) {
            return new FontClassification(FontType.UNKNOWN, false, false, 0, 0, false, false, "");
        }
        return new FontClassification(
                FontType.fromName(NativeJsonParser.stringField(json, "type")),
                NativeJsonParser.boolField(json, "sfnt"),
                NativeJsonParser.boolField(json, "has_cmap"),
                NativeJsonParser.intField(json, "num_glyphs"),
                NativeJsonParser.intField(json, "units_per_em"),
                NativeJsonParser.boolField(json, "has_kerning"),
                NativeJsonParser.boolField(json, "is_subset"),
                NativeJsonParser.stringField(json, "family")
        );
    }
}
