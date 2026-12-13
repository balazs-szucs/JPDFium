package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.foreign.MemorySegment;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import stirling.software.jpdfium.doc.DocInfo;
import stirling.software.jpdfium.doc.FillResult;
import stirling.software.jpdfium.doc.FormField;
import stirling.software.jpdfium.doc.FormFieldActionTrigger;
import stirling.software.jpdfium.doc.JavaScriptReport;
import stirling.software.jpdfium.doc.JsAction;
import stirling.software.jpdfium.doc.PdfFormFiller;
import stirling.software.jpdfium.doc.PdfFormReader;
import stirling.software.jpdfium.doc.PdfJavaScriptInspector;

/**
 * Synthetic /AA + /CO fixture (fd536_field_aa.pdf): price carries
 * K/F/V/C/Fo/Bl scripts, qty only /K, total only /C, plain none.
 * /CO declares [qty, total, price]. JPDFium must expose those triggers
 * and calculation order without ever executing the scripts, and must
 * warn that calculated values stay stale after a fill.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class FieldAdditionalActionsTest {

    private static Path fixture() throws Exception {
        var url = FieldAdditionalActionsTest.class.getResource("/pdfs/general/fd536_field_aa.pdf");
        assertNotNull(url, "fd536_field_aa.pdf test resource missing");
        return Path.of(url.toURI());
    }

    private static List<MemorySegment> openPages(PdfDocument doc, List<PdfPage> keepOpen) {
        List<MemorySegment> pages = new ArrayList<>();
        for (int i = 0; i < doc.pageCount(); i++) {
            PdfPage page = doc.page(i);
            keepOpen.add(page);
            pages.add(page.rawHandle());
        }
        return pages;
    }

    private static Map<String, FormField> fieldsByName(PdfDocument doc, List<MemorySegment> pages) {
        return PdfFormReader.readAll(doc.rawHandle(), pages).stream()
                .collect(Collectors.toMap(FormField::name, Function.identity(), (a, b) -> a));
    }

    @Test
    void readerExposesAdditionalActionTriggersAndCalculationOrder() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture())) {
            List<PdfPage> open = new ArrayList<>();
            try {
                Map<String, FormField> fields = fieldsByName(doc, openPages(doc, open));
                assertEquals(List.of(FormFieldActionTrigger.KEYSTROKE, FormFieldActionTrigger.FORMAT,
                                FormFieldActionTrigger.VALIDATE, FormFieldActionTrigger.CALCULATE,
                                FormFieldActionTrigger.FOCUS, FormFieldActionTrigger.BLUR),
                        fields.get("price").additionalActionTriggers(), "price triggers");
                assertEquals(List.of(FormFieldActionTrigger.KEYSTROKE),
                        fields.get("qty").additionalActionTriggers(), "qty triggers");
                assertEquals(List.of(FormFieldActionTrigger.CALCULATE),
                        fields.get("total").additionalActionTriggers(), "total triggers");
                assertEquals(List.of(), fields.get("plain").additionalActionTriggers(), "plain triggers");

                assertEquals(0, fields.get("qty").calculationOrderIndex(), "qty /CO slot");
                assertEquals(1, fields.get("total").calculationOrderIndex(), "total /CO slot");
                assertEquals(2, fields.get("price").calculationOrderIndex(), "price /CO slot");
                assertEquals(-1, fields.get("plain").calculationOrderIndex(), "plain not in /CO");

                assertTrue(fields.get("total").valueMayBeStale(), "total holds only stored /V");
                assertFalse(fields.get("plain").valueMayBeStale(), "plain has no /C script");
                assertTrue(fields.get("total").warnings().stream()
                        .anyMatch(w -> w.contains("/CO")), "total stale warning names /CO");
            } finally {
                open.forEach(PdfPage::close);
            }
        }
    }

    @Test
    void inspectorReturnsAllTriggerScriptsAndCalculationOrderWithoutExecuting() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture())) {
            List<PdfPage> open = new ArrayList<>();
            try {
                List<MemorySegment> pages = openPages(doc, open);
                JavaScriptReport report = PdfJavaScriptInspector.inspect(doc.rawHandle(), pages);

                assertTrue(report.documentScripts().isEmpty(), "no named document JS in fixture");
                assertEquals(8, report.annotationScripts().size(), "6 price + 1 qty + 1 total");
                Map<String, List<String>> markersByField = report.annotationScripts().stream()
                        .collect(Collectors.groupingBy(JsAction::name,
                                Collectors.mapping(JsAction::script, Collectors.toList())));
                assertTrue(markersByField.get("price").stream().anyMatch(s -> s.contains("AA_K_PRICE")));
                assertTrue(markersByField.get("price").stream().anyMatch(s -> s.contains("AA_FMT_PRICE")));
                assertTrue(markersByField.get("price").stream().anyMatch(s -> s.contains("AA_V_PRICE")));
                assertTrue(markersByField.get("price").stream().anyMatch(s -> s.contains("AA_C_PRICE")));
                assertTrue(markersByField.get("price").stream().anyMatch(s -> s.contains("AA_FO_PRICE")));
                assertTrue(markersByField.get("price").stream().anyMatch(s -> s.contains("AA_BL_PRICE")));
                assertEquals(List.of("AA_K_QTY"), markersByField.get("qty"));
                assertFalse(markersByField.containsKey("plain"), "plain carries no scripts");
                assertTrue(report.focusBlurInspected(), "/Fo and /Bl were inspected via EPDF model");

                assertTrue(report.calculationOrderKnown(), "/CO readable");
                assertEquals(List.of("qty", "total", "price"), report.calculationOrder(), "/CO order");

                // Inspection must not have run total's calculate script.
                Map<String, FormField> after = fieldsByName(doc, pages);
                assertEquals("999", after.get("total").value(), "inspecting must not execute /C");
            } finally {
                open.forEach(PdfPage::close);
            }
        }
    }

    @Test
    void fillerWarnsAboutBypassedScriptsAndStaleCalculatedValues() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture())) {
            FillResult result = PdfFormFiller.fill(doc).text("qty", "5").apply();
            assertTrue(result.filledFields().contains("qty"), result.summary());
            assertTrue(result.hasWarnings(), "fill must warn, got: " + result.summary());
            assertTrue(result.warnings().stream().anyMatch(w ->
                            w.contains("qty") && w.contains("K") && w.contains("not executed")),
                    "qty /K bypass warning: " + result.warnings());
            assertTrue(result.warnings().stream().anyMatch(w ->
                            w.contains("total") && w.contains("/CO") && w.contains("stale")),
                    "total stale /CO warning: " + result.warnings());
            assertTrue(result.warnings().stream().anyMatch(w ->
                            w.contains("price") && w.contains("/CO") && w.contains("stale")),
                    "price stale /CO warning: " + result.warnings());

            List<PdfPage> open = new ArrayList<>();
            try {
                Map<String, FormField> after = fieldsByName(doc, openPages(doc, open));
                // Fill semantics (focus/select-all/replace) are pre-existing
                // filler behaviour; here only the written "5" matters.
                assertTrue(after.get("qty").value().contains("5"),
                        "qty written by filler, got: " + after.get("qty").value());
                // total's /C script (event.value=20) must NOT have run.
                assertEquals("999", after.get("total").value(),
                        "/C calculate chain must not execute on fill");
            } finally {
                open.forEach(PdfPage::close);
            }
        }
    }

    @Test
    void docInfoCountsAdditionalActionJavaScript() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture())) {
            DocInfo info = DocInfo.analyze(doc);
            assertTrue(info.hasJavaScript(), "AA-only scripts must not read as script-free");
            assertEquals(8, info.javaScriptCount(), "doc JS (0) + AA scripts (8)");
        }
    }
}
