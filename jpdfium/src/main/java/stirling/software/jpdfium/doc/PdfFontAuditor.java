package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.panama.AnnotationBindings;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.panama.PageEditBindings;
import stirling.software.jpdfium.panama.QpdfLib;
import stirling.software.jpdfium.util.NativeJsonParser;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Audit fonts used in a PDF document.
 *
 * Enumerates every distinct font referenced by text objects on each page,
 * inside nested form XObjects, and across annotation appearance streams when
 * supported by the loaded native library, reporting the font name, family, weight, flags,
 * embedding status, italic angle, and font data size.
 *
 * <pre>{@code
 * try (PdfDocument doc = PdfDocument.open(Path.of("input.pdf"))) {
 *     PdfFontAuditor.AuditReport report = PdfFontAuditor.audit(doc);
 *     for (PdfFontAuditor.FontInfo fi : report.fonts()) {
 *         System.out.printf("%-30s embedded=%b weight=%d flags=0x%04x pages=%s%n",
 *             fi.baseName(), fi.embedded(), fi.weight(), fi.flags(), fi.pages());
 *     }
 *     if (!report.nonEmbeddedFonts().isEmpty()) {
 *         System.out.println("WARNING: Non-embedded fonts: " + report.nonEmbeddedFonts());
 *     }
 * }
 * }</pre>
 */
public final class PdfFontAuditor {

    private PdfFontAuditor() {}

    private static final int FPDF_PAGEOBJ_TEXT = 1;
    private static final int FPDF_PAGEOBJ_FORM = 5;

    /**
     * Information about a single font used in the document.
     */
    public record FontInfo(
            String baseName,      // PostScript name (e.g. "TimesNewRomanPSMT")
            String familyName,    // Family name (e.g. "Times New Roman")
            boolean embedded,     // true if font data is embedded
            int weight,           // 400=normal, 700=bold, -1=unknown
            int flags,            // PDF font descriptor flags (ISO 32000-1 table 123)
            int italicAngle,      // Degrees counterclockwise from vertical
            long fontDataSize,    // Size of embedded font data in bytes (0 if not embedded)
            Set<Integer> pages,   // Set of page indices where this font appears
            float ascent,         // Font ascent in glyph space (1000 units/em), NaN when unavailable
            float descent,        // Font descent in glyph space (negative), NaN when unavailable
            String subtype,       // /Subtype without slash (e.g. "Type0"), empty when unknown
            String encoding,      // named encoding (e.g. "Identity-H"), empty when unknown
            boolean cid,          // true for a Type 0 font with a CID descendant, when known
            String descendantSubtype, // CID descendant /Subtype (CIDFontType0/2), empty when unknown
            String cidRegistry,   // Descendant /CIDSystemInfo /Registry, empty when unknown
            String cidOrdering,   // Descendant /CIDSystemInfo /Ordering, empty when unknown
            int cidSupplement,    // Descendant /CIDSystemInfo /Supplement, -1 when unknown
            boolean hasVerticalMetrics // descendant carries /DW2 and/or /W2, when known
    ) {
        public FontInfo {
            if (subtype == null) subtype = "";
            if (encoding == null) encoding = "";
            if (descendantSubtype == null) descendantSubtype = "";
            if (cidRegistry == null) cidRegistry = "";
            if (cidOrdering == null) cidOrdering = "";
            if (pages == null) pages = Set.of();
        }

        /** The 8-component form predating ascent/descent/subtype/encoding exposure. */
        public FontInfo(String baseName, String familyName, boolean embedded, int weight, int flags,
                int italicAngle, long fontDataSize, Set<Integer> pages) {
            this(baseName, familyName, embedded, weight, flags, italicAngle, fontDataSize, pages,
                    Float.NaN, Float.NaN, "", "", false, "", "", "", -1, false);
        }

        /** Six-letter subset tag from {@code ABCDEF+FontName}, or empty when not a subset name. */
        public String subsetTag() {
            return subsetTagOf(baseName);
        }

        /** {@link #baseName()} without a non-empty subset tag prefix. */
        public String strippedBaseName() {
            return strippedBaseNameOf(baseName);
        }

        /** True when {@code baseName} carries a six-uppercase-letter subset tag. */
        public boolean isSubset() {
            return !subsetTag().isEmpty();
        }

        /**
         * CID collection ordering: the descendant's real {@code /CIDSystemInfo /Ordering}
         * ({@code Japan1}, {@code GB1}, {@code CNS1}, {@code Korea1}) when the inventory
         * reported it, otherwise the ordering inferred from the predefined CMap name in
         * {@link #encoding()}. The inferred form is empty for {@code Identity-H} CJK fonts,
         * whose ordering only the descendant dict carries.
         */
        public String collectionOrdering() {
            return !cidOrdering.isEmpty() ? cidOrdering : orderingForEncoding(encoding);
        }

        /**
         * Language of the collection identified by {@link #collectionOrdering()}: {@code ja}
         * for Japan1, {@code zh-CN} for GB1, {@code zh-TW} for CNS1, {@code ko} for Korea1,
         * or empty when unknown.
         */
        public String collectionLanguage() {
            return languageForOrdering(collectionOrdering());
        }

        /**
         * True when {@link #encoding()} is a vertical predefined CMap (name ends {@code -V}).
         * Custom CMap streams report their {@code /WMode} instead and are not detected here.
         */
        public boolean isVerticalWriting() {
            return isVerticalEncoding(encoding);
        }
    }

