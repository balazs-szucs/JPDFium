package stirling.software.jpdfium.doc;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSInteger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentCatalog;
import org.apache.pdfbox.pdmodel.PDDestinationNameTreeNode;
import org.apache.pdfbox.pdmodel.PDDocumentNameDictionary;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.io.ByteArrayOutputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Named destinations must survive unrelated JP edits and both save modes,
 * {@code find} must agree with {@code list} for every name the tree holds,
 * and page reordering must retarget destinations (and bookmarks) onto the
 * new page order instead of leaving them dangling at page -1.
 */
class PdfNamedDestinationsTest {

    @BeforeAll
    static void init() {
        NativeLoader.ensureLoaded();
        assumeTrue(NativeRuntime.isFull(), "named destination tests need real PDFium");
    }

    @Test
    void listAndFindAgreeForEveryStoredForm() throws Exception {
        try (PdfDocument doc = PdfDocument.open(destRichPdf())) {
            Map<String, NamedDestination> listed = byName(PdfNamedDestinations.list(doc.rawHandleForRead()));
            assertEquals(Set.of("chap1", "chap2", "last", "intpage", "dest with spaces",
                    "café-dest", "UPPER", "目的地"), listed.keySet());
            assertEquals(0, listed.get("chap1").pageIndex());
            assertEquals(ViewType.XYZ, listed.get("chap1").viewType());
            assertEquals(2.0f, listed.get("chap1").zoom());
            assertEquals(1, listed.get("intpage").pageIndex());

            for (var entry : listed.entrySet()) {
                NamedDestination found = PdfNamedDestinations.find(doc.rawHandleForRead(), entry.getKey());
                assertNotNull(found, "find must locate every name list() returns: " + entry.getKey());
                assertEquals(entry.getValue().pageIndex(), found.pageIndex(), entry.getKey());
                assertEquals(entry.getValue().viewType(), found.viewType(), entry.getKey());
            }
            assertNull(PdfNamedDestinations.find(doc.rawHandleForRead(), "no-such-dest"));
            assertNull(PdfNamedDestinations.find(doc.rawHandleForRead(), "café"));
        }
    }

    @Test
    void fullSaveWithoutEditsPreservesDestinations() throws Exception {
        byte[] saved;
        try (PdfDocument doc = PdfDocument.open(destRichPdf())) {
            saved = doc.saveBytes();
        }
        assertDestsIntactAndTitle(saved, "Orig Title");
    }

    @Test
    void metadataEditThenFullSavePreservesDestinations() throws Exception {
        byte[] saved;
        try (PdfDocument doc = PdfDocument.open(destRichPdf())) {
            doc.setMetadata("Title", "Changed Title");
            saved = doc.saveBytes();
        }
        assertDestsIntactAndTitle(saved, "Changed Title");
    }

    @Test
    void metadataEditThenIncrementalSavePreservesDestinations() throws Exception {
        byte[] saved;
        try (PdfDocument doc = PdfDocument.open(destRichPdf())) {
            doc.setMetadata("Title", "Changed Title");
            saved = doc.saveBytesIncremental();
        }
        assertDestsIntactAndTitle(saved, "Changed Title");
    }

    @Test
    void bookmarkEditPreservesDestinations() throws Exception {
        byte[] withBookmarks = PdfBookmarkEditor.setBookmarks(destRichPdf(),
                PdfBookmarkEditor.BookmarkTree.builder().add("Only", 1).build().bookmarks());
        assertDestsIntactAndTitle(withBookmarks, "Orig Title");
        try (PdfDocument doc = PdfDocument.open(withBookmarks)) {
            assertEquals(List.of("Only"), doc.bookmarks().stream().map(Bookmark::title).toList());
        }
    }

