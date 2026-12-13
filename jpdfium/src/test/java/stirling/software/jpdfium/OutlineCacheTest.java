package stirling.software.jpdfium;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.doc.Bookmark;
import stirling.software.jpdfium.doc.PdfBookmarks;
import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * {@link PdfDocument#bookmarks()} serves a cached immutable outline tree.
 * These tests pin repeat-enumeration equality against a direct native read,
 * caller-mutation defence, and invalidation on content/structure bumps.
 * No wall-clock assertions: cache reuse is observed by instance identity.
 */
class OutlineCacheTest {

    @BeforeAll
    static void init() {
        NativeLoader.ensureLoaded();
        assumeTrue(NativeRuntime.isFull(), "outline cache tests need real PDFium");
    }

    @Test
    void repeatedEnumerationMatchesDirectNativeRead() throws Exception {
        byte[] pdf = wideDeepPdf(10, 10, 9);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            List<Bookmark> direct = PdfBookmarks.list(doc.rawHandleForRead());
            List<Bookmark> first = doc.bookmarks();

            assertEquals(1010, count(first));
            assertEquals(10, first.size());
            assertEquals("R0", first.get(0).title());
            assertEquals("R0-M0-L0", first.get(0).children().get(0).children().get(0).title());
            assertEquals(flatten(direct), flatten(first));

            for (int i = 0; i < 50; i++) {
                assertEquals(first, doc.bookmarks(), "repeat enumeration " + i);
            }
            assertSame(first, doc.bookmarks(), "unchanged document must serve the cached tree");
        }
    }

    @Test
    void deepChainOutlineIsCachedIntact() throws Exception {
        byte[] pdf = chainPdf(90);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            List<Bookmark> first = doc.bookmarks();
            Bookmark current = first.getFirst();
            for (int level = 0; level < 90; level++) {
                assertEquals("L" + level, current.title(), "level " + level);
                if (level + 1 < 90) {
                    assertEquals(1, current.children().size(), "level " + level + " child");
                    current = current.children().getFirst();
                }
            }
            assertTrue(current.children().isEmpty());
            assertSame(first, doc.bookmarks());
            assertEquals(flatten(PdfBookmarks.list(doc.rawHandleForRead())), flatten(first));
        }
    }

    @Test
    void callerMutationCannotPoisonCache() throws Exception {
        byte[] pdf = wideDeepPdf(2, 2, 2);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            List<Bookmark> first = doc.bookmarks();
            Bookmark extra = new Bookmark("X", 0, List.of(),
                    stirling.software.jpdfium.doc.ActionType.GOTO,
                    java.util.Optional.empty(), java.util.Optional.empty());

            assertThrows(UnsupportedOperationException.class, () -> first.add(extra));
            assertThrows(UnsupportedOperationException.class, () -> first.remove(0));
            assertThrows(UnsupportedOperationException.class,
                    () -> first.get(0).children().add(extra));
            assertThrows(UnsupportedOperationException.class,
                    () -> first.get(0).children().get(0).children().add(extra));

            List<Bookmark> second = doc.bookmarks();
            assertSame(first, second);
            assertEquals(14, count(second));
            assertEquals("R0", second.get(0).title());
        }
    }

    @Test
    void contentEditAndHandleRefreshInvalidateCache() throws Exception {
        byte[] pdf = wideDeepPdf(2, 2, 2);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            List<Bookmark> first = doc.bookmarks();
            assertSame(first, doc.bookmarks());

            // Typed edit: bumps the content generation after mutating.
            doc.setMetadata("Title", "Changed");
            List<Bookmark> afterEdit = doc.bookmarks();
            assertNotSame(first, afterEdit, "content edit must drop the cached tree");
            assertEquals(first, afterEdit, "metadata edit does not change the outline");
            assertSame(afterEdit, doc.bookmarks());

            // Handle reload: bumps epoch and generation and clears the cache.
            doc.refreshRawHandle();
            List<Bookmark> afterRefresh = doc.bookmarks();
            assertNotSame(afterEdit, afterRefresh, "handle refresh must drop the cached tree");
            assertEquals(first, afterRefresh);
            assertSame(afterRefresh, doc.bookmarks());
        }
    }

    @Test
    void closedDocumentRejectsBookmarks() throws Exception {
        PdfDocument doc = PdfDocument.open(wideDeepPdf(1, 1, 1));
        assertEquals(3, count(doc.bookmarks()));
        doc.close();
        assertThrows(IllegalStateException.class, doc::bookmarks);
    }

    private static int count(List<Bookmark> bookmarks) {
        int n = 0;
        for (Bookmark bookmark : bookmarks) {
            n += 1 + count(bookmark.children());
        }
        return n;
    }

    private static List<String> flatten(List<Bookmark> bookmarks) {
        List<String> out = new ArrayList<>();
        flattenInto(out, bookmarks, 0);
        return out;
    }

    private static void flattenInto(List<String> out, List<Bookmark> bookmarks, int depth) {
        for (Bookmark bookmark : bookmarks) {
            out.add(depth + "|" + bookmark.title() + "|" + bookmark.pageIndex()
                    + "|" + bookmark.actionType() + "|" + bookmark.uri() + "|" + bookmark.filePath());
            flattenInto(out, bookmark.children(), depth + 1);
        }
    }

    /** {@code roots} x {@code mids} x {@code leavesPerMid} outline over 10 pages. */
    private static byte[] wideDeepPdf(int roots, int mids, int leavesPerMid) throws Exception {
        try (PDDocument document = new PDDocument()) {
            List<PDPage> pages = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                PDPage page = new PDPage(PDRectangle.LETTER);
                document.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                    content.beginText();
                    content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    content.newLineAtOffset(72, 700);
                    content.showText("page " + i);
                    content.endText();
                }
                pages.add(page);
            }
            PDDocumentOutline outline = new PDDocumentOutline();
            document.getDocumentCatalog().setDocumentOutline(outline);
            int leaf = 0;
            for (int r = 0; r < roots; r++) {
                PDOutlineItem root = item("R" + r, pages.get(r % 10));
                outline.addLast(root);
                for (int m = 0; m < mids; m++) {
                    PDOutlineItem mid = item("R" + r + "-M" + m, pages.get((r + m) % 10));
                    root.addLast(mid);
                    for (int l = 0; l < leavesPerMid; l++) {
                        mid.addLast(item("R" + r + "-M" + m + "-L" + (leaf++), pages.get(leaf % 10)));
                    }
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] chainPdf(int depth) throws Exception {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            document.addPage(page);
            PDDocumentOutline outline = new PDDocumentOutline();
            document.getDocumentCatalog().setDocumentOutline(outline);
            PDOutlineItem parent = null;
            for (int level = 0; level < depth; level++) {
                PDOutlineItem item = item("L" + level, page);
                if (parent == null) outline.addLast(item);
                else parent.addLast(item);
                parent = item;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        }
    }

    private static PDOutlineItem item(String title, PDPage page) {
        PDOutlineItem item = new PDOutlineItem();
        item.setTitle(title);
        PDPageFitDestination destination = new PDPageFitDestination();
        destination.setPage(page);
        item.setDestination(destination);
        return item;
    }
}