    /** Font descriptor flag constants (ISO 32000-1:2008 table 123). */
    public static final int FLAG_FIXED_PITCH   = 1;
    public static final int FLAG_SERIF         = 1 << 1;
    public static final int FLAG_SYMBOLIC      = 1 << 2;
    public static final int FLAG_SCRIPT        = 1 << 3;
    public static final int FLAG_NONSYMBOLIC   = 1 << 5;
    public static final int FLAG_ITALIC        = 1 << 6;
    public static final int FLAG_ALL_CAP       = 1 << 16;
    public static final int FLAG_SMALL_CAP     = 1 << 17;
    public static final int FLAG_FORCE_BOLD    = 1 << 18;

    /**
     * Result of a font audit.
     */
    public record AuditReport(
            List<FontInfo> fonts,
            List<FontInfo> nonEmbeddedFonts,
            int totalFontCount,
            int embeddedCount,
            int nonEmbeddedCount
    ) {}

    /**
     * One font dictionary as stored in the PDF, independent of whether any page draws with it.
     *
     * @param baseName      {@code /BaseFont} without the leading slash
     * @param subtype       {@code /Subtype} without the leading slash, e.g. {@code Type1}
     * @param encoding      named encoding, {@code custom} for an encoding dictionary without
     *                      {@code /BaseEncoding}, or empty
     * @param embedded      the font descriptor or its CID descendant carries a readable font
     *                      program
     * @param hasDescriptor the font or its CID descendant has a {@code /FontDescriptor}
     * @param cid           the font is a Type 0 font with a CID descendant
     * @param cidKnown      the native inventory established the CID status
     * @param hasToUnicode  the font has a readable {@code /ToUnicode} stream
     * @param cidToGidMap   {@code Identity}, {@code stream}, or empty
     * @param pages         page indices whose resource dictionaries reach this font; empty for
     *                      fonts that only exist in unused resources or AcroForm {@code /DR}
     * @param object        {@code "obj gen"} for an indirect font, empty for a direct one
     * @param descendantSubtype CID descendant {@code /Subtype} ({@code CIDFontType0}/{@code 2}),
     *                      empty when the native inventory could not report it
     * @param cidRegistry   descendant {@code /CIDSystemInfo /Registry}, empty when unknown
     * @param cidOrdering   descendant {@code /CIDSystemInfo /Ordering}, empty when unknown
     * @param cidSupplement descendant {@code /CIDSystemInfo /Supplement}, -1 when unknown
     * @param hasVerticalMetrics descendant carries {@code /DW2} and/or {@code /W2}
     */
    public record FontResource(
            String baseName,
            String subtype,
            String encoding,
            boolean embedded,
            boolean hasDescriptor,
            boolean cid,
            boolean cidKnown,
            boolean hasToUnicode,
            String cidToGidMap,
            Set<Integer> pages,
            String object,
            String descendantSubtype,
            String cidRegistry,
            String cidOrdering,
            int cidSupplement,
            boolean hasVerticalMetrics
    ) {
        public FontResource {
            if (descendantSubtype == null) descendantSubtype = "";
            if (cidRegistry == null) cidRegistry = "";
            if (cidOrdering == null) cidOrdering = "";
            if (pages == null) pages = Set.of();
        }

        /** The 11-component form predating descendant/ROS/vertical-metrics exposure. */
        public FontResource(String baseName, String subtype, String encoding, boolean embedded,
                boolean hasDescriptor, boolean cid, boolean cidKnown, boolean hasToUnicode,
                String cidToGidMap, Set<Integer> pages, String object) {
            this(baseName, subtype, encoding, embedded, hasDescriptor, cid, cidKnown, hasToUnicode,
                    cidToGidMap, pages, object, "", "", "", -1, false);
        }

        /** True when no page resource dictionary reaches this font. */
        public boolean resourceOnly() {
            return pages.isEmpty();
        }

        /** Six-letter subset tag from {@code ABCDEF+FontName}, or empty when not a subset name. */
        public String subsetTag() {
            return subsetTagOf(baseName);
        }

        /** {@link #baseName()} without a non-empty subset tag prefix. */
        public String strippedBaseName() {
            return strippedBaseNameOf(baseName);
        }

        /** True when {@code baseName} carries a six-uppercase-letter subset tag. */
        public boolean isSubset() {
            return !subsetTag().isEmpty();
        }

        /**
         * CID collection ordering: the descendant's real {@code /CIDSystemInfo /Ordering} when
         * the inventory reported it, otherwise the ordering inferred from the predefined CMap
         * name in {@link #encoding()}. The inferred form is empty for {@code Identity-H} CJK
         * fonts, whose ordering only the descendant dict carries.
         */
        public String collectionOrdering() {
            return !cidOrdering.isEmpty() ? cidOrdering : orderingForEncoding(encoding);
        }

        /** {@code ja} for Japan1, {@code zh-CN} for GB1, {@code zh-TW} for CNS1, {@code ko} for Korea1. */
        public String collectionLanguage() {
            return languageForOrdering(collectionOrdering());
        }

        /** True when {@link #encoding()} is a vertical predefined CMap (name ends {@code -V}). */
        public boolean isVerticalWriting() {
            return isVerticalEncoding(encoding);
        }
    }

