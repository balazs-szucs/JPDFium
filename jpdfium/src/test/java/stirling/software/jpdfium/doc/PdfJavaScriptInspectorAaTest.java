package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.lang.foreign.MemorySegment;
import java.net.URL;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfJavaScriptInspectorAaTest {

    @BeforeAll
    static void requireFullNative() {
        assumeTrue(NativeRuntime.isFull(), "AA inspection requires real PDFium natives");
    }

    private static Path fixtureInput() throws Exception {
        URL url = PdfJavaScriptInspectorAaTest.class.getResource("/synth/aa-event-codes/input.pdf");
        assertNotNull(url, "aa fixture missing");
        return Path.of(url.toURI());
    }

    @Test
    void findsKeystrokeAndCalculateScriptsOnWidgetField() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixtureInput())) {
            List<MemorySegment> pages = new ArrayList<>();
            List<PdfPage> openPages = new ArrayList<>();
            try {
                for (int p = 0; p < doc.pageCount(); p++) {
                    PdfPage page = doc.page(p);
                    openPages.add(page);
                    pages.add(page.rawHandle());
                }
                JavaScriptReport report = PdfJavaScriptInspector.inspect(doc.rawHandle(), pages);
                List<JsAction> scripts = report.annotationScripts();
                assertEquals(2, scripts.size(), () -> "scripts: " + scripts);
                assertTrue(scripts.stream().anyMatch(
                        s -> "KeyStroke".equals(s.trigger()) && s.script().contains("keystrokeMarker")));
                assertTrue(scripts.stream().anyMatch(
                        s -> "Calculate".equals(s.trigger()) && s.script().contains("calculateMarker")));
                assertTrue(scripts.stream().allMatch(s -> s.location() == JsAction.JsLocation.ANNOTATION));
            } finally {
                openPages.forEach(PdfPage::close);
            }
        }
    }

    @Test
    void documentWithoutAaHasNoAnnotationScripts() throws Exception {
        Path minimal = Path.of("src/test/resources/pdfs/general/minimal.pdf");
        try (PdfDocument doc = PdfDocument.open(minimal)) {
            List<MemorySegment> pages = new ArrayList<>();
            List<PdfPage> openPages = new ArrayList<>();
            try {
                for (int p = 0; p < doc.pageCount(); p++) {
                    PdfPage page = doc.page(p);
                    openPages.add(page);
                    pages.add(page.rawHandle());
                }
                JavaScriptReport report = PdfJavaScriptInspector.inspect(doc.rawHandle(), pages);
                assertTrue(report.annotationScripts().isEmpty());
            } finally {
                openPages.forEach(PdfPage::close);
            }
        }
    }
}
