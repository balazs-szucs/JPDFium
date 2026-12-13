package stirling.software.jpdfium.fonts;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.doc.PdfFontAuditor;
import stirling.software.jpdfium.doc.PdfFontEmbedder;
import stirling.software.jpdfium.exception.FontNormalizationException;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.model.FontType;
import stirling.software.jpdfium.panama.FontLib;
import stirling.software.jpdfium.text.PageText;
import stirling.software.jpdfium.text.PdfTextExtractor;
import stirling.software.jpdfium.text.TextChar;
import stirling.software.jpdfium.util.NativeJsonParser;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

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
 * <p><b>Live documents.</b> {@link #normalizePage(PdfDocument, int)} and
 * {@link #normalizeAll(PdfDocument)} cannot mutate an open document: the native
 * {@code jpdfium_font_normalize_page} bridge is a stub that reports zero work
 * and no native export reloads a qpdf-rewritten document into an open
 * handle the way the XMP and font-stripping exports reload their own edits.
 * They therefore throw {@link FontNormalizationException} instead of returning
 * a fabricated all-zero {@link Result}. The byte-array entry points
 * {@link #normalizePage(byte[], int)} and {@link #normalizeAll(byte[])} perform
 * the re-subset stage for real - extract each embedded program, subset it with
 * HarfBuzz to the codepoints the document actually draws, re-embed it through
 * qpdf, and verify the extracted text afterwards - and return the rewritten
 * bytes for the caller to reopen. {@code /ToUnicode} and {@code /W} repair
 * remain native stubs ({@link #fixToUnicode} / {@link #repairWidths}) and are
 * not claimed by the byte-array results.
 *
 * <p><b>Usage</b></p>
 * <pre>{@code
 * FontNormalizer.Outcome outcome = FontNormalizer.normalizeAll(pdfBytes);
 * try (PdfDocument doc = PdfDocument.open(outcome.pdf())) {
 *     System.out.printf("%d fonts re-subsetted%n", outcome.result().resubset());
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
     * @throws FontNormalizationException always: in-place page normalization is not
     *                                    implemented; use
     *                                    {@link #normalizePage(byte[], int)}
     */
    public static Result normalizePage(PdfDocument doc, int pageIndex) {
        Objects.requireNonNull(doc, "doc must not be null");
        throw refusal("normalizePage(PdfDocument, int)");
    }

    /**
     * Normalize all pages in the document.
     *
     * @param doc open PDF document
     * @return aggregated result across all pages
     * @throws FontNormalizationException always: in-place normalization is not
     *                                    implemented; use
     *                                    {@link #normalizeAll(byte[])}
     */
    public static Result normalizeAll(PdfDocument doc) {
        Objects.requireNonNull(doc, "doc must not be null");
        throw refusal("normalizeAll(PdfDocument)");
    }

    private static FontNormalizationException refusal(String entryPoint) {
        return new FontNormalizationException(
                entryPoint + " cannot normalize an open document in place: the native"
                        + " jpdfium_font_normalize_page bridge is a stub (FD293) and no native"
                        + " export reloads a rewritten document into an open PdfDocument handle."
                        + " Use FontNormalizer.normalizePage(byte[], int) or"
                        + " FontNormalizer.normalizeAll(byte[]) and open the returned bytes.");
    }

    /**
     * Re-subset the embedded fonts used only on one page, returning rewritten bytes.
     *
     * <p>A font drawn on any other page is left alone: subsetting it to this page's
     * codepoints would drop glyphs the other pages still draw. The result counts
     * every embedded font on the page as processed and only verified re-subsets as
     * {@code resubset}; the {@code /ToUnicode}, {@code /W} and Type 1 stages are not
     * performed by this path and report zero.
     *
     * @param pdf       PDF bytes to normalize; returned unchanged (same array) when
     *                  nothing is re-subsetted
     * @param pageIndex zero-based page index
     * @return rewritten bytes (or {@code pdf} itself) and the normalization statistics
     * @throws IllegalArgumentException  when {@code pdf} is empty or {@code pageIndex}
     *                                   is outside the document
     * @throws FontNormalizationException when the bytes cannot be opened or inspected
     */
    public static Outcome normalizePage(byte[] pdf, int pageIndex) {
        if (pdf == null || pdf.length == 0) {
            throw new IllegalArgumentException("pdf must not be empty");
        }
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            if (pageIndex < 0 || pageIndex >= doc.pageCount()) {
                throw new IllegalArgumentException(
                        "pageIndex " + pageIndex + " outside document of "
                                + doc.pageCount() + " page(s)");
            }
            return normalize(pdf, doc, Set.of(pageIndex));
        } catch (JPDFiumException e) {
            throw new FontNormalizationException("page normalization refused the document: "
                    + e.getMessage(), e);
        }
    }

    /**
     * Re-subset every embedded font in the document, returning rewritten bytes.
     *
     * <p>Each candidate font is subsetted (HarfBuzz, original glyph IDs retained) to
     * the union of codepoints extracted for that font across all pages, then
     * re-embedded. Candidates are simple SFNT fonts only: CID fonts, Type 3 fonts,
     * bare Type 1 programs and fonts whose drawn codepoints are not all covered by
     * the subset are skipped, as are fonts already minimal. After embedding, the
     * extracted text of every page is compared with the input; on any mismatch the
     * original bytes are returned with {@code resubset} zero. The {@code /ToUnicode},
     * {@code /W} and Type 1 stages are not performed by this path and report zero.
     *
     * @param pdf PDF bytes to normalize; returned unchanged (same array) when
     *            nothing is re-subsetted
     * @return rewritten bytes (or {@code pdf} itself) and the normalization statistics
     * @throws IllegalArgumentException  when {@code pdf} is empty
     * @throws FontNormalizationException when the bytes cannot be opened or inspected
     */
    public static Outcome normalizeAll(byte[] pdf) {
        if (pdf == null || pdf.length == 0) {
            throw new IllegalArgumentException("pdf must not be empty");
        }
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            return normalize(pdf, doc, null);
        } catch (JPDFiumException e) {
            throw new FontNormalizationException("font normalization refused the document: "
                    + e.getMessage(), e);
        }
    }

    private static Outcome normalize(byte[] pdf, PdfDocument doc, Set<Integer> onlyPages) {
        List<PageText> beforePages = PdfTextExtractor.extractAll(doc);
        Map<String, PdfFontAuditor.FontResource> resources = new LinkedHashMap<>();
        Set<String> ambiguous = new LinkedHashSet<>();
        int processed = 0;
        for (PdfFontAuditor.FontResource resource : PdfFontAuditor.inventory(doc)) {
            if (!resource.embedded() || resource.pages().isEmpty()) continue;
            if (onlyPages != null && !onlyPages.equals(resource.pages())) continue;
            processed++;
            if (resources.putIfAbsent(resource.baseName(), resource) != null) {
                ambiguous.add(resource.baseName());
            }
        }
        for (String name : ambiguous) resources.remove(name);

        Map<String, byte[]> programs = PdfFontAuditor.fontPrograms(doc);
        Map<String, Set<Integer>> usedByFont = usedCodepoints(beforePages, onlyPages);

        byte[] current = pdf;
        int resubset = 0;
        for (Map.Entry<String, PdfFontAuditor.FontResource> entry : resources.entrySet()) {
            String baseName = entry.getKey();
            PdfFontAuditor.FontResource resource = entry.getValue();
            if (!isCandidate(resource)) continue;
            byte[] program = programs.get(baseName);
            Set<Integer> used = usedByFont.get(baseName);
            if (program == null || used == null || used.isEmpty()) continue;
            byte[] subset = subsetIfSmallerAndCovering(baseName, program, used);
            if (subset == null) continue;
            try {
                current = PdfFontEmbedder.embed(current, Map.of(baseName, subset));
                resubset++;
                LOG.log(Level.INFO, "Re-subset font {0}: {1} -> {2} bytes for {3} codepoint(s)",
                        baseName, program.length, subset.length, used.size());
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING,
                        "Font normalization skipped {0}: embed failed: {1}",
                        baseName, e.getMessage());
            }
        }

        Result result = new Result(processed, 0, 0, 0, resubset);
        if (resubset == 0) return new Outcome(pdf, result);
        if (!textPreserved(current, beforePages)) {
            LOG.log(Level.WARNING,
                    "Font normalization changed extracted text; returning the original bytes");
            return new Outcome(pdf, new Result(processed, 0, 0, 0, 0));
        }
        LOG.log(Level.INFO,
                "Font normalization: {0} embedded font(s) in scope, {1} re-subsetted",
                processed, resubset);
        return new Outcome(current, result);
    }

    private static boolean isCandidate(PdfFontAuditor.FontResource resource) {
        // CID codes are tied to the original glyph order, and Type 3 fonts carry no
        // reusable program: re-subsetting either by extracted Unicode can drop drawn
        // glyphs. The qpdf embedder also re-checks drawn codes, but it cannot recover
        // a glyph this stage already dropped.
        return resource.cidKnown() && !resource.cid()
                && !"Type3".equals(resource.subtype())
                && !"Type0".equals(resource.subtype());
    }

    private static byte[] subsetIfSmallerAndCovering(String baseName, byte[] program, Set<Integer> used) {
        FontClassification classification = classify(program);
        if (!classification.sfnt() || classification.type() == FontType.TYPE1
                || classification.type() == FontType.UNKNOWN) {
            LOG.log(Level.DEBUG, "Skipping {0}: not an SFNT program ({1})",
                    baseName, classification.type());
            return null;
        }
        int[] codepoints = used.stream().mapToInt(Integer::intValue).toArray();
        byte[] subset;
        try {
            subset = subset(program, codepoints, true);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Skipping {0}: subset failed: {1}", baseName, e.getMessage());
            return null;
        }
        if (subset.length == 0 || subset.length >= program.length) return null;
        boolean[] covered;
        try {
            covered = FontLib.coversText(subset, codepoints);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Skipping {0}: coverage check failed: {1}",
                    baseName, e.getMessage());
            return null;
        }
        for (boolean hit : covered) {
            // A drawn codepoint the subset no longer covers (symbolic fonts without a
            // Unicode cmap, ligature glyphs) would render as .notdef: skip the font.
            if (!hit) return null;
        }
        return subset;
    }

    private static Map<String, Set<Integer>> usedCodepoints(
            List<PageText> pages, Set<Integer> onlyPages) {
        Map<String, Set<Integer>> used = new LinkedHashMap<>();
        for (PageText page : pages) {
            if (onlyPages != null && !onlyPages.contains(page.pageIndex())) continue;
            for (TextChar charCard : page.chars()) {
                String fontName = charCard.fontName();
                if (fontName == null || fontName.isEmpty()) continue;
                used.computeIfAbsent(fontName, ignored -> new TreeSet<>()).add(charCard.unicode());
            }
        }
        return used;
    }

    private static boolean textPreserved(byte[] normalized, List<PageText> beforePages) {
        try (PdfDocument reopened = PdfDocument.open(normalized)) {
            List<PageText> afterPages = PdfTextExtractor.extractAll(reopened);
            if (afterPages.size() != beforePages.size()) return false;
            for (int i = 0; i < beforePages.size(); i++) {
                List<TextChar> before = beforePages.get(i).chars();
                List<TextChar> after = afterPages.get(i).chars();
                if (before.size() != after.size()) return false;
                for (int c = 0; c < before.size(); c++) {
                    if (before.get(c).unicode() != after.get(c).unicode()
                            || !Objects.equals(before.get(c).fontName(), after.get(c).fontName())) {
                        return false;
                    }
                }
            }
            return true;
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Font normalization output did not reopen: {0}", e.getMessage());
            return false;
        }
    }

    /**
     * Fix /ToUnicode CMap for all fonts on a page.
     *
     * <p>Wrong ToUnicode causes wrong text extraction, which causes patterns to miss,
     * which causes redact to silently fail. Uses FreeType to walk the font's internal
     * cmap table and generate a correct GID-&gt;Unicode map.
     *
     * <p>Note: the native bridge behind this entry point is currently a stub;
     * it repairs nothing. The byte-array normalization above does not claim this stage.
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
     * <p>Note: the native bridge behind this entry point is currently a stub;
     * it repairs nothing. The byte-array normalization above does not claim this stage.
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
        return parseClassificationJson(json);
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
     * Rewritten PDF bytes and the statistics of the pass that produced them.
     *
     * @param pdf    normalized bytes; the caller's input array, unchanged, when
     *               nothing was re-subsetted or verification rolled the pass back
     * @param result normalization statistics for this pass
     */
    public record Outcome(byte[] pdf, Result result) {}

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
     * @param hasKerning  true if font has kerning data
     * @param isSubset    true if font has a subset prefix (e.g., ABCDEF+Arial)
     * @param family      font family name
     */
    public record FontClassification(FontType type, boolean sfnt, boolean hasCmap,
                                       int numGlyphs, int unitsPerEm, boolean hasKerning,
                                       boolean isSubset, String family) {}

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