    /**
     * Six-uppercase-letter subset tag of a {@code /BaseFont} name ({@code ABCDEF+FontName}), or
     * empty when the name has no valid tag. A tag requires exactly six uppercase ASCII letters,
     * a {@code +}, and a non-empty remainder; names such as {@code *Arial-68771-Identity-H} or
     * five-letter prefixes are not subset tags.
     */
    public static String subsetTagOf(String baseName) {
        if (baseName == null || baseName.length() < 8 || baseName.charAt(6) != '+') return "";
        for (int i = 0; i < 6; i++) {
            char c = baseName.charAt(i);
            if (c < 'A' || c > 'Z') return "";
        }
        return baseName.substring(0, 6);
    }

    /** {@code baseName} with a valid subset tag and its {@code +} removed. */
    public static String strippedBaseNameOf(String baseName) {
        String tag = subsetTagOf(baseName);
        return tag.isEmpty() ? baseName : baseName.substring(7);
    }

    /**
     * CID collection ordering named by a predefined CMap encoding: {@code UniJIS-UTF16-H},
     * {@code 90ms-RKSJ-H} and {@code Adobe-Japan1-4} all name the Japan1 collection, and so on
     * for GB1/CNS1/Korea1. Returns empty for {@code Identity-H}/{@code Identity-V}, custom
     * CMap streams, and non-CID encodings, which carry no collection in their name.
     */
    static String orderingForEncoding(String encoding) {
        if (encoding == null || encoding.isEmpty()) return "";
        if (encoding.contains("Japan1") || encoding.startsWith("UniJIS")
                || encoding.contains("RKSJ") || encoding.contains("EUC-JP")
                || encoding.startsWith("SJIS") || encoding.startsWith("83pv")) return "Japan1";
        if (encoding.contains("GB1") || encoding.startsWith("UniGB") || encoding.startsWith("GB-")
                || encoding.startsWith("GBpc-") || encoding.startsWith("GBK-")
                || encoding.startsWith("GBT-") || encoding.startsWith("GB2312")) return "GB1";
        if (encoding.contains("CNS1") || encoding.startsWith("UniCNS") || encoding.contains("B5pc")
                || encoding.startsWith("HKscs") || encoding.startsWith("ETen")) return "CNS1";
        if (encoding.contains("Korea1") || encoding.startsWith("UniKS") || encoding.startsWith("KSC")
                || encoding.startsWith("Johab")) return "Korea1";
        return "";
    }

    /** Language tag for a CID collection ordering, or empty when the ordering is unknown. */
    static String languageForOrdering(String ordering) {
        if (ordering == null) return "";
        return switch (ordering) {
            case "Japan1" -> "ja";
            case "GB1" -> "zh-CN";
            case "CNS1" -> "zh-TW";
            case "Korea1" -> "ko";
            default -> "";
        };
    }

