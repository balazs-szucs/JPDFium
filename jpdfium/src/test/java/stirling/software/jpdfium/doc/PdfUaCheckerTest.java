package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure-core tests for {@link PdfUaChecker}: trees are built by hand, no
 * native library is loaded. The {@code PdfDocument} binding is exercised
 * by the synth fixture (synth/ua-checker-lite) and native-backed suites.
 */
class PdfUaCheckerTest {

    private static StructElement el(String type, StructElement... children) {
        return new StructElement(type, Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.empty(), List.of(children));
    }

    private static StructElement figure(String alt) {
        return new StructElement("Figure", Optional.empty(),
                alt == null ? Optional.empty() : Optional.of(alt),
                Optional.empty(), Optional.of("en-US"), List.of());
    }

    private static StructElement langEl(String type) {
        return new StructElement(type, Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.of("en-US"), List.of());
    }

    private static List<PdfUaChecker.Finding> findingsFor(PdfUaChecker.Report report, String rule) {
        return report.findings().stream().filter(f -> f.rule().equals(rule)).toList();
    }

    @Test
    void missingTreeIs71_11() {
        PdfUaChecker.Report report = PdfUaChecker.check(List.of(List.of()), false);
        assertEquals(1, findingsFor(report, "7.1/11").size());
        assertFalse(report.isClean());
    }

    @Test
    void figureWithoutAltIs73_1() {
        PdfUaChecker.Report report = PdfUaChecker.check(List.of(List.of(figure(null))), true);
        assertEquals(1, findingsFor(report, "7.3/1").size());
    }

    @Test
    void figureWithAltIsCleanFor73_1() {
        PdfUaChecker.Report report = PdfUaChecker.check(List.of(List.of(figure("Chart of growth"))), true);
        assertTrue(findingsFor(report, "7.3/1").isEmpty(), report.summary());
    }

    @Test
    void tableWithoutHeaderCellIs75_1() {
        StructElement table = el("Table", el("TR", el("TD"), el("TD")));
        PdfUaChecker.Report report = PdfUaChecker.check(List.of(List.of(table)), true);
        assertEquals(1, findingsFor(report, "7.5/1").size());
    }

    @Test
    void tableWithHeaderCellPasses75_1() {
        StructElement table = el("Table", el("TR", el("TH"), el("TH")), el("TR", el("TD"), el("TD")));
        PdfUaChecker.Report report = PdfUaChecker.check(List.of(List.of(table)), true);
        assertTrue(findingsFor(report, "7.5/1").isEmpty(), report.summary());
    }

    @Test
    void headingSkipIsReported() {
        PdfUaChecker.Report report = PdfUaChecker.check(
                List.of(List.of(langEl("H1"), langEl("H3"))), true);
        assertEquals(1, findingsFor(report, "7.2/heading-order").size());
    }

    @Test
    void sequentialHeadingsPass() {
        PdfUaChecker.Report report = PdfUaChecker.check(
                List.of(List.of(langEl("H1"), langEl("H2"), langEl("H2"), langEl("H1"))), true);
        assertTrue(findingsFor(report, "7.2/heading-order").isEmpty(), report.summary());
    }

    @Test
    void treeWithoutAnyLanguageIs72_34() {
        PdfUaChecker.Report report = PdfUaChecker.check(List.of(List.of(el("P"))), true);
        assertEquals(1, findingsFor(report, "7.2/34").size());
    }

    @Test
    void wellFormedTreeIsClean() {
        StructElement doc = el("Document",
                langEl("H1"),
                figure("Chart of growth"),
                el("Table", el("TR", el("TH"), el("TH")), el("TR", el("TD"), el("TD"))),
                langEl("P"));
        PdfUaChecker.Report report = PdfUaChecker.check(List.of(List.of(doc)), true);
        assertTrue(report.isClean(), report.summary());
    }

    @Test
    void untaggedFlagIsReportedEvenWithTree() {
        PdfUaChecker.Report report = PdfUaChecker.check(List.of(List.of(langEl("P"))), false);
        assertEquals(1, findingsFor(report, "7.1/11").size());
    }
}
