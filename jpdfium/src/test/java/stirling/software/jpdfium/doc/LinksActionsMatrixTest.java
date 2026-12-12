package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class LinksActionsMatrixTest {

    private static final Path MATRIX = Path.of("src/test/resources/pdfs/links/links-matrix.pdf");
    private static final Path MINIMAL = Path.of("src/test/resources/pdfs/general/minimal.pdf");
    private static final Path CANARY_DIR = Path.of("/tmp/jp20-links-canary");
    private static final Path CANARY_SCRIPT = CANARY_DIR.resolve("launch-target.sh");
    private static final Path CANARY_MARKER = CANARY_DIR.resolve("LAUNCH_EXECUTED");
    private static final String LINK_JS =
            "app.alert('JP20_JS_CANARY'); // EXECUTED-MARKER jp20-js-canary-v1";
    private static final String DOC_JS =
            "app.alert('JP20_DOC_JS_CANARY'); // doc-level";

    @Test
    void matrixEffectiveResolution() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium natives");
        try (PdfDocument doc = PdfDocument.open(MATRIX); PdfPage page = doc.page(0)) {
            List<PdfLink> links = page.links();
            assertEquals(16, links.size(), links.toString());

            PdfLink uri = links.get(0);
            assertEquals(ActionType.URI, uri.actionType());
            assertEquals("https://example.com/uri?x=1&y=2", uri.uri().orElseThrow());
            assertEquals(-1, uri.pageIndex());
            assertEquals("I", uri.highlightMode().orElseThrow());
            assertEquals(2f, uri.borderWidth(), 0.001f);
            assertEquals(List.of(new Rect(100, 712, 240, 18)), uri.quadRects());
            assertEquals(0, uri.annotIndex());

            assertEquals(ActionType.GOTO, links.get(1).actionType());
            assertEquals(2, links.get(1).pageIndex());
            assertEquals(2, links.get(1).actionPageIndex());

            assertEquals(ActionType.GOTO, links.get(2).actionType());
            assertEquals(1, links.get(2).pageIndex());
            assertEquals(1, links.get(2).destPageIndex());
            assertEquals(-1, links.get(2).actionPageIndex());

            PdfLink bothGoto = links.get(3);
            assertEquals(ActionType.GOTO, bothGoto.actionType());
            assertEquals(1, bothGoto.pageIndex());
            assertEquals(1, bothGoto.destPageIndex());
            assertEquals(2, bothGoto.actionPageIndex());
            assertEquals("GoTo", bothGoto.actionSubtype().orElseThrow());

            PdfLink bothUri = links.get(4);
            assertEquals(ActionType.GOTO, bothUri.actionType(), bothUri.toString());
            assertEquals(1, bothUri.pageIndex());
            assertTrue(bothUri.uri().isEmpty(), bothUri.toString());
            assertEquals("URI", bothUri.actionSubtype().orElseThrow());

            PdfLink goToR = links.get(5);
            assertEquals(ActionType.REMOTE_GOTO, goToR.actionType());
            assertEquals("remote-other.pdf", goToR.filePath().orElseThrow());
            assertEquals(-1, goToR.pageIndex());

            PdfLink launch = links.get(6);
            assertEquals(ActionType.LAUNCH, launch.actionType());
            assertTrue(launch.filePath().orElseThrow().contains("jp20-links-canary"),
                    launch.filePath().toString());
            assertTrue(launch.filePath().orElseThrow().endsWith("launch-target.sh"));
            assertEquals(-1, launch.pageIndex());

            PdfLink namedNext = links.get(7);
            assertEquals(ActionType.NAMED, namedNext.actionType(), namedNext.toString());
            assertEquals("NextPage", namedNext.namedAction().orElseThrow());
            assertEquals("Named", namedNext.actionSubtype().orElseThrow());

            PdfLink js = links.get(8);
            assertEquals(ActionType.JAVASCRIPT, js.actionType(), js.toString());
            assertEquals(LINK_JS, js.javaScript().orElseThrow());
            assertTrue(js.isJavaScript());

            PdfLink goToE = links.get(9);
            assertEquals(ActionType.EMBEDDED_GOTO, goToE.actionType());
            assertEquals("embedded-target.pdf", goToE.filePath().orElseThrow());
            assertEquals(-1, goToE.pageIndex());

            assertEquals(ActionType.UNSUPPORTED, links.get(10).actionType());
            assertTrue(links.get(10).uri().isEmpty());

            PdfLink namedFirst = links.get(11);
            assertEquals(ActionType.NAMED, namedFirst.actionType());
            assertEquals("FirstPage", namedFirst.namedAction().orElseThrow());
            assertEquals(2, namedFirst.annotFlags());

            assertEquals(ActionType.SUBMIT_FORM, links.get(12).actionType(), links.get(12).toString());
            assertEquals("SubmitForm", links.get(12).actionSubtype().orElseThrow());

            assertEquals(ActionType.URI, links.get(13).actionType());
            assertEquals("https://example.com/chain", links.get(13).uri().orElseThrow());

            assertEquals(ActionType.GOTO, links.get(14).actionType());
            assertEquals(1, links.get(14).pageIndex(), links.get(14).toString());

            PdfLink twoQuads = links.get(15);
            assertEquals(ActionType.URI, twoQuads.actionType());
            assertEquals("https://example.com/two-quads", twoQuads.uri().orElseThrow());
            assertEquals("P", twoQuads.highlightMode().orElseThrow());
            assertEquals(1f, twoQuads.borderWidth(), 0.001f);
            assertEquals(List.of(new Rect(100, 285, 100, 15), new Rect(210, 275, 130, 15)),
                    twoQuads.quadRects());
            assertEquals(15, twoQuads.annotIndex());
        }
    }

    @Test
    void javaScriptInspectorReadsDocAndLinkScripts() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium natives");
        try (PdfDocument doc = PdfDocument.open(MATRIX)) {
            List<PdfPage> openPages = new ArrayList<>();
            List<MemorySegment> raws = new ArrayList<>();
            try {
                for (int p = 0; p < doc.pageCount(); p++) {
                    PdfPage page = doc.page(p);
                    openPages.add(page);
                    raws.add(page.rawHandle());
                }
                JavaScriptReport report = PdfJavaScriptInspector.inspect(doc.rawHandle(), raws);
                assertEquals(1, report.documentScripts().size(), report.toString());
                assertEquals("init", report.documentScripts().get(0).name());
                assertEquals(DOC_JS, report.documentScripts().get(0).script());

                List<JsAction> linkScripts = report.annotationScripts().stream()
                        .filter(a -> "LinkAction".equals(a.trigger())).toList();
                assertEquals(1, linkScripts.size(), report.annotationScripts().toString());
                assertEquals(LINK_JS, linkScripts.get(0).script());
                assertEquals(0, linkScripts.get(0).pageIndex());
                assertEquals(8, linkScripts.get(0).annotIndex());
            } finally {
                openPages.forEach(PdfPage::close);
            }
        }
    }

    @Test
    void launchAndJsCanariesNeverExecute() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium natives");
        assumeTrue(Files.isWritable(Path.of("/tmp")), "canary dir needs a writable /tmp");
        Files.createDirectories(CANARY_DIR);
        Files.writeString(CANARY_SCRIPT,
                "#!/bin/sh\ntouch /tmp/jp20-links-canary/LAUNCH_EXECUTED\n", StandardCharsets.UTF_8);
        Files.deleteIfExists(CANARY_MARKER);
        try {
            try (PdfDocument doc = PdfDocument.open(MATRIX); PdfPage page = doc.page(0)) {
                List<PdfLink> links = page.links();
                assertEquals(ActionType.LAUNCH, links.get(6).actionType());
                assertEquals(LINK_JS, links.get(8).javaScript().orElseThrow());
            }
            assertFalse(Files.exists(CANARY_MARKER),
                    "Launch canary executed: links() must report, never execute");
            assertTrue(Files.exists(CANARY_SCRIPT));
        } finally {
            Files.deleteIfExists(CANARY_MARKER);
            Files.deleteIfExists(CANARY_SCRIPT);
            Files.deleteIfExists(CANARY_DIR);
        }
    }

    @Test
    void addUriLinkRoundTrip(@TempDir Path dir) throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium natives");
        Path input = dir.resolve("in.pdf");
        Files.copy(MINIMAL, input);
        Path out = dir.resolve("out.pdf");
        Rect rect = new Rect(72, 720, 200, 20);
        try (PdfDocument doc = PdfDocument.open(input); PdfPage page = doc.page(0)) {
            int idx = PdfWebLinks.addLink(page.rawHandle(), rect, "https://example.com/added");
            assertTrue(idx >= 0, "addLink index=" + idx);
            doc.save(out);
        }
        assertQpdfValid(out);
        try (PdfDocument doc = PdfDocument.open(out); PdfPage page = doc.page(0)) {
            List<PdfLink> links = page.links();
            PdfLink added = links.stream()
                    .filter(l -> l.uri().filter("https://example.com/added"::equals).isPresent())
                    .findFirst().orElseThrow(() -> new AssertionError("added link lost: " + links));
            assertEquals(ActionType.URI, added.actionType());
            assertEquals(rect.x(), added.rect().x(), 0.01);
            assertEquals(rect.y(), added.rect().y(), 0.01);
            assertEquals(rect.width(), added.rect().width(), 0.01);
            assertEquals(rect.height(), added.rect().height(), 0.01);
        }
    }

    @Test
    void addLinkRejectsDangerousSchemes(@TempDir Path dir) throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium natives");
        Path input = dir.resolve("in.pdf");
        Files.copy(MINIMAL, input);
        try (PdfDocument doc = PdfDocument.open(input); PdfPage page = doc.page(0)) {
            Rect rect = new Rect(72, 720, 200, 20);
            assertThrows(IllegalArgumentException.class,
                    () -> PdfWebLinks.addLink(page.rawHandle(), rect, "javascript:alert(1)"));
            assertThrows(IllegalArgumentException.class,
                    () -> PdfWebLinks.addLink(page.rawHandle(), rect, "file:///tmp/jp20-links-canary/launch-target.sh"));
            assertThrows(IllegalArgumentException.class,
                    () -> PdfWebLinks.addLink(page.rawHandle(), rect, "data:text/html,hi"));
            assertEquals(0, page.links().size());
        }
    }

    private static void assertQpdfValid(Path pdf) throws IOException, InterruptedException {
        Process version;
        try {
            version = new ProcessBuilder("qpdf", "--version").redirectErrorStream(true).start();
        } catch (IOException e) {
            assumeTrue(false, "qpdf CLI not available, skipping qpdf validity check: " + e);
            return;
        }
        version.getInputStream().readAllBytes();
        assertEquals(0, version.waitFor());
        Process check = new ProcessBuilder("qpdf", "--check", pdf.toString())
                .redirectErrorStream(true).start();
        byte[] output = check.getInputStream().readAllBytes();
        assertEquals(0, check.waitFor(), "qpdf --check failed: " + new String(output, StandardCharsets.UTF_8));
    }
}