    /** True for a vertical predefined CMap name such as {@code UniJIS-UTF16-V}. */
    static boolean isVerticalEncoding(String encoding) {
        return encoding != null && encoding.endsWith("-V");
    }

    /**
     * Check whether font auditing is supported by the loaded native library.
     */
    public static boolean isSupported() {
        return PageEditBindings.FPDFPage_CountObjects != null
                && PageEditBindings.FPDFPage_GetObject != null
                && PageEditBindings.FPDFPageObj_GetType != null
                && PageEditBindings.FPDFTextObj_GetFont != null
                && PageEditBindings.FPDFFont_GetBaseFontName != null;
    }

    /**
     * Audit all fonts in the document.
     *
     * @param doc open PDF document
     * @return audit report
     */
    public static AuditReport audit(PdfDocument doc) {
        if (!isSupported()) {
            throw new JPDFiumException("Font auditing is not supported by this PDFium build");
        }
        // Track unique fonts by base name -> builder
        Map<String, FontBuilder> fontMap = new LinkedHashMap<>();

        for (int pageIdx = 0; pageIdx < doc.pageCount(); pageIdx++) {
            try (PdfPage page = doc.page(pageIdx)) {
                MemorySegment rawPage = page.rawHandleForRead();
                int objCount;
                try {
                    objCount = (int) PageEditBindings.FPDFPage_CountObjects.invokeExact(rawPage);
                } catch (Throwable t) {
                    NativeRuntime.rethrowFatal(t);
                    throw new JPDFiumException("Failed to count page objects on page " + pageIdx, t);
                }

                Set<Long> seenOnPage = new HashSet<>();
                for (int i = 0; i < objCount; i++) {
                    MemorySegment obj;
                    try {
                        obj = (MemorySegment) PageEditBindings.FPDFPage_GetObject.invokeExact(rawPage, i);
                    } catch (Throwable t) {
                        NativeRuntime.rethrowFatal(t);
                        throw new JPDFiumException("Failed to get page object " + i + " on page " + pageIdx, t);
                    }
                    if (obj.equals(MemorySegment.NULL)) continue;
                    scanObject(obj, pageIdx, fontMap, seenOnPage, 0);
                }

                if (AnnotationBindings.FPDFPage_GetAnnotCount != null) {
                    int annotCount;
                    try {
                        annotCount = (int) AnnotationBindings.FPDFPage_GetAnnotCount.invokeExact(rawPage);
                    } catch (Throwable t) {
                        NativeRuntime.rethrowFatal(t);
                        throw new JPDFiumException("Failed to get annotation count on page " + pageIdx, t);
                    }
                    if (annotCount > 0) {
                        if (AnnotationBindings.FPDFAnnot_GetObjectCount == null
                                || AnnotationBindings.FPDFAnnot_GetObject == null) {
                            throw new JPDFiumException("Annotation font inspection is required but not supported by this PDFium build");
                        }
                        for (int a = 0; a < annotCount; a++) {
                            MemorySegment annot;
                            try {
                                annot = (MemorySegment) AnnotationBindings.FPDFPage_GetAnnot.invokeExact(rawPage, a);
                            } catch (Throwable t) {
                                NativeRuntime.rethrowFatal(t);
                                throw new JPDFiumException("Failed to get annotation " + a + " on page " + pageIdx, t);
                            }
                            if (annot.equals(MemorySegment.NULL)) continue;
                            try {
                                int annotObjCount = (int) AnnotationBindings.FPDFAnnot_GetObjectCount.invokeExact(annot);
                                for (int j = 0; j < annotObjCount; j++) {
                                    MemorySegment obj = (MemorySegment) AnnotationBindings.FPDFAnnot_GetObject.invokeExact(annot, j);
                                    if (obj.equals(MemorySegment.NULL)) continue;
                                    scanObject(obj, pageIdx, fontMap, seenOnPage, 0);
                                }
                            } catch (Throwable t) {
                                NativeRuntime.rethrowFatal(t);
                                throw t instanceof JPDFiumException jpe ? jpe : new JPDFiumException(t);
                            } finally {
                                try {
                                    AnnotationBindings.FPDFPage_CloseAnnot.invokeExact(annot);
                                } catch (Throwable t) {
                                    NativeRuntime.rethrowFatal(t);
                                }
                            }
                        }
                    }
                }
            }
        }

        // Merge fonts with the same base name (from different handle addresses)
        Map<String, FontBuilder> merged = new LinkedHashMap<>();
        for (FontBuilder fb : fontMap.values()) {
            FontBuilder existing = merged.get(fb.baseName);
            if (existing != null) {
                existing.pages.addAll(fb.pages);
                existing.embedded = existing.embedded && fb.embedded;
            } else {
                merged.put(fb.baseName, fb);
            }
        }

        List<FontInfo> fonts = new ArrayList<>();
        List<FontInfo> nonEmbedded = new ArrayList<>();
        for (FontBuilder fb : merged.values()) {
            FontInfo fi = fb.build();
            fonts.add(fi);
            if (!fi.embedded()) nonEmbedded.add(fi);
        }

        return new AuditReport(
                Collections.unmodifiableList(fonts),
                Collections.unmodifiableList(nonEmbedded),
                fonts.size(),
                fonts.size() - nonEmbedded.size(),
                nonEmbedded.size()
        );
    }

