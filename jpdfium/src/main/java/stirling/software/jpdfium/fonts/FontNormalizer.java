package stirling.software.jpdfium.fonts;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.model.FontType;
import stirling.software.jpdfium.panama.FontLib;
import stirling.software.jpdfium.util.NativeJsonParser;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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
     * Subset a variable font for one {@code fvar} named instance.
     *
     * <p>The native subsetter carries a variable font through at its default instance and
     * cannot pin the variation coordinates, so asking it for a non-default instance would
     * silently embed the default outlines under the requested style name. This overload
     * therefore fails closed for a named instance whose coordinates differ from the axis
     * defaults, and rejects names the font does not declare. A null or blank
     * {@code instanceName}, or the instance at the axis defaults, subsets exactly as
     * {@link #subset(byte[], int[], boolean)}.
     *
     * @param instanceName  subfamily name of an {@code fvar} named instance, or null
     * @throws IllegalArgumentException when the font declares no such named instance
     * @throws JPDFiumException when the named instance is not at the axis defaults
     */
    public static byte[] subset(byte[] fontData, int[] codepoints, boolean retainGids,
                                  String instanceName) {
        if (instanceName == null || instanceName.isBlank()) {
            return subset(fontData, codepoints, retainGids);
        }
        VariableFontInfo info = variableFontInfo(fontData);
        Optional<NamedInstance> selected = info.instanceNamed(instanceName);
        if (selected.isEmpty()) {
            throw new IllegalArgumentException("no variable font named instance '" + instanceName
                    + "' (declared: " + info.instances().stream().map(NamedInstance::name).toList() + ")");
        }
        if (!info.isDefaultInstance(selected.get())) {
            throw new JPDFiumException("variable font named instance '" + selected.get().name()
                    + "' " + selected.get().coordinates() + " is not the default instance "
                    + info.defaultInstance().map(NamedInstance::coordinates).orElse(Map.of())
                    + "; subsetting cannot pin variation coordinates");
        }
        return subset(fontData, codepoints, retainGids);
    }

    /**
     * Parse the {@code fvar} table of a font program in pure Java: variation axes and
     * named instances, with subfamily and axis names resolved through the {@code name}
     * table. A collection yields its first face.
     *
     * <p>Non-SFNT input, a font without {@code fvar}, and malformed tables all yield an
     * empty {@link VariableFontInfo}; this is an inspector, not a validator.
     *
     * @throws IllegalArgumentException when {@code fontData} is null or empty
     */
    public static VariableFontInfo variableFontInfo(byte[] fontData) {
        if (fontData == null || fontData.length == 0) {
            throw new IllegalArgumentException("fontData must not be empty");
        }
        return parseFvar(ByteBuffer.wrap(fontData), 0);
    }

    /**
     * {@link #variableFontInfo(byte[])} over an already-mapped font file at a face offset
     * (0 for a standalone font, the collection offset inside a {@code ttc}). Lets the
     * embedder index every face of a collection without copying programs.
     */
    public static VariableFontInfo variableFontInfo(ByteBuffer fontData, int faceOffset) {
        if (fontData == null) throw new IllegalArgumentException("fontData must not be null");
        return parseFvar(fontData, faceOffset);
    }

    private static final VariableFontInfo NO_VARIABLE_FONT = new VariableFontInfo(List.of(), List.of());
    private static final int TTCF = 0x74746366;

    private static VariableFontInfo parseFvar(ByteBuffer b, int face) {
        try {
            int base = face;
            if (base == 0 && b.remaining() >= 16 && b.getInt(0) == TTCF) {
                int faces = b.getInt(8) & 0xFFFF;
                if (faces < 1 || b.remaining() < 12 + 4 * faces) return NO_VARIABLE_FONT;
                base = b.getInt(12);
            }
            if (base < 0 || b.remaining() - base < 12) return NO_VARIABLE_FONT;
            Long fvar = tableOffset(b, base, 0x66766172);
            Long name = tableOffset(b, base, 0x6E616D65);
            if (fvar == null || name == null) return NO_VARIABLE_FONT;
            int fvarBase = fvar.intValue();
            if (fvarBase < 0 || b.remaining() - fvarBase < 16) return NO_VARIABLE_FONT;
            int axisCount = b.getShort(fvarBase + 8) & 0xFFFF;
            int axisSize = b.getShort(fvarBase + 10) & 0xFFFF;
            int instanceCount = b.getShort(fvarBase + 12) & 0xFFFF;
            int instanceSize = b.getShort(fvarBase + 14) & 0xFFFF;
            int axesOffset = fvarBase + (b.getShort(fvarBase + 4) & 0xFFFF);
            if (axisCount < 1 || axisCount > 64 || axisSize < 20 || instanceCount > 4096
                    || instanceSize < 4 + 2 * axisCount) {
                return NO_VARIABLE_FONT;
            }
            Map<Integer, String> names = parseNames(b, name.intValue());
            List<VariationAxis> axes = new ArrayList<>(axisCount);
            for (int i = 0; i < axisCount; i++) {
                int record = axesOffset + i * axisSize;
                if (record < 0 || b.remaining() - record < 20) return NO_VARIABLE_FONT;
                String tag = tag(b, record);
                axes.add(new VariationAxis(tag,
                        fixed(b, record + 4), fixed(b, record + 8), fixed(b, record + 12),
                        names.getOrDefault(b.getShort(record + 18) & 0xFFFF, "")));
            }
            int instancesOffset = axesOffset + axisCount * axisSize;
            List<NamedInstance> instances = new ArrayList<>(instanceCount);
            for (int i = 0; i < instanceCount; i++) {
                int record = instancesOffset + i * instanceSize;
                if (record < 0 || b.remaining() - record < 4 + 4 * axisCount) return NO_VARIABLE_FONT;
                int subfamilyId = b.getShort(record) & 0xFFFF;
                Map<String, Float> coordinates = new LinkedHashMap<>(axisCount);
                for (int a = 0; a < axisCount; a++) {
                    coordinates.put(axes.get(a).tag(), fixed(b, record + 4 + 4 * a));
                }
                instances.add(new NamedInstance(names.getOrDefault(subfamilyId, ""), coordinates));
            }
            return new VariableFontInfo(axes, instances);
        } catch (RuntimeException malformed) {
            return NO_VARIABLE_FONT;
        }
    }

    private static Long tableOffset(ByteBuffer b, int face, int tag) {
        int tables = b.getShort(face + 4) & 0xFFFF;
        if (tables > 4096 || b.remaining() - face < 12 + 16 * tables) return null;
        for (int i = 0; i < tables; i++) {
            int record = face + 12 + 16 * i;
            if (b.getInt(record) == tag) {
                int offset = b.getInt(record + 8);
                int length = b.getInt(record + 12);
                if (offset < 0 || length < 0 || offset > b.remaining() - length) return null;
                return (long) offset;
            }
        }
        return null;
    }

    private static Map<Integer, String> parseNames(ByteBuffer b, int table) {
        Map<Integer, String> byId = new LinkedHashMap<>();
        Map<Integer, Integer> rank = new LinkedHashMap<>();
        if (b.remaining() - table < 6) return byId;
        int count = b.getShort(table + 2) & 0xFFFF;
        int strings = table + (b.getShort(table + 4) & 0xFFFF);
        if (count > 4096 || strings < table || strings > b.remaining()) return byId;
        for (int j = 0; j < count; j++) {
            int q = table + 6 + 12 * j;
            if (b.remaining() - q < 12) break;
            int platform = b.getShort(q) & 0xFFFF;
            int language = b.getShort(q + 4) & 0xFFFF;
            int id = b.getShort(q + 6) & 0xFFFF;
            int length = b.getShort(q + 8) & 0xFFFF;
            int offset = b.getShort(q + 10) & 0xFFFF;
            if (strings + offset + length > b.remaining() || length == 0) continue;
            byte[] raw = new byte[length];
            b.get(strings + offset, raw);
            String value;
            try {
                value = platform == 1
                        ? new String(raw, Charset.forName("x-MacRoman"))
                        : new String(raw, StandardCharsets.UTF_16BE);
            } catch (RuntimeException undecodable) {
                value = new String(raw, StandardCharsets.ISO_8859_1);
            }
            int score = platform == 3 && language == 0x409 ? 3
                    : platform == 3 || platform == 0 ? 2
                    : platform == 1 && language == 0 ? 1 : 0;
            if (score > rank.getOrDefault(id, -1)) {
                rank.put(id, score);
                byId.put(id, value);
            }
        }
        return byId;
    }

    private static String tag(ByteBuffer b, int offset) {
        byte[] raw = new byte[4];
        b.get(offset, raw);
        return new String(raw, StandardCharsets.US_ASCII);
    }

    private static float fixed(ByteBuffer b, int offset) {
        return b.getInt(offset) / 65536f;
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
     * @param hasKerning  true if font has kerning data
     * @param isSubset    true if font has a subset prefix (e.g., ABCDEF+Arial)
     * @param family      font family name
     */
    public record FontClassification(FontType type, boolean sfnt, boolean hasCmap,
                                      int numGlyphs, int unitsPerEm, boolean hasKerning,
                                      boolean isSubset, String family) {}

    /**
     * One {@code fvar} variation axis.
     *
     * @param tag           four-character axis tag, e.g. {@code wght}
     * @param minimum       lowest design coordinate
     * @param defaultValue  coordinate used when no instance is selected
     * @param maximum       highest design coordinate
     * @param name          axis display name from the {@code name} table, empty when absent
     */
    public record VariationAxis(String tag, float minimum, float defaultValue, float maximum,
                                String name) {}

    /**
     * One {@code fvar} named instance: a subfamily style pinned to per-axis coordinates.
     *
     * @param name        subfamily name from the {@code name} table, empty when unresolved
     * @param coordinates design coordinate per axis tag, in axis order
     */
    public record NamedInstance(String name, Map<String, Float> coordinates) {
        public NamedInstance {
            coordinates = coordinates == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(coordinates));
            name = name == null ? "" : name;
        }
    }

    /**
     * The {@code fvar} table of a font program: its variation axes and named instances.
     * An empty instance list means a variable font with no named instances, or no
     * variable font at all; use {@link #isVariable()} to tell them apart.
     *
     * @param axes      variation axes in {@code fvar} order
     * @param instances named instances in {@code fvar} order
     */
    public record VariableFontInfo(List<VariationAxis> axes, List<NamedInstance> instances) {
        public VariableFontInfo {
            axes = axes == null ? List.of() : List.copyOf(axes);
            instances = instances == null ? List.of() : List.copyOf(instances);
        }

        /** Whether the program declares variation axes. */
        public boolean isVariable() {
            return !axes.isEmpty();
        }

        /** The named instance with this subfamily name, matched case-insensitively. */
        public Optional<NamedInstance> instanceNamed(String name) {
            if (name == null || name.isBlank()) return Optional.empty();
            String wanted = name.trim();
            return instances.stream()
                    .filter(instance -> instance.name().equalsIgnoreCase(wanted))
                    .findFirst();
        }

        /** The first named instance at the axis defaults, if the font declares one. */
        public Optional<NamedInstance> defaultInstance() {
            return instances.stream().filter(this::isDefaultInstance).findFirst();
        }

        /**
         * Whether every coordinate of {@code instance} equals its axis default; an axis
         * the instance omits counts as default, per the OpenType {@code fvar} rules.
         */
        public boolean isDefaultInstance(NamedInstance instance) {
            if (instance == null) return false;
            for (VariationAxis axis : axes) {
                Float coordinate = instance.coordinates().get(axis.tag());
                if (coordinate != null && Float.compare(coordinate, axis.defaultValue()) != 0) {
                    return false;
                }
            }
            return isVariable();
        }
    }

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
