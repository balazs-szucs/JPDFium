package stirling.software.jpdfium;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentNameDictionary;
import org.apache.pdfbox.pdmodel.PDJavascriptNameTreeNode;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionJavaScript;
import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.doc.JsAction;
import stirling.software.jpdfium.doc.PdfJavaScriptInspector;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Pins the generation-stamped {@link PdfDocument#documentJavaScripts()} cache:
 * repeated enumeration must match an always-fresh direct native read without
 * re-reading the name tree, caller mutation must not poison the snapshot, and
 * content edits or handle refreshes must invalidate it. Cache reuse is
 * observed by instance identity, with no wall-clock assertions.
 */
class JavaScriptCacheTest {

    private static final Path MINIMAL_PDF = Path.of("src/test/resources/pdfs/general/minimal.pdf");
    private static final int SCRIPT_COUNT = 20;

    private static byte[] synthJsPdf(int count) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage());
            PDJavascriptNameTreeNode scripts = new PDJavascriptNameTreeNode();
            Map<String, PDActionJavaScript> names = new LinkedHashMap<>();
            for (int i = 0; i < count; i++) {
                String script = "app.alert('s" + i + "'); // " + "y".repeat(200) + i;
                names.put(String.format("script-%02d", i), new PDActionJavaScript(script));
            }
            scripts.setNames(names);
            PDDocumentNameDictionary nameDict = new PDDocumentNameDictionary(doc.getDocumentCatalog());
            nameDict.setJavascript(scripts);
            doc.getDocumentCatalog().setNames(nameDict);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static List<String> expectedNames(int count) {
        List<String> names = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            names.add(String.format("script-%02d", i));
        }
        return names;
    }

    @Test
    void repeatedEnumerationMatchesDirectNativeReadAndIsCached() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "document JavaScript requires real PDFium natives");
        try (PdfDocument doc = PdfDocument.open(synthJsPdf(SCRIPT_COUNT))) {
            List<JsAction> direct = PdfJavaScriptInspector.documentScripts(doc.rawHandleForRead());

            List<JsAction> first = doc.documentJavaScripts();
            assertEquals(direct, first, "cached read must match the direct native read");
            assertEquals(expectedNames(SCRIPT_COUNT),
                    first.stream().map(JsAction::name).toList());
            assertEquals("app.alert('s0'); // " + "y".repeat(200) + "0", first.get(0).script());
            assertEquals(JsAction.JsLocation.DOCUMENT, first.get(0).location());
            assertEquals("document-level", first.get(0).trigger());
            assertEquals(-1, first.get(0).pageIndex());
            assertEquals(-1, first.get(0).annotIndex());

            for (int i = 0; i < 50; i++) {
                assertSame(first, doc.documentJavaScripts(),
                        "repeat enumeration at the same generation must serve the cache");
                assertEquals(direct, doc.documentJavaScripts());
            }
            assertFalse(doc.isContentModified(), "reading scripts must not mark the document modified");
            assertEquals(0, doc.contentGeneration());
        }
    }

    @Test
    void callerMutationCannotPoisonCache() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "document JavaScript requires real PDFium natives");
        try (PdfDocument doc = PdfDocument.open(synthJsPdf(SCRIPT_COUNT))) {
            List<JsAction> first = doc.documentJavaScripts();
            JsAction extra = new JsAction("injected", "app.alert(1)",
                    JsAction.JsLocation.DOCUMENT, -1, -1, "document-level");
            assertThrows(UnsupportedOperationException.class, () -> first.add(extra));
            assertThrows(UnsupportedOperationException.class, first::clear);

            List<JsAction> again = doc.documentJavaScripts();
            assertSame(first, again);
            assertEquals(SCRIPT_COUNT, again.size());
            assertEquals(expectedNames(SCRIPT_COUNT),
                    again.stream().map(JsAction::name).toList());
        }
    }

    @Test
    void contentEditAndHandleRefreshInvalidateCache() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "document JavaScript requires real PDFium natives");
        try (PdfDocument doc = PdfDocument.open(synthJsPdf(SCRIPT_COUNT))) {
            List<JsAction> first = doc.documentJavaScripts();

            doc.markContentModified();
            List<JsAction> afterEdit = doc.documentJavaScripts();
            assertNotSame(first, afterEdit, "a content edit must drop the cached snapshot");
            assertEquals(first, afterEdit, "content must stay equal after a no-op edit marker");
            assertSame(afterEdit, doc.documentJavaScripts());

            doc.refreshRawHandle();
            List<JsAction> afterRefresh = doc.documentJavaScripts();
            assertNotSame(afterEdit, afterRefresh, "a raw handle refresh must drop the cached snapshot");
            assertEquals(first, afterRefresh);
            assertTrue(doc.isContentModified());
        }
    }

    @Test
    void emptyScriptListIsCachedAndMatchesDirectRead() {
        assumeTrue(NativeRuntime.isFull(), "document JavaScript requires real PDFium natives");
        try (PdfDocument doc = PdfDocument.open(MINIMAL_PDF)) {
            List<JsAction> direct = PdfJavaScriptInspector.documentScripts(doc.rawHandleForRead());
            assertTrue(direct.isEmpty(), "minimal.pdf must have no document JavaScript");

            List<JsAction> first = doc.documentJavaScripts();
            assertEquals(direct, first);
            assertSame(first, doc.documentJavaScripts());
            assertFalse(doc.isContentModified());
        }
    }

    @Test
    void closedDocumentRejectsDocumentJavaScripts() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "document JavaScript requires real PDFium natives");
        PdfDocument doc = PdfDocument.open(synthJsPdf(SCRIPT_COUNT));
        doc.documentJavaScripts();
        doc.close();
        assertThrows(IllegalStateException.class, doc::documentJavaScripts);
    }
}