    /**
     * Audit page fonts and every font dictionary in the file. Resource-only fonts have empty
     * pages, no family data, and no size; Type 3 fonts count as embedded. Fonts sharing a
     * {@code /BaseFont} but differing in subtype or encoding (the horizontal/vertical Type 0
     * pair of many CJK documents) stay separate entries. Without native inventory this falls
     * back to the page audit, which can omit AcroForm {@code /DR} fonts.
     *
     * @param doc open PDF document
     * @return page and resource font audit
     */
    public static AuditReport auditAll(PdfDocument doc) {
        AuditReport pageReport = audit(doc);
        List<FontResource> resources = inventory(doc);
        if (resources.isEmpty()) return pageReport;

        Map<String, FontInfo> pageByName = new LinkedHashMap<>();
        for (FontInfo font : pageReport.fonts()) pageByName.putIfAbsent(font.baseName(), font);

        Map<String, ResourceAggregate> aggregate = new LinkedHashMap<>();
        for (FontResource resource : resources) {
            if (resource.baseName().isEmpty()) continue;
            // Key by subtype+encoding as well as name: same-name CJK Type 0 fonts differing
            // only in encoding (Identity-H vs Identity-V) are distinct fonts, and merging
            // them would hide the vertical variant behind the first encoding seen.
            String key = resource.baseName() + '\0' + resource.subtype() + '\0' + resource.encoding();
            ResourceAggregate existing = aggregate.get(key);
            if (existing == null) {
                aggregate.put(key, new ResourceAggregate(resource));
            } else {
                existing.add(resource);
            }
        }

        // The inventory is authoritative; page-only fallback objects are not embeddable fonts.
        List<FontInfo> fonts = new ArrayList<>(aggregate.size());
        List<FontInfo> nonEmbedded = new ArrayList<>();
        for (ResourceAggregate agg : aggregate.values()) {
            FontInfo page = pageByName.get(agg.baseName);
            FontInfo font = agg.build(page);
            fonts.add(font);
            if (!font.embedded()) nonEmbedded.add(font);
        }
        return new AuditReport(
                List.copyOf(fonts),
                List.copyOf(nonEmbedded),
                fonts.size(),
                fonts.size() - nonEmbedded.size(),
                nonEmbedded.size());
    }

    /**
     * Check if any non-embedded font resources remain, including unused resource dictionaries
     * and AcroForm {@code /DR}.
     */
    public static boolean hasNonEmbeddedFonts(PdfDocument doc) {
        return !auditAll(doc).nonEmbeddedFonts().isEmpty();
    }

    /** True when this native build can report document-wide font resources. */
    public static boolean inventoryAvailable() {
        return QpdfLib.isFontInventorySupported();
    }

    /**
     * Inventory every font dictionary, including fonts that no page draws with.
     *
     * @param doc open PDF document
     * @return fonts in file order, or an empty list when the native build cannot inventory
     */
    public static List<FontResource> inventory(PdfDocument doc) {
        // sourceBytes() is the open-time snapshot. After an in-memory edit it no longer
        // describes the document, so inventory the serialized current state instead.
        byte[] source = doc.sourceBytes();
        if (doc.isContentModified() || source == null) source = doc.saveBytes();
        return source == null ? List.of() : inventoryBytes(source);
    }

    /**
     * Names of every non-embedded font resource, including unused resource dictionaries and
     * AcroForm {@code /DR}. Falls back to the page audit when resource inventory is unavailable.
     */
    static List<String> unembeddedNames(byte[] pdf) {
        Set<String> names = new LinkedHashSet<>();
        for (FontResource resource : unembeddedResources(pdf)) names.add(resource.baseName());
        return List.copyOf(names);
    }

