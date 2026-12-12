package stirling.software.jpdfium.doc;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionRemoteGoTo;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Outline/bookmark + destination truth tests (jp20-outline) */
class OutlineTruthTest {

    @TempDir
    Path tmp;

    @BeforeAll
    static void init() {
        NativeLoader.ensureLoaded();
        assumeTrue(NativeRuntime.isFull(), "outline truth tests need real PDFium");
    }


    @Test
    void deep20ChainReadsAllLevels() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture("deep20.pdf"))) {
            List<Bookmark> roots = doc.bookmarks();
            assertEquals(2, roots.size());
            Bookmark current = roots.get(0);
            for (int level = 0; level < 20; level++) {
                assertEquals("L" + level, current.title(), "level " + level);
                assertEquals(level % 5, current.pageIndex(), "level " + level);
                assertEquals(ViewType.FIT, current.viewType(), "level " + level);
                assertEquals(19 - level < 0 ? 0 : 19 - level, current.count(), "level " + level);
                assertTrue(current.isOpen(), "level " + level);
                if (level < 19) {
                    assertEquals(1, current.children().size(), "level " + level);
                    current = current.children().getFirst();
                }
            }
            assertTrue(current.children().isEmpty());
            Bookmark rootB = roots.get(1);
            assertEquals("RootB", rootB.title());
            assertEquals(4, rootB.pageIndex());
        }
    }

    @Test
    void destinationViewTypesReadExactly() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture("dest-types.pdf"))) {
            Map<String, Bookmark> byTitle = flatten(doc.bookmarks()).stream()
                    .collect(Collectors.toMap(Bookmark::title, b -> b));
            assertDest(byTitle.get("XYZ"), 0, ViewType.XYZ, List.of(72f, 700f, 2.5f));
            assertDest(byTitle.get("Fit"), 1, ViewType.FIT, List.of());
            assertDest(byTitle.get("FitH"), 2, ViewType.FIT_H, List.of(750f));
            assertDest(byTitle.get("FitV"), 3, ViewType.FIT_V, List.of(100f));
            assertDest(byTitle.get("FitR"), 4, ViewType.FIT_R, List.of(10f, 20f, 300f, 400f));
            assertDest(byTitle.get("FitB"), 0, ViewType.FIT_B, List.of());
            assertDest(byTitle.get("FitBH"), 1, ViewType.FIT_BH, List.of(650f));
            assertDest(byTitle.get("FitBV"), 2, ViewType.FIT_BV, List.of(50f));
            assertDest(byTitle.get("XYZnulls"), 3, ViewType.XYZ, List.of(0f, 0f, 0f));
        }
    }

    @Test
    void namedDestReferencesInOutlineResolve() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture("namedests.pdf"))) {
            Map<String, Bookmark> byTitle = flatten(doc.bookmarks()).stream()
                    .collect(Collectors.toMap(Bookmark::title, b -> b));
            assertDest(byTitle.get("ND-dest-string"), 0, ViewType.XYZ, List.of(10f, 700f, 1.5f));
            assertDest(byTitle.get("ND-dest-name"), 1, ViewType.FIT_H, List.of(720f));
            assertDest(byTitle.get("ND-goto-string"), 2, ViewType.FIT_R, List.of(0f, 100f, 400f, 700f));
            assertDest(byTitle.get("ND-goto-explicit"), 3, ViewType.XYZ, List.of(9f, 9f, 9f));
            assertDest(byTitle.get("ND-dest-dictobj"), 4, ViewType.FIT, List.of());
        }
    }

    @Test
    void actionBasedEntriesRead() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture("actions.pdf"))) {
            Map<String, Bookmark> byTitle = flatten(doc.bookmarks()).stream()
                    .collect(Collectors.toMap(Bookmark::title, b -> b));

            Bookmark gotoItem = byTitle.get("ACT-goto");
            assertEquals(ActionType.GOTO, gotoItem.actionType());
            assertEquals(2, gotoItem.pageIndex());
            assertTrue(gotoItem.isInternal());

            Bookmark remote = byTitle.get("ACT-gotor");
            assertEquals(ActionType.REMOTE_GOTO, remote.actionType());
            assertEquals(-1, remote.pageIndex());
            assertEquals(Optional.of("other.pdf"), remote.filePath());

            Bookmark remoteNamed = byTitle.get("ACT-gotor-named");
            assertEquals(ActionType.REMOTE_GOTO, remoteNamed.actionType());
            assertEquals(Optional.of("other.pdf"), remoteNamed.filePath());

            Bookmark uri = byTitle.get("ACT-uri");
            assertEquals(ActionType.URI, uri.actionType());
            assertEquals(Optional.of("https://example.org/x?y=1"), uri.uri());
            assertTrue(uri.isUri());

            Bookmark launch = byTitle.get("ACT-launch");
            assertEquals(ActionType.LAUNCH, launch.actionType());
            assertEquals(Optional.of("reader.exe"), launch.filePath());

            Bookmark embedded = byTitle.get("ACT-gotoe");
            assertEquals(ActionType.EMBEDDED_GOTO, embedded.actionType());
            assertEquals(-1, embedded.pageIndex());
            assertEquals(Optional.of("other.pdf"), embedded.filePath());

            Bookmark both = byTitle.get("ACT-both-dest-and-uri");
            assertEquals(ActionType.URI, both.actionType());
            assertEquals(Optional.of("https://both.example/"), both.uri());

            Bookmark header = byTitle.get("ACT-header-only");
            assertEquals(ActionType.UNSUPPORTED, header.actionType());
            assertEquals(-1, header.pageIndex());
            assertEquals(1, header.count());
            assertEquals(4, header.children().getFirst().pageIndex());
        }
    }

    @Test
    void brokenDestinationsNeverThrowAndNeverLie() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture("broken.pdf"))) {
            assertEquals(4, doc.pageCount());
            Map<String, Bookmark> byTitle = flatten(doc.bookmarks()).stream()
                    .collect(Collectors.toMap(Bookmark::title, b -> b));
            assertEquals(9, byTitle.size());
            assertEquals(-1, byTitle.get("BRK-int-oob").pageIndex());
            assertEquals(-1, byTitle.get("BRK-int-neg").pageIndex());
            assertEquals(-1, byTitle.get("BRK-nonpage-ref").pageIndex());
            assertEquals(-1, byTitle.get("BRK-orphaned-page").pageIndex());
            assertEquals(-1, byTitle.get("BRK-named-missing").pageIndex());
            assertEquals(-1, byTitle.get("BRK-goto-missing-named").pageIndex());
            assertEquals(-1, byTitle.get("BRK-empty-dest-arr").pageIndex());
            assertEquals(1, byTitle.get("BRK-dest-int-in-unknown-type").pageIndex());
            assertEquals(1, byTitle.get("BRK-ok-control").pageIndex());
        }
    }

    @Test
    void countLiesDoNotAffectTraversal() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture("count-lies.pdf"))) {
            List<Bookmark> flat = flatten(doc.bookmarks());
            assertEquals(List.of(
                    "CL-closed-lie", "CL-closed-lie.0", "CL-closed-lie.1",
                    "CL-open-lie", "CL-open-lie.0", "CL-open-lie.1", "CL-open-lie.2",
                    "CL-zero-with-kids", "CL-zero-with-kids.0",
                    "CL-leaf-count-neg", "CL-leaf-count-pos"),
                    flat.stream().map(Bookmark::title).toList());
            Map<String, Bookmark> byTitle = flat.stream()
                    .collect(Collectors.toMap(Bookmark::title, b -> b));
            assertEquals(-5, byTitle.get("CL-closed-lie").count());
            assertFalse(byTitle.get("CL-closed-lie").isOpen());
            assertEquals(99, byTitle.get("CL-open-lie").count());
            assertTrue(byTitle.get("CL-open-lie").isOpen());
            assertEquals(0, byTitle.get("CL-zero-with-kids").count());
            assertTrue(byTitle.get("CL-zero-with-kids").isOpen());
            assertEquals(-3, byTitle.get("CL-leaf-count-neg").count());
            assertEquals(7, byTitle.get("CL-leaf-count-pos").count());
        }
    }

    @Test
    void openClosedStateReads() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture("openclosed.pdf"))) {
            Map<String, Bookmark> byTitle = flatten(doc.bookmarks()).stream()
                    .collect(Collectors.toMap(Bookmark::title, b -> b));
            assertEquals(2, byTitle.get("OC-open").count());
            assertTrue(byTitle.get("OC-open").isOpen());
            assertEquals(-2, byTitle.get("OC-closed").count());
            assertFalse(byTitle.get("OC-closed").isOpen());
            assertTrue(byTitle.get("OC-chain").isOpen());
            assertTrue(byTitle.get("OC-chain-mid").isOpen());
            assertEquals("OC-chain-leaf",
                    byTitle.get("OC-chain-mid").children().getFirst().title());
        }
    }

    @Test
    void unicodeTitlesRoundTripRead() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture("unicode.pdf"))) {
            List<String> titles = flatten(doc.bookmarks()).stream().map(Bookmark::title).toList();
            assertEquals(List.of(
                    "第十二章 概览",
                    "Emoji 🎉🔥 test",
                    "العربية عنوان",
                    "e\u0301 combining",
                    "Ñoño \u2014 dash ‘quotes’",
                    "",
                    "Tab and newline inside",
                    "日本語テスト・タイトル",
                    "Long " + "x".repeat(400),
                    "Ωμέγα αλφα"), titles);
        }
    }

    @Test
    void cyclicOutlineTerminates() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture("cycle.pdf"))) {
            List<Bookmark> flat = flatten(doc.bookmarks());
            assertEquals(List.of("CY-A", "CY-B", "CY-sibling"),
                    flat.stream().map(Bookmark::title).toList());
            assertEquals(List.of(0, 1, 2), flat.stream().map(Bookmark::pageIndex).toList());
            assertEquals(1, flat.get(0).children().size());
            assertTrue(flat.get(0).children().getFirst().children().isEmpty());
        }
    }

    @Test
    void namedDestinationListMappingAndFind() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture("namedests.pdf"))) {
            List<NamedDestination> list = PdfNamedDestinations.list(doc.rawHandleForRead());
            Map<String, NamedDestination> byName = list.stream()
                    .collect(Collectors.toMap(NamedDestination::name, d -> d));
            assertEquals(14, list.size());
            assertEquals(14, byName.size());

            NamedDestination ch1 = byName.get("ch1");
            assertEquals(0, ch1.pageIndex(), "name-tree entry wins over /Dests duplicate");
            assertEquals(ViewType.XYZ, ch1.viewType());
            assertEquals(10f, ch1.x());
            assertEquals(700f, ch1.y());
            assertEquals(1.5f, ch1.zoom());

            NamedDestination ch2 = byName.get("ch2");
            assertEquals(1, ch2.pageIndex());
            assertEquals(ViewType.FIT_H, ch2.viewType());
            assertEquals(0f, ch2.x());
            assertEquals(720f, ch2.y());
            assertEquals(List.of(720f), ch2.viewParams());

            NamedDestination ch3 = byName.get("ch3");
            assertEquals(2, ch3.pageIndex());
            assertEquals(ViewType.FIT_R, ch3.viewType());
            assertEquals(0f, ch3.x());
            assertEquals(100f, ch3.y());
            assertEquals(0f, ch3.zoom());
            assertEquals(List.of(0f, 100f, 400f, 700f), ch3.viewParams());

            assertEquals(650f, byName.get("fitbh").y());
            assertEquals(ViewType.FIT_BH, byName.get("fitbh").viewType());
            assertEquals(50f, byName.get("fitbv").x());
            assertEquals(33f, byName.get("my dest").x());
            assertEquals(3, byName.get("xyznulls").viewParams().size());

            assertEquals(-1, byName.get("int999").pageIndex());
            assertEquals(-1, byName.get("intneg").pageIndex());
            assertEquals(100f, byName.get("intneg").y());

            assertNotNull(PdfNamedDestinations.find(doc.rawHandleForRead(), "ch2"));
            NamedDestination unicode = PdfNamedDestinations.find(doc.rawHandleForRead(), "章二");
            assertNotNull(unicode);
            assertEquals(4, unicode.pageIndex());
            assertNull(PdfNamedDestinations.find(doc.rawHandleForRead(), "no-such-name"));
        }
    }


    @Test
    void createSaveReopenPreservesHierarchyDestsActionsAndState() throws Exception {
        Bookmark deep = chain(20);
        Bookmark xyz = new Bookmark("XYZspot", 4, List.of(), ActionType.GOTO,
                Optional.empty(), Optional.empty(), ViewType.XYZ, List.of(72f, 700f, 2.5f), 0);
        Bookmark fitH = new Bookmark("FitHspot", 2, List.of(), ActionType.GOTO,
                Optional.empty(), Optional.empty(), ViewType.FIT_H, List.of(750f), 0);
        Bookmark closedKid = new Bookmark("Closed kid", 1, List.of(), ActionType.GOTO,
                Optional.empty(), Optional.empty(), ViewType.FIT_R, List.of(1f, 2f, 3f, 4f), 0);
        Bookmark closedParent = new Bookmark("ClosedParent", 0, List.of(closedKid), ActionType.GOTO,
                Optional.empty(), Optional.empty(), ViewType.FIT, List.of(), -1);
        Bookmark remote = new Bookmark("Remote", 2, List.of(), ActionType.REMOTE_GOTO,
                Optional.empty(), Optional.of("other.pdf"), ViewType.FIT, List.of(), 0);
        Bookmark launch = new Bookmark("LaunchMe", -1, List.of(), ActionType.LAUNCH,
                Optional.empty(), Optional.of("reader.exe"), ViewType.UNKNOWN, List.of(), 0);
        Bookmark uri = new Bookmark("Web (section)", -1, List.of(), ActionType.URI,
                Optional.of("https://example.org/a(b)?x=1&y=2"), Optional.empty(), ViewType.UNKNOWN, List.of(), 0);
        Bookmark unicode = new Bookmark("第十二章 🎉", 3, List.of(), ActionType.GOTO,
                Optional.empty(), Optional.empty(), ViewType.UNKNOWN, List.of(), 0);
        List<Bookmark> tree = List.of(deep, xyz, fitH, closedParent, remote, launch, uri, unicode);

        Path out = tmp.resolve("written.pdf");
        try (PdfDocument doc = PdfDocument.open(blankPdfBytes(5))) {
            PdfBookmarkEditor.setBookmarks(doc, tree, out);
        }

        try (PDDocument pdf = Loader.loadPDF(Files.readAllBytes(out))) {
            PDDocumentOutline outline = pdf.getDocumentCatalog().getDocumentOutline();
            assertEquals(tree.size(), countTopLevel(outline));
            PDOutlineItem first = outline.getFirstChild();
            int depth = 0;
            PDOutlineItem node = first;
            while (node != null) {
                assertEquals("L" + depth, node.getTitle());
                PDOutlineItem child = node.getFirstChild();
                if (child == null) break;
                node = child;
                depth++;
            }
            assertEquals(19, depth);
            PDOutlineItem closed = findByTitle(outline.getFirstChild(), "ClosedParent");
            assertNotNull(closed);
            assertFalse(closed.isNodeOpen(), "closed parent must keep a negative /Count");
            PDOutlineItem remoteItem = findByTitle(outline.getFirstChild(), "Remote");
            assertNotNull(remoteItem);
            assertTrue(remoteItem.getAction() instanceof PDActionRemoteGoTo);
            assertEquals("other.pdf", ((PDActionRemoteGoTo) remoteItem.getAction()).getFile().getFile());
        }

        try (PdfDocument doc = PdfDocument.open(out)) {
            List<Bookmark> flat = flatten(doc.bookmarks());
            Map<String, Bookmark> byTitle = flat.stream()
                    .collect(Collectors.toMap(Bookmark::title, b -> b));
            assertEquals(28, flat.size(), "20 deep + 8 others");

            Bookmark current = doc.bookmarks().getFirst();
            for (int level = 0; level < 20; level++) {
                assertEquals("L" + level, current.title());
                assertEquals(level % 5, current.pageIndex());
                if (level < 19) current = current.children().getFirst();
            }

            assertDest(byTitle.get("XYZspot"), 4, ViewType.XYZ, List.of(72f, 700f, 2.5f));
            assertDest(byTitle.get("FitHspot"), 2, ViewType.FIT_H, List.of(750f));

            Bookmark cp = byTitle.get("ClosedParent");
            assertEquals(-1, cp.count());
            assertFalse(cp.isOpen());
            assertDest(cp.children().getFirst(), 1, ViewType.FIT_R, List.of(1f, 2f, 3f, 4f));

            Bookmark rm = byTitle.get("Remote");
            assertEquals(ActionType.REMOTE_GOTO, rm.actionType());
            assertEquals(Optional.of("other.pdf"), rm.filePath());
            assertEquals(-1, rm.pageIndex());

            Bookmark lm = byTitle.get("LaunchMe");
            assertEquals(ActionType.LAUNCH, lm.actionType());
            assertEquals(Optional.of("reader.exe"), lm.filePath());

            Bookmark web = byTitle.get("Web (section)");
            assertEquals(ActionType.URI, web.actionType());
            assertEquals(Optional.of("https://example.org/a(b)?x=1&y=2"), web.uri());

            assertEquals(3, byTitle.get("第十二章 🎉").pageIndex());
        }
    }

    @Test
    void builderDeepChainRoundTrips() throws Exception {
        PdfBookmarkEditor.BookmarkTree.Builder builder = PdfBookmarkEditor.BookmarkTree.builder();
        builder.add("L0", 0);
        for (int i = 1; i < 20; i++) {
            builder.addChild("L" + i, i % 5);
        }
        Path out = tmp.resolve("builder-deep.pdf");
        try (PdfDocument doc = PdfDocument.open(blankPdfBytes(5))) {
            PdfBookmarkEditor.setBookmarks(doc, builder.build(), out);
        }
        try (PdfDocument doc = PdfDocument.open(out)) {
            Bookmark current = doc.bookmarks().getFirst();
            for (int level = 0; level < 20; level++) {
                assertEquals("L" + level, current.title());
                assertEquals(level % 5, current.pageIndex());
                if (level < 19) {
                    assertEquals(1, current.children().size(), "level " + level);
                    current = current.children().getFirst();
                }
            }
            assertTrue(current.children().isEmpty());
        }
    }


    private static byte[] fixture(String name) throws Exception {
        try (InputStream in = OutlineTruthTest.class.getResourceAsStream("/pdfs/outline/" + name)) {
            assertNotNull(in, "missing fixture " + name);
            return in.readAllBytes();
        }
    }

    private static List<Bookmark> flatten(List<Bookmark> bookmarks) {
        List<Bookmark> out = new ArrayList<>();
        flattenInto(bookmarks, out);
        return out;
    }

    private static void flattenInto(List<Bookmark> bookmarks, List<Bookmark> out) {
        for (Bookmark b : bookmarks) {
            out.add(b);
            if (b.children() != null) flattenInto(b.children(), out);
        }
    }

    private static void assertDest(Bookmark bookmark, int page, ViewType view, List<Float> params) {
        assertNotNull(bookmark);
        assertEquals(ActionType.GOTO, bookmark.actionType(), bookmark.title());
        assertEquals(page, bookmark.pageIndex(), bookmark.title());
        assertEquals(view, bookmark.viewType(), bookmark.title());
        assertEquals(params, bookmark.destParams(), bookmark.title());
    }

    private static Bookmark chain(int depth) {
        Bookmark current = null;
        for (int i = depth - 1; i >= 0; i--) {
            List<Bookmark> kids = current == null ? List.of() : List.of(current);
            int count = current == null ? 0 : depth - 1 - i;
            current = new Bookmark("L" + i, i % 5, kids, ActionType.GOTO,
                    Optional.empty(), Optional.empty(), ViewType.FIT, List.of(), count);
        }
        return current;
    }

    private static byte[] blankPdfBytes(int pages) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            for (int i = 0; i < pages; i++) {
                doc.addPage(new PDPage(PDRectangle.LETTER));
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static int countTopLevel(PDDocumentOutline outline) throws Exception {
        int count = 0;
        PDOutlineItem item = outline.getFirstChild();
        while (item != null) {
            count++;
            item = item.getNextSibling();
        }
        return count;
    }

    private static PDOutlineItem findByTitle(PDOutlineItem item, String title) throws Exception {
        while (item != null) {
            if (title.equals(item.getTitle())) return item;
            PDOutlineItem found = findByTitle(item.getFirstChild(), title);
            if (found != null) return found;
            item = item.getNextSibling();
        }
        return null;
    }
}