    @Test
    void reorderRetargetsDestinationsAndBookmarks() throws Exception {
        try (PdfDocument doc = PdfDocument.open(destRichPdf())) {
            PdfPageReorder.reverse(doc);

            Map<String, NamedDestination> listed = byName(PdfNamedDestinations.list(doc.rawHandleForRead()));
            assertTrue(listed.values().stream().allMatch(d -> d.pageIndex() >= 0),
                    "no destination may dangle after reorder: " + listed);
            // reverse of [0,1,2,3]: old -> new is 0->3, 1->2, 2->1, 3->0
            assertEquals(3, listed.get("chap1").pageIndex());
            assertEquals(ViewType.XYZ, listed.get("chap1").viewType());
            assertEquals(700.0f, listed.get("chap1").y());
            assertEquals(2.0f, listed.get("chap1").zoom());
            assertEquals(1, listed.get("chap2").pageIndex());
            assertEquals(0, listed.get("last").pageIndex());
            assertEquals(2, listed.get("intpage").pageIndex());
            assertEquals(1, listed.get("café-dest").pageIndex());
            assertEquals(3, listed.get("UPPER").pageIndex());

            assertEquals(List.of(3, 2, 1, 0),
                    doc.bookmarks().stream().map(Bookmark::pageIndex).toList(),
                    "bookmarks must follow their pages through the reorder");

            // And the retargeting must survive serialization to disk.
            byte[] saved = doc.saveBytes();
            try (PdfDocument reopened = PdfDocument.open(saved)) {
                Map<String, NamedDestination> again = byName(PdfNamedDestinations.list(reopened.rawHandleForRead()));
                assertEquals(listed.keySet(), again.keySet());
                for (var entry : listed.entrySet()) {
                    assertEquals(entry.getValue().pageIndex(), again.get(entry.getKey()).pageIndex(), entry.getKey());
                }
                assertEquals(List.of(3, 2, 1, 0),
                        reopened.bookmarks().stream().map(Bookmark::pageIndex).toList());
            }
            try (PDDocument boxed = Loader.loadPDF(saved)) {
                Map<String, PDPageDestination> tree = boxed.getDocumentCatalog().getNames().getDests().getNames();
                assertEquals(3, tree.get("chap1").retrievePageNumber(),
                        "chap1 (old page 0) must resolve to output page 3 structurally");
                assertEquals(0, tree.get("last").retrievePageNumber());
                assertEquals(1, tree.get("chap2").retrievePageNumber());
            }
        }
    }

    @Test
    void swapPagesRetargetsDestinations() throws Exception {
        try (PdfDocument doc = PdfDocument.open(destRichPdf())) {
            PdfPageReorder.swapPages(doc, 0, 3);
            Map<String, NamedDestination> listed = byName(PdfNamedDestinations.list(doc.rawHandleForRead()));
            assertEquals(3, listed.get("chap1").pageIndex());
            assertEquals(0, listed.get("last").pageIndex());
            assertEquals(2, listed.get("chap2").pageIndex(), "unmoved pages keep their index");
            assertEquals(1, listed.get("intpage").pageIndex());
        }
    }

    @Test
    void reorderWithoutDestinationsOrBookmarksStillWorks() throws Exception {
        byte[] plain = plainPdf(3);
        try (PdfDocument doc = PdfDocument.open(plain)) {
            PdfPageReorder.reverse(doc);
            assertEquals(3, doc.pageCount());
            assertTrue(PdfNamedDestinations.list(doc.rawHandleForRead()).isEmpty());
            try (PdfDocument reopened = PdfDocument.open(doc.saveBytes())) {
                assertEquals(3, reopened.pageCount());
            }
        }
    }

    @Test
    void remapDropsDanglingDestinations() {
        var dangling = new NamedDestination("gone", -1, 0, 0, 0, ViewType.FIT);
        var kept = new NamedDestination("kept", 2, 0, 0, 0, ViewType.FIT);
        assertEquals(List.of(new NamedDestination("kept", 1, 0, 0, 0, ViewType.FIT)),
                PdfPageReorder.remapDestinations(List.of(dangling, kept), List.of(3, 2, 1, 0)));
    }