    /** Non-embedded resources, or synthetic page-font entries without native inventory. */
    static List<FontResource> unembeddedResources(byte[] pdf) {
        if (QpdfLib.isFontInventorySupported()) {
            String json = QpdfLib.inspectFonts(pdf);
            if (json != null) {
                List<FontResource> all = parseInventory(json);
                if (!all.isEmpty()) {
                    List<FontResource> resources = new ArrayList<>();
                    for (FontResource resource : all) {
                        if (resource.baseName().isEmpty() || resource.embedded()
                                || "Type3".equals(resource.subtype())) continue;
                        resources.add(resource);
                    }
                    return resources;
                }
            }
        }
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            List<FontResource> resources = new ArrayList<>();
            for (FontInfo font : audit(doc).nonEmbeddedFonts()) {
                resources.add(new FontResource(
                        font.baseName(), "", "", false, false, false, false, false, "", Set.of(), ""));
            }
            return resources;
        } catch (Exception e) {
            throw e instanceof JPDFiumException jpe ? jpe : new JPDFiumException(e);
        }
    }

    static List<FontResource> inventoryBytes(byte[] pdf) {
        String json = QpdfLib.inspectFonts(pdf);
        return json == null ? List.of() : parseInventory(json);
    }

    static List<FontResource> parseInventory(String json) {
        if (json.length() <= 2) return List.of();
        List<Map<String, String>> parsed = NativeJsonParser.parseArray(json);
        List<FontResource> resources = new ArrayList<>(parsed.size());
        for (Map<String, String> field : parsed) {
            String baseName = field.getOrDefault("baseFont", "");
            if (baseName.isEmpty()) continue;
            resources.add(new FontResource(
                    baseName,
                    field.getOrDefault("subtype", ""),
                    field.getOrDefault("encoding", ""),
                    "true".equals(field.get("program")),
                    "true".equals(field.get("descriptor")),
                    "true".equals(field.get("cid")),
                    true,
                    "true".equals(field.get("toUnicode")),
                    field.getOrDefault("cidToGid", ""),
                    parsePages(field.get("pages")),
                    field.getOrDefault("object", ""),
                    // Older native builds omit the descendant fields; they stay empty/-1.
                    field.getOrDefault("descendantSubtype", ""),
                    field.getOrDefault("cidRegistry", ""),
                    field.getOrDefault("cidOrdering", ""),
                    parseSupplement(field.get("cidSupplement")),
                    "true".equals(field.get("verticalMetrics"))));
        }
        return resources;
    }

    private static int parseSupplement(String value) {
        if (value == null || value.isEmpty()) return -1;
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static Set<Integer> parsePages(String pages) {
        if (pages == null || pages.isEmpty()) return Set.of();
        Set<Integer> result = new TreeSet<>();
        for (String token : pages.split(",")) {
            int dash = token.indexOf('-');
            try {
                if (dash < 0) {
                    result.add(Integer.parseInt(token));
                } else {
                    int start = Integer.parseInt(token.substring(0, dash));
                    int end = Integer.parseInt(token.substring(dash + 1));
                    for (int page = start; page <= end; page++) result.add(page);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return Collections.unmodifiableSet(result);
    }

    private static final class ResourceAggregate {
        private final String baseName;
        private boolean anyEmbedded = true;
        private boolean type3;
        private boolean cid;
        private boolean hasVerticalMetrics;
        private String subtype = "";
        private String encoding = "";
        private String descendantSubtype = "";
        private String cidRegistry = "";
        private String cidOrdering = "";
        private int cidSupplement = -1;
        private final Set<Integer> pages = new TreeSet<>();

        ResourceAggregate(FontResource first) {
            baseName = first.baseName();
            add(first);
        }

        void add(FontResource resource) {
            anyEmbedded &= resource.embedded();
            type3 |= "Type3".equals(resource.subtype());
            cid |= resource.cid();
            hasVerticalMetrics |= resource.hasVerticalMetrics();
            if (subtype.isEmpty()) subtype = resource.subtype();
            if (encoding.isEmpty()) encoding = resource.encoding();
            if (descendantSubtype.isEmpty()) descendantSubtype = resource.descendantSubtype();
            if (cidRegistry.isEmpty()) cidRegistry = resource.cidRegistry();
            if (cidOrdering.isEmpty()) cidOrdering = resource.cidOrdering();
            if (cidSupplement < 0) cidSupplement = resource.cidSupplement();
            pages.addAll(resource.pages());
        }

        FontInfo build(FontInfo page) {
            boolean effectiveEmbedded = anyEmbedded || type3;
            if (page == null) {
                // No descriptor means no flags; zero is safer than reporting unknown flags.
                return new FontInfo(baseName, "", effectiveEmbedded, -1, 0, 0, 0,
                        Collections.unmodifiableSet(pages),
                        Float.NaN, Float.NaN, subtype, encoding, cid,
                        descendantSubtype, cidRegistry, cidOrdering, cidSupplement,
                        hasVerticalMetrics);
            }
            Set<Integer> usedPages = page.pages().isEmpty() ? pages : page.pages();
            return new FontInfo(
                    page.baseName(),
                    page.familyName(),
                    effectiveEmbedded,
                    page.weight(),
                    page.flags(),
                    page.italicAngle(),
                    page.fontDataSize(),
                    usedPages,
                    page.ascent(),
                    page.descent(),
                    subtype.isEmpty() ? page.subtype() : subtype,
                    encoding.isEmpty() ? page.encoding() : encoding,
                    cid || page.cid(),
                    descendantSubtype.isEmpty() ? page.descendantSubtype() : descendantSubtype,
                    cidRegistry.isEmpty() ? page.cidRegistry() : cidRegistry,
                    cidOrdering.isEmpty() ? page.cidOrdering() : cidOrdering,
                    cidSupplement >= 0 ? cidSupplement : page.cidSupplement(),
                    hasVerticalMetrics || page.hasVerticalMetrics());
        }
    }

    private static void scanObject(
            MemorySegment obj,
            int pageIdx,
            Map<String, FontBuilder> fontMap,
            Set<Long> seenOnPage,
            int depth) {
        if (depth > 32) {
            throw new JPDFiumException(
                    "Form XObject nesting exceeds 32 levels; font audit is incomplete");
        }
        int type;
        try {
            type = (int) PageEditBindings.FPDFPageObj_GetType.invokeExact(obj);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            throw t instanceof JPDFiumException jpe ? jpe : new JPDFiumException(t);
        }
        if (type == FPDF_PAGEOBJ_TEXT) {
            MemorySegment font;
            try {
                font = (MemorySegment) PageEditBindings.FPDFTextObj_GetFont.invokeExact(obj);
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                throw t instanceof JPDFiumException jpe ? jpe : new JPDFiumException(t);
            }
            if (font.equals(MemorySegment.NULL)) return;
            long fontAddr = font.address();
            if (!seenOnPage.add(fontAddr)) return;
            String baseName = getFontBaseName(font);
            String key = baseName + "@" + fontAddr;
            FontBuilder fb = fontMap.get(key);
            if (fb == null) {
                fb = new FontBuilder();
                fb.baseName = baseName;
                fb.familyName = getFontFamilyName(font);
                fb.embedded = getFontIsEmbedded(font);
                fb.weight = getFontWeight(font);
                fb.flags = getFontFlags(font);
                fb.italicAngle = getFontItalicAngle(font);
                fb.fontDataSize = getFontDataSize(font);
                fb.ascent = getFontAscent(font);
                fb.descent = getFontDescent(font);
                fb.pages = new TreeSet<>();
                fontMap.put(key, fb);
            }
            fb.pages.add(pageIdx);
            return;
        }
        if (type != FPDF_PAGEOBJ_FORM) return;
        if (!PageEditBindings.formTraversalAvailable()) {
            throw new JPDFiumException("Form XObject traversal not supported in this PDFium build");
        }
        int children;
        try {
            children = (int) PageEditBindings.FPDFFormObj_CountObjects.invokeExact(obj);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            throw t instanceof JPDFiumException jpe ? jpe : new JPDFiumException(t);
        }
        for (int i = 0; i < children; i++) {
            MemorySegment child;
            try {
                child = PageEditBindings.formObject(obj, i);
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                throw new JPDFiumException("Failed to get form child object " + i, t);
            }
            if (!child.equals(MemorySegment.NULL)) {
                scanObject(child, pageIdx, fontMap, seenOnPage, depth + 1);
            }
        }
    }

    private static String getFontBaseName(MemorySegment font) {
        try (Arena arena = Arena.ofConfined()) {
            // First call: get required buffer size
            long needed = (long) PageEditBindings.FPDFFont_GetBaseFontName.invokeExact(
                    font, MemorySegment.NULL, 0L);
            if (needed <= 0) return "<unknown>";

            MemorySegment buf = arena.allocate(needed);
            long written = (long) PageEditBindings.FPDFFont_GetBaseFontName.invokeExact(font, buf, needed);
            if (written <= 0) return "<unknown>";
            long length = 0;
            while (length < written && buf.get(ValueLayout.JAVA_BYTE, length) != 0) length++;
            byte[] raw = buf.asSlice(0, length).toArray(ValueLayout.JAVA_BYTE);
            try {
                return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
            } catch (CharacterCodingException latin1) {
                return new String(raw, StandardCharsets.ISO_8859_1);
            }
        } catch (Throwable t) {
            return "<unknown>";
        }
    }

    private static String getFontFamilyName(MemorySegment font) {
        try (Arena arena = Arena.ofConfined()) {
            long needed = (long) PageEditBindings.FPDFFont_GetFamilyName.invokeExact(
                    font, MemorySegment.NULL, 0L);
            if (needed <= 0) return "";

            MemorySegment buf = arena.allocate(needed);
            long written = (long) PageEditBindings.FPDFFont_GetFamilyName.invokeExact(font, buf, needed);
            if (written <= 0) return "";
            return buf.getString(0);
        } catch (Throwable t) {
            return "";
        }
    }

    private static boolean getFontIsEmbedded(MemorySegment font) {
        try {
            return (int) PageEditBindings.FPDFFont_GetIsEmbedded.invokeExact(font) == 1;
        } catch (Throwable t) {
            return false;
        }
    }

    private static int getFontWeight(MemorySegment font) {
        try {
            return (int) PageEditBindings.FPDFFont_GetWeight.invokeExact(font);
        } catch (Throwable t) {
            return -1;
        }
    }

    private static int getFontFlags(MemorySegment font) {
        try {
            return (int) PageEditBindings.FPDFFont_GetFlags.invokeExact(font);
        } catch (Throwable t) {
            return -1;
        }
    }

    private static int getFontItalicAngle(MemorySegment font) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment anglePtr = arena.allocate(ValueLayout.JAVA_INT);
            int ok = (int) PageEditBindings.FPDFFont_GetItalicAngle.invokeExact(font, anglePtr);
            if (ok == 0) return 0;
            return anglePtr.get(ValueLayout.JAVA_INT, 0);
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * Ascent at font size 1000, i.e. glyph space (1000 units per em), matching the
     * {@code /Ascent} entry of a font descriptor. {@code NaN} when this PDFium build cannot
     * report it or the font has no ascent.
     */
    private static float getFontAscent(MemorySegment font) {
        if (PageEditBindings.FPDFFont_GetAscent == null) return Float.NaN;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment out = arena.allocate(ValueLayout.JAVA_FLOAT);
            int ok = (int) PageEditBindings.FPDFFont_GetAscent.invokeExact(font, 1000f, out);
            return ok == 0 ? Float.NaN : out.get(ValueLayout.JAVA_FLOAT, 0);
        } catch (Throwable t) {
            return Float.NaN;
        }
    }

    /** Descent at font size 1000 (negative, glyph space). {@code NaN} when unavailable. */
    private static float getFontDescent(MemorySegment font) {
        if (PageEditBindings.FPDFFont_GetDescent == null) return Float.NaN;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment out = arena.allocate(ValueLayout.JAVA_FLOAT);
            int ok = (int) PageEditBindings.FPDFFont_GetDescent.invokeExact(font, 1000f, out);
            return ok == 0 ? Float.NaN : out.get(ValueLayout.JAVA_FLOAT, 0);
        } catch (Throwable t) {
            return Float.NaN;
        }
    }

    private static long getFontDataSize(MemorySegment font) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment outBuflen = arena.allocate(ValueLayout.JAVA_LONG);
            int ok = (int) PageEditBindings.FPDFFont_GetFontData.invokeExact(
                    font, MemorySegment.NULL, 0L, outBuflen);
            if (ok == 0) return 0;
            return outBuflen.get(ValueLayout.JAVA_LONG, 0);
        } catch (Throwable t) {
            return 0;
        }
    }

    private static final class FontBuilder {
        String baseName;
        String familyName;
        boolean embedded;
        int weight;
        int flags;
        int italicAngle;
        long fontDataSize;
        float ascent = Float.NaN;
        float descent = Float.NaN;
        Set<Integer> pages;

        FontInfo build() {
            return new FontInfo(baseName, familyName, embedded, weight, flags,
                    italicAngle, fontDataSize, Collections.unmodifiableSet(pages),
                    ascent, descent, "", "", false, "", "", "", -1, false);
        }
    }
}
