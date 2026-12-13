package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.panama.DocBindings;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Minimal PDF accessibility <em>signal</em> checker ("veraPDF-lite" triage):
 * reports the highest-value accessibility signals decidable from data this
 * library already exposes, and nothing more.
 *
 * <p>Signals, and the existing SOC-style outputs they are built from:
 * <ul>
 *   <li><b>tagged?</b> -- {@code FPDFCatalog_IsTagged} via {@link DocBindings}
 *       (the same probe {@link DocInfo#analyze} uses);</li>
 *   <li><b>structure tree / reading order from StructTree?</b> --
 *       {@link PdfPage#structureTree()} / {@link PdfStructureTree}
 *       ({@link StructElement} trees: type, title, alt, id, lang, children);</li>
 *   <li><b>Lang present?</b> -- any structure element carrying {@code /Lang}
 *       ({@link StructElement#lang()}). The document catalog {@code /Lang} is
 *       <em>not</em> exposed by any wrapper binding today, so it is reported
 *       as absent-by-default (see {@link Inputs#catalogLangPresent()});</li>
 *   <li><b>title present?</b> -- document metadata {@code Title}
 *       ({@link PdfDocument#metadata(String)}, {@link MetadataTag#TITLE});</li>
 *   <li><b>outline present?</b> -- {@link PdfDocument#bookmarks()} /
 *       {@link PdfBookmarks} (bookmark count);</li>
 *   <li><b>font embedding</b> -- {@link PdfFontAuditor#audit(PdfDocument)}
 *       non-embedded fonts;</li>
 *   <li><b>alt text missing</b> -- count of {@code Figure} structure elements
 *       with neither {@code /Alt} nor {@code /Title}.</li>
 * </ul>
 *
 * <p>Honest scope: this reports findings only. It never claims PDF/UA (or
 * PDF/A) compliance -- there is no RoleMap resolution, no catalog {@code /Lang}
 * read, no content-stream (marked-content / artefact) validation, and no
 * contrast checking. Use veraPDF for conformance claims; use this to triage.
 *
 * <p>Contrast note: {@code PdfRecolor} / {@code PdfColorAdjuster} can
 * <em>change</em> contrast, but no signal in the library measures text/background
 * contrast, so contrast is deliberately out of scope here.
 */
public final class PdfAccessibilityChecker {

    private PdfAccessibilityChecker() {}

    /** Checker rule identifiers. */
    public enum Rule {
        TAGGED_MISSING,
        STRUCTURE_TREE_MISSING,
        TITLE_MISSING,
        LANG_MISSING,
        OUTLINE_MISSING,
        FONT_NOT_EMBEDDED,
        ALT_TEXT_MISSING
    }

    /** One finding: the rule that fired and a human-readable message. */
    public record Finding(Rule rule, String message) {}

    /**
     * Checker inputs, decoupled from native calls so the pure core can be
     * tested with hand-built structure trees.
     *
     * @param tagged              document catalog tagged flag
     * @param titlePresent        document metadata {@code Title} is non-blank
     * @param catalogLangPresent  catalog {@code /Lang} is present. The
     *                            {@link PdfDocument} binding passes {@code false}
     *                            because no wrapper binding exposes catalog
     *                            {@code /Lang} today; element-level {@code /Lang}
     *                            is counted separately.
     * @param bookmarkCount       total bookmarks (outline entries), recursively
     * @param pageTrees           per-page top-level structure elements, in page order
     * @param nonEmbeddedFontNames base names of non-embedded fonts, in audit order
     * @param fontAuditSupported  false when the native build cannot audit fonts
     *                            (then font embedding is unknown, not a finding)
     */
    public record Inputs(
            boolean tagged,
            boolean titlePresent,
            boolean catalogLangPresent,
            int bookmarkCount,
            List<List<StructElement>> pageTrees,
            List<String> nonEmbeddedFontNames,
            boolean fontAuditSupported) {
        public Inputs {
            pageTrees = pageTrees != null ? pageTrees : List.of();
            nonEmbeddedFontNames = nonEmbeddedFontNames != null
                    ? List.copyOf(nonEmbeddedFontNames) : List.of();
        }
    }

    /** Checker result: observed signals plus findings, in rule order. */
    public record Report(
            boolean tagged,
            boolean titlePresent,
            boolean langPresent,
            boolean outlinePresent,
            int bookmarkCount,
            int structureElementCount,
            int pagesWithStructure,
            int pageCount,
            int figureCount,
            int altTextMissingCount,
            int nonEmbeddedFontCount,
            boolean fontAuditSupported,
            List<Finding> findings) {
        public Report {
            findings = findings != null ? Collections.unmodifiableList(findings) : List.of();
        }

        public boolean hasFindings() {
            return !findings.isEmpty();
        }

        public long count(Rule rule) {
            return findings.stream().filter(f -> f.rule() == rule).count();
        }

        /** True when a structure tree exists, i.e. a StructTree reading order is present. */
        public boolean hasStructureReadingOrder() {
            return structureElementCount > 0;
        }

        /**
         * Stable plain-text rendering (used by the CLI and the synth fixture).
         * Always carries the not-a-conformance-claim disclaimer.
         */
        public String toText() {
            StringBuilder sb = new StringBuilder(512);
            sb.append("Accessibility check (heuristic triage only; not a PDF/UA conformance claim)\n");
            sb.append("tagged: ").append(yesNo(tagged)).append('\n');
            sb.append("title-present: ").append(yesNo(titlePresent)).append('\n');
            sb.append("lang-present: ").append(yesNo(langPresent))
                    .append(" (structure-element /Lang; catalog /Lang not exposed)\n");
            sb.append("outline-present: ").append(yesNo(outlinePresent))
                    .append(" (bookmarks: ").append(bookmarkCount).append(")\n");
            sb.append("structure-tree: ").append(structureElementCount > 0 ? "present" : "absent")
                    .append(" (elements: ").append(structureElementCount)
                    .append(", pages-with-structure: ").append(pagesWithStructure)
                    .append('/').append(pageCount).append(")\n");
            sb.append("reading-order: ")
                    .append(hasStructureReadingOrder() ? "from-structure-tree" : "absent").append('\n');
            sb.append("fonts: audit-supported=").append(yesNo(fontAuditSupported))
                    .append(", non-embedded: ").append(nonEmbeddedFontCount).append('\n');
            sb.append("alt-text-missing: ").append(altTextMissingCount)
                    .append(" (of ").append(figureCount).append(" Figure elements)\n");
            sb.append("findings: ").append(findings.size()).append('\n');
            for (Finding f : findings) {
                sb.append("- [").append(f.rule()).append("] ").append(f.message()).append('\n');
            }
            return sb.toString();
        }

        private static String yesNo(boolean value) {
            return value ? "yes" : "no";
        }
    }

    /**
     * Pure core: check already-gathered signals. No native calls.
     */
    public static Report check(Inputs inputs) {
        List<List<StructElement>> pages = inputs.pageTrees();
        List<Finding> findings = new ArrayList<>();

        int elementCount = 0;
        int pagesWithStructure = 0;
        int figureCount = 0;
        int altMissing = 0;
        boolean elementLang = false;
        List<Finding> altFindings = new ArrayList<>();

        for (int page = 0; page < pages.size(); page++) {
            List<StructElement> tree = pages.get(page);
            if (tree == null || tree.isEmpty()) {
                continue;
            }
            pagesWithStructure++;
            for (StructElement element : tree) {
                Stats stats = walk(element, page);
                elementCount += stats.elements;
                figureCount += stats.figures;
                altMissing += stats.altMissing;
                elementLang |= stats.lang;
                altFindings.addAll(stats.findings);
            }
        }

        boolean langPresent = inputs.catalogLangPresent() || elementLang;
        boolean outlinePresent = inputs.bookmarkCount() > 0;

        if (!inputs.tagged()) {
            findings.add(new Finding(Rule.TAGGED_MISSING,
                    "document catalog is not flagged tagged (no MarkInfo/StructTreeRoot tagged flag)"));
        }
        if (elementCount == 0) {
            findings.add(new Finding(Rule.STRUCTURE_TREE_MISSING,
                    "no structure tree elements on any page (no StructTree reading order)"));
        }
        if (!inputs.titlePresent()) {
            findings.add(new Finding(Rule.TITLE_MISSING,
                    "document metadata Title is absent or blank"));
        }
        if (!langPresent) {
            findings.add(new Finding(Rule.LANG_MISSING,
                    "no /Lang on any structure element (catalog /Lang is not exposed by this checker)"));
        }
        if (!outlinePresent) {
            findings.add(new Finding(Rule.OUTLINE_MISSING,
                    "document outline (bookmarks) is absent or empty"));
        }
        if (inputs.fontAuditSupported()) {
            for (String name : inputs.nonEmbeddedFontNames()) {
                findings.add(new Finding(Rule.FONT_NOT_EMBEDDED,
                        "font is not embedded: " + name));
            }
        }
        findings.addAll(altFindings);

        int nonEmbedded = inputs.fontAuditSupported() ? inputs.nonEmbeddedFontNames().size() : 0;
        return new Report(
                inputs.tagged(),
                inputs.titlePresent(),
                langPresent,
                outlinePresent,
                inputs.bookmarkCount(),
                elementCount,
                pagesWithStructure,
                pages.size(),
                figureCount,
                altMissing,
                nonEmbedded,
                inputs.fontAuditSupported(),
                findings);
    }

    /**
     * Check an open document: tagged flag, metadata title, bookmarks,
     * per-page structure trees, and the font audit, all through existing
     * wrapper signals. Catalog {@code /Lang} is not exposed by the wrapper,
     * so it is passed as absent (element {@code /Lang} is still counted).
     */
    public static Report check(PdfDocument doc) {
        boolean tagged = false;
        try {
            tagged = (int) DocBindings.FPDFCatalog_IsTagged.invokeExact(doc.rawHandleForRead()) != 0;
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            tagged = false;
        }

        boolean titlePresent = doc.metadata(MetadataTag.TITLE.pdfKey())
                .map(v -> !v.isBlank()).orElse(false);
        int bookmarkCount = countBookmarks(doc.bookmarks());

        List<List<StructElement>> pageTrees = new ArrayList<>(doc.pageCount());
        for (int i = 0; i < doc.pageCount(); i++) {
            try (PdfPage page = doc.page(i)) {
                pageTrees.add(page.structureTree());
            }
        }

        boolean fontsSupported = false;
        List<String> nonEmbedded = List.of();
        if (PdfFontAuditor.isSupported()) {
            try {
                nonEmbedded = PdfFontAuditor.audit(doc).nonEmbeddedFonts().stream()
                        .map(PdfFontAuditor.FontInfo::baseName).toList();
                fontsSupported = true;
            } catch (RuntimeException e) {
                // Font audit unavailable/incomplete on this build: report
                // fonts as unknown rather than failing the whole check.
                fontsSupported = false;
                nonEmbedded = List.of();
            }
        }

        return check(new Inputs(tagged, titlePresent, false, bookmarkCount,
                pageTrees, nonEmbedded, fontsSupported));
    }

    private static int countBookmarks(List<Bookmark> bookmarks) {
        int count = 0;
        for (Bookmark bm : bookmarks) {
            count++;
            if (bm.hasChildren()) {
                count += countBookmarks(bm.children());
            }
        }
        return count;
    }

    private record Stats(int elements, int figures, int altMissing, boolean lang,
                         List<Finding> findings) {}

    private static Stats walk(StructElement element, int page) {
        int elements = 1;
        int figures = 0;
        int altMissing = 0;
        boolean lang = element.lang().isPresent() && !element.lang().get().isBlank();
        List<Finding> findings = new ArrayList<>();

        if ("Figure".equals(element.type())) {
            figures++;
            boolean alt = element.altText().isPresent() && !element.altText().get().isBlank();
            boolean title = element.title().isPresent() && !element.title().get().isBlank();
            if (!alt && !title) {
                altMissing++;
                findings.add(new Finding(Rule.ALT_TEXT_MISSING,
                        "page " + (page + 1) + ": Figure has neither /Alt nor /Title"));
            }
        }

        for (StructElement child : element.children()) {
            Stats childStats = walk(child, page);
            elements += childStats.elements;
            figures += childStats.figures;
            altMissing += childStats.altMissing;
            lang |= childStats.lang();
            findings.addAll(childStats.findings);
        }
        return new Stats(elements, figures, altMissing, lang, findings);
    }
}