    private static void assertDestsIntactAndTitle(byte[] pdf, String title) {
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertEquals(title, doc.metadata("Title").orElse(null));
            Map<String, NamedDestination> listed = byName(PdfNamedDestinations.list(doc.rawHandleForRead()));
            assertEquals(Set.of("chap1", "chap2", "last", "intpage", "dest with spaces",
                    "café-dest", "UPPER", "目的地"), listed.keySet());
            assertEquals(0, listed.get("chap1").pageIndex());
            assertEquals(ViewType.XYZ, listed.get("chap1").viewType());
            assertEquals(10.0f, listed.get("chap1").x());
            assertEquals(700.0f, listed.get("chap1").y());
            assertEquals(2.0f, listed.get("chap1").zoom());
            assertEquals(2, listed.get("chap2").pageIndex());
            assertEquals(3, listed.get("last").pageIndex());
            assertEquals(1, listed.get("intpage").pageIndex());
            assertEquals(2, listed.get("café-dest").pageIndex());
            assertNotNull(PdfNamedDestinations.find(doc.rawHandleForRead(), "café-dest"));
            assertNotNull(PdfNamedDestinations.find(doc.rawHandleForRead(), "目的地"));
        }
    }

    private static Map<String, NamedDestination> byName(List<NamedDestination> dests) {
        return dests.stream().collect(Collectors.toMap(NamedDestination::name, d -> d, (a, b) -> a, LinkedHashMap::new));
    }

    /**
     * Four pages carrying every stored form: a modern {@code /Names /Dests}
     * tree (XYZ and Fit destinations, ASCII, spaced, Latin-1 and CJK names),
     * a direct catalog {@code /Dests} entry with an integer page number, and
     * a plain outline BM0..BM3.
     */
    private static byte[] destRichPdf() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            doc.setDocumentInformation(new org.apache.pdfbox.pdmodel.PDDocumentInformation() {
                { setTitle("Orig Title"); }
            });
            List<PDPage> pages = new java.util.ArrayList<>();
            for (int i = 0; i < 4; i++) {
                PDPage page = new PDPage(PDRectangle.A4);
                doc.addPage(page);
                pages.add(page);
                try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                    content.beginText();
                    content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 20);
                    content.newLineAtOffset(72, 720);
                    content.showText("Page " + (i + 1));
                    content.endText();
                }
            }
            PDDocumentCatalog catalog = doc.getDocumentCatalog();

            PDDocumentOutline outline = new PDDocumentOutline();
            catalog.setDocumentOutline(outline);
            for (int i = 0; i < 4; i++) {
                PDOutlineItem item = new PDOutlineItem();
                item.setTitle("BM" + i);
                PDPageFitDestination dest = new PDPageFitDestination();
                dest.setPage(pages.get(i));
                item.setDestination(dest);
                outline.addLast(item);
            }

            PDPageXYZDestination xyz = new PDPageXYZDestination();
            xyz.setPage(pages.get(0));
            xyz.setLeft(10);
            xyz.setTop(700);
            xyz.setZoom(2.0f);
            Map<String, PDPageDestination> names = new LinkedHashMap<>();
            names.put("chap1", xyz);
            names.put("chap2", fit(pages.get(2)));
            names.put("last", fit(pages.get(3)));
            names.put("dest with spaces", fit(pages.get(1)));
            names.put("café-dest", fit(pages.get(2)));
            names.put("UPPER", fit(pages.get(0)));
            names.put("目的地", fit(pages.get(1)));
            PDDestinationNameTreeNode tree = new PDDestinationNameTreeNode();
            tree.setNames(names);
            PDDocumentNameDictionary nameDict = new PDDocumentNameDictionary(catalog);
            nameDict.setDests(tree);
            catalog.setNames(nameDict);

            COSDictionary direct = new COSDictionary();
            COSArray intPage = new COSArray();
            intPage.add(COSInteger.get(1));
            intPage.add(COSName.getPDFName("Fit"));
            direct.setItem(COSName.getPDFName("intpage"), intPage);
            catalog.getCOSObject().setItem(COSName.DESTS, direct);

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static PDPageFitDestination fit(PDPage page) {
        PDPageFitDestination dest = new PDPageFitDestination();
        dest.setPage(page);
        return dest;
    }

    private static byte[] plainPdf(int pages) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            for (int i = 0; i < pages; i++) {
                PDPage page = new PDPage(PDRectangle.A4);
                doc.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                    content.beginText();
                    content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 20);
                    content.newLineAtOffset(72, 720);
                    content.showText("Plain " + (i + 1));
                    content.endText();
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }
}
