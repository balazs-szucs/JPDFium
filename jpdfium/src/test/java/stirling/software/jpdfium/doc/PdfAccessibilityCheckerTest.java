package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

/**
 * Pure-core tests for {@link PdfAccessibilityChecker}: inputs are built by
 * hand, no native library is loaded. The {@link PdfDocument} binding and the
 * CLI are exercised by {@code PdfAccessibilityNativeSmokeTest} (smoke-gated,
 * real native) over the synth trio in {@code /synth/a11y-check/}.
 */
class PdfAccessibilityCheckerTest {

    private static StructElement el(String type, String lang, String alt, StructElement... children) {
        return new StructElement(type, Optional.empty(),
                alt == null ? Optional.empty() : Optional.of(alt),
                Optional.empty(),
                lang == null ? Optional.empty() : Optional.of(lang),
                List.of(children));
    }

    private static PdfAccessibilityChecker.Inputs inputs(boolean tagged, boolean title,
            int bookmarks, List<List<StructElement>> pages,
            List<String> nonEmbedded, boolean fontsSupported) {
        return new PdfAccessibilityChecker.Inputs(tagged, title, false, bookmarks,
                pages, nonEmbedded, fontsSupported);
    }

    @Test
    void untaggedEmptyDocumentReportsCoreSignals() {
        PdfAccessibilityChecker.Report report = PdfAccessibilityChecker.check(
                inputs(false, false, 0, List.of(List.of()), List.of(), true));
        assertEquals(1, report.count(PdfAccessibilityChecker.Rule.TAGGED_MISSING));
        assertEquals(1, report.count(PdfAccessibilityChecker.Rule.STRUCTURE_TREE_MISSING));
        assertEquals(1, report.count(PdfAccessibilityChecker.Rule.TITLE_MISSING));
        assertEquals(1, report.count(PdfAccessibilityChecker.Rule.LANG_MISSING));
        assertEquals(1, report.count(PdfAccessibilityChecker.Rule.OUTLINE_MISSING));
        assertFalse(report.hasStructureReadingOrder());
        assertFalse(report.langPresent());
        assertFalse(report.outlinePresent());
        assertTrue(report.hasFindings());
    }

    @Test
    void figureWithoutAltCountsAltMissing() {
        StructElement doc = el("Document", "en-US", null,
                el("Figure", null, null),
                el("Figure", null, "Chart of growth"));
        PdfAccessibilityChecker.Report report = PdfAccessibilityChecker.check(
                inputs(true, true, 1, List.of(List.of(doc)), List.of(), true));
        assertEquals(2, report.figureCount());
        assertEquals(1, report.altTextMissingCount());
        assertEquals(1, report.count(PdfAccessibilityChecker.Rule.ALT_TEXT_MISSING));
        assertTrue(report.langPresent());
        assertTrue(report.hasStructureReadingOrder());
    }

    @Test
    void figureWithTitleOnlyIsNotAltMissing() {
        StructElement figure = new StructElement("Figure", Optional.of("Chart"),
                Optional.empty(), Optional.empty(), Optional.of("en"), List.of());
        StructElement doc = el("Document", "en", null, figure);
        PdfAccessibilityChecker.Report report = PdfAccessibilityChecker.check(
                inputs(true, true, 1, List.of(List.of(doc)), List.of(), true));
        assertEquals(0, report.altTextMissingCount());
        assertEquals(0, report.count(PdfAccessibilityChecker.Rule.ALT_TEXT_MISSING));
    }

    @Test
    void nonEmbeddedFontsAreReportedPerFont() {
        PdfAccessibilityChecker.Report report = PdfAccessibilityChecker.check(
                inputs(true, true, 1, List.of(List.of(el("P", "en", null))),
                        List.of("Helvetica", "Courier"), true));
        assertEquals(2, report.nonEmbeddedFontCount());
        assertEquals(2, report.count(PdfAccessibilityChecker.Rule.FONT_NOT_EMBEDDED));
    }

    @Test
    void unsupportedFontAuditIsUnknownNotFinding() {
        PdfAccessibilityChecker.Report report = PdfAccessibilityChecker.check(
                inputs(true, true, 1, List.of(List.of(el("P", "en", null))),
                        List.of("Helvetica"), false));
        assertFalse(report.fontAuditSupported());
        assertEquals(0, report.nonEmbeddedFontCount());
        assertEquals(0, report.count(PdfAccessibilityChecker.Rule.FONT_NOT_EMBEDDED));
    }

    @Test
    void catalogLangCountsWhenElementLangAbsent() {
        PdfAccessibilityChecker.Report report = PdfAccessibilityChecker.check(
                new PdfAccessibilityChecker.Inputs(true, true, true, 1,
                        List.of(List.of(el("P", null, null))), List.of(), true));
        assertTrue(report.langPresent());
        assertEquals(0, report.count(PdfAccessibilityChecker.Rule.LANG_MISSING));
    }

    @Test
    void wellFormedSignalsAreClean() {
        StructElement doc = el("Document", "en-US", null,
                el("H1", null, null),
                el("Figure", null, "Chart of growth"),
                el("P", null, null));
        PdfAccessibilityChecker.Report report = PdfAccessibilityChecker.check(
                inputs(true, true, 3, List.of(List.of(doc)), List.of(), true));
        assertFalse(report.hasFindings(), report.toText());
        assertEquals(4, report.structureElementCount()); // Document + H1 + Figure + P
        assertEquals(1, report.pagesWithStructure());
        assertEquals(1, report.pageCount());
    }

    @Test
    void textRenderingCarriesDisclaimerAndSignals() {
        PdfAccessibilityChecker.Report report = PdfAccessibilityChecker.check(
                inputs(false, false, 0, List.of(List.of()), List.of("Helvetica"), true));
        String text = report.toText();
        assertTrue(text.contains("not a PDF/UA conformance claim"), text);
        assertTrue(text.contains("tagged: no"), text);
        assertTrue(text.contains("reading-order: absent"), text);
        assertTrue(text.contains("[FONT_NOT_EMBEDDED]"), text);
        assertTrue(text.contains("alt-text-missing: 0"), text);
    }
}
