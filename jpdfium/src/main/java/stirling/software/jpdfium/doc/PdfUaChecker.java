package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Lightweight PDF/UA-1 structure checker ("checker-lite") over the tagged
 * structure tree exposed by {@link PdfStructureTree} / {@link PdfPage#structureTree()}.
 *
 * <p>This is deliberately not a veraPDF replacement. It covers the failure
 * classes that dominate generated-and-repaired documents and are decidable
 * from the structure tree plus the document tagged flag alone:
 *
 * <ul>
 *   <li><b>7.1/11</b>: no structure tree at all (untagged output);</li>
 *   <li><b>7.3/1</b>: a {@code Figure} with neither {@code /Alt} nor {@code /Title};</li>
 *   <li><b>7.5/1</b>: a {@code Table} containing no {@code TH} header cell;</li>
 *   <li><b>7.2 heading order</b>: heading levels that skip (H1 followed by H3);</li>
 *   <li><b>7.2/34</b>: no element in the tree determines a natural language.</li>
 * </ul>
 *
 * <p>Limitations, by design: raw structure types only (no RoleMap resolution,
 * which the wrapper does not expose), catalog {@code /Lang} is not read
 * (the wrapper exposes no catalog language accessor, so the language rule
 * looks at element {@code /Lang} entries), and content-stream rules
 * (7.1/3 artefacts, marked-content completeness) are out of scope.
 * Use veraPDF for conformance claims; use this to triage.
 */
public final class PdfUaChecker {

    private PdfUaChecker() {}

    /** One checker-lite finding, identified by its PDF/UA-1 rule label. */
    public record Finding(String rule, String message) {}

    /** Checker result: the findings, in document order. */
    public record Report(List<Finding> findings) {
        public Report {
            findings = findings != null ? Collections.unmodifiableList(findings) : List.of();
        }

        public boolean isClean() {
            return findings.isEmpty();
        }

        public long count(String rule) {
            return findings.stream().filter(f -> f.rule().equals(rule)).count();
        }

        public String summary() {
            if (findings.isEmpty()) {
                return "PDF/UA-lite: clean";
            }
            return "PDF/UA-lite: " + findings.size() + " finding(s): " + findings;
        }
    }

    /**
     * Check already-loaded structure trees (pure; no native calls).
     *
     * @param pageTrees per-page top-level structure elements, in page order
     * @param tagged    document tagged flag (see {@link DocInfo#isTagged()})
     */
    public static Report check(List<List<StructElement>> pageTrees, boolean tagged) {
        List<Finding> findings = new ArrayList<>();
        List<List<StructElement>> pages = pageTrees == null ? List.of() : pageTrees;

        boolean anyElement = pages.stream().anyMatch(p -> p != null && !p.isEmpty());
        if (!anyElement) {
            findings.add(new Finding("7.1/11",
                    "no structure tree: StructTreeRoot is absent or empty (document is not tagged)"));
            return new Report(findings);
        }
        if (!tagged) {
            findings.add(new Finding("7.1/11",
                    "document is not flagged tagged (MarkInfo/StructTreeRoot incomplete)"));
        }

        Walker walker = new Walker(findings);
        for (int page = 0; page < pages.size(); page++) {
            List<StructElement> tree = pages.get(page);
            if (tree == null) {
                continue;
            }
            for (StructElement element : tree) {
                walker.visit(element, page);
            }
        }
        walker.finish();
        return new Report(findings);
    }

    /**
     * Check an open document: tagged flag from {@link DocInfo}, trees from
     * {@link PdfPage#structureTree()}.
     */
    public static Report check(PdfDocument doc) {
        boolean tagged = DocInfo.analyze(doc).isTagged();
        List<List<StructElement>> pages = new ArrayList<>(doc.pageCount());
        for (int i = 0; i < doc.pageCount(); i++) {
            try (PdfPage page = doc.page(i)) {
                pages.add(page.structureTree());
            }
        }
        return check(pages, tagged);
    }

    private static final class Walker {
        private final List<Finding> findings;
        private int lastHeadingLevel;
        private boolean sawLanguage;
        private int elements;

        Walker(List<Finding> findings) {
            this.findings = findings;
        }

        void visit(StructElement element, int page) {
            elements++;
            if (element.lang().isPresent() && !element.lang().get().isBlank()) {
                sawLanguage = true;
            }
            String type = element.type() == null ? "" : element.type();

            if ("Figure".equals(type)) {
                boolean alt = element.altText().isPresent() && !element.altText().get().isBlank();
                boolean title = element.title().isPresent() && !element.title().get().isBlank();
                if (!alt && !title) {
                    findings.add(new Finding("7.3/1",
                            "page " + (page + 1) + ": Figure has neither /Alt nor /Title"));
                }
            }

            if ("Table".equals(type) && !hasHeaderCell(element)) {
                findings.add(new Finding("7.5/1",
                        "page " + (page + 1) + ": Table contains no TH header cell"));
            }

            Integer level = headingLevel(type);
            if (level != null) {
                if (lastHeadingLevel > 0 && level > lastHeadingLevel + 1) {
                    findings.add(new Finding("7.2/heading-order",
                            "page " + (page + 1) + ": heading skips from H" + lastHeadingLevel
                                    + " to H" + level));
                }
                lastHeadingLevel = level;
            }

            for (StructElement child : element.children()) {
                visit(child, page);
            }
        }

        void finish() {
            if (elements > 0 && !sawLanguage) {
                findings.add(new Finding("7.2/34",
                        "no structure element determines a natural language (/Lang)"));
            }
        }

        private static Integer headingLevel(String type) {
            if ("H".equals(type)) {
                return 1;
            }
            if (type.length() == 2 && type.charAt(0) == 'H') {
                char digit = type.charAt(1);
                if (digit >= '1' && digit <= '6') {
                    return digit - '0';
                }
            }
            return null;
        }

        private static boolean hasHeaderCell(StructElement element) {
            for (StructElement child : element.children()) {
                if ("TH".equals(child.type()) || hasHeaderCell(child)) {
                    return true;
                }
            }
            return false;
        }
    }
}
