package stirling.software.jpdfium;

import java.io.ByteArrayOutputStream;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentCatalog;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDDestinationNameTreeNode;
import org.apache.pdfbox.pdmodel.PDDocumentNameDictionary;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.doc.NamedDestination;
import stirling.software.jpdfium.doc.PdfNamedDestinations;
import stirling.software.jpdfium.panama.NativeRuntime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Named-destination resolution is cached per document state: the enumerated
 * list is built once and each distinct name is resolved through the native
 * by-name lookup once (hits and misses memoised), so repeats are map hits.
 * These tests pin both halves of that contract: memoised repeats return the
 * same instance with the same values the previous per-call native reads
 * produced, on well-formed and on damaged name trees alike, and every
 * document mutation/refresh/close drops the cache. No wall-clock asserts:
 * reuse is observed by instance identity.
 */
class NamedDestinationCacheTest {

    @BeforeAll
    static void requireNative() {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
    }

    private static final int PAGES = 10;
    private static final int DESTS = 5000;

    private static String name(int i) {
        return String.format("dest-%05d", i);
    }

    /** Ten pages and 5000 named destinations cycling pages with distinct XYZ params. */
    private static byte[] synth(int pages, int dests) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDType1Font body = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            List<PDPage> pageList = new ArrayList<>();
            for (int i = 0; i < pages; i++) {
                PDPage page = new PDPage(PDRectangle.A4);
                doc.addPage(page);
                pageList.add(page);
                try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                    content.beginText();
                    content.setFont(body, 12);
                    content.newLineAtOffset(72, 720);
                    content.showText("page " + i);
                    content.endText();
                }
            }
            Map<String, PDPageDestination> map = new LinkedHashMap<>();
            for (int i = 0; i < dests; i++) {
                PDPageXYZDestination dest = new PDPageXYZDestination();
                dest.setPage(pageList.get(i % pages));
                dest.setLeft(i % 97);
                dest.setTop(700 - (i % 89));
                dest.setZoom(1.0f + (i % 7));
                map.put(name(i), dest);
            }
            PDDestinationNameTreeNode tree = new PDDestinationNameTreeNode();
            tree.setNames(map);
            PDDocumentNameDictionary names = new PDDocumentNameDictionary(doc.getDocumentCatalog());
            names.setDests(tree);
            doc.getDocumentCatalog().setNames(names);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static List<PDPage> blankPages(PDDocument doc, int pages) throws Exception {
        PDType1Font body = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
        List<PDPage> pageList = new ArrayList<>();
        for (int i = 0; i < pages; i++) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            pageList.add(page);
            try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                content.beginText();
                content.setFont(body, 12);
                content.newLineAtOffset(72, 720);
                content.showText("p" + i);
                content.endText();
            }
        }
        return pageList;
    }

    private static PDPageXYZDestination xyz(List<PDPage> pages, int pageIndex, int left) {
        PDPageXYZDestination dest = new PDPageXYZDestination();
        dest.setPage(pages.get(pageIndex));
        dest.setLeft(left);
        dest.setTop(600);
        dest.setZoom(2.0f);
        return dest;
    }

    private static COSDictionary wrapNames(COSDictionary destsTree) {
        COSDictionary namesDict = new COSDictionary();
        namesDict.setItem(COSName.DESTS, destsTree);
        return namesDict;
    }

    /**
     * Hand-built controls: a sorted name-tree leaf holding an in-leaf
     * duplicate ("dup" twice, pages 1 then 3) plus a {@code /Dests}
     * dictionary entry that only exists there ("dict-only") and one that
     * shadows a tree entry ("tree-a", page 4 in the dictionary).
     */
    private static byte[] controls() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            List<PDPage> pages = blankPages(doc, 5);
            COSDictionary tree = new COSDictionary();
            COSArray names = new COSArray();
            Object[][] entries = {
                {"aaa", 0, 110}, {"dup", 1, 120}, {"dup", 3, 130}, {"tree-a", 1, 111}, {"zzz", 4, 140},
            };
            for (Object[] entry : entries) {
                names.add(new COSString((String) entry[0]));
                names.add(xyz(pages, (Integer) entry[1], (Integer) entry[2]).getCOSObject());
            }
            tree.setItem(COSName.NAMES, names);
            PDDocumentCatalog catalog = doc.getDocumentCatalog();
            catalog.getCOSObject().setItem(COSName.NAMES, wrapNames(tree));

            COSDictionary destsDict = new COSDictionary();
            destsDict.setItem(
                    COSName.getPDFName("dict-only"), xyz(pages, 4, 299).getCOSObject());
            destsDict.setItem(COSName.getPDFName("tree-a"), xyz(pages, 4, 288).getCOSObject());
            catalog.getCOSObject().setItem(COSName.DESTS, destsDict);

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    /** Unsorted leaf (zzz before aaa) with a non-ASCII key stored by PDFBox. */
    private static byte[] unsortedLeaf() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            List<PDPage> pages = blankPages(doc, 5);
            COSArray names = new COSArray();
            names.add(new COSString("zzz"));
            names.add(xyz(pages, 4, 40).getCOSObject());
            names.add(new COSString("aaa"));
            names.add(xyz(pages, 0, 10).getCOSObject());
            names.add(new COSString("café-π"));
            names.add(xyz(pages, 2, 25).getCOSObject());
            COSDictionary tree = new COSDictionary();
            tree.setItem(COSName.NAMES, names);
            doc.getDocumentCatalog().getCOSObject().setItem(COSName.NAMES, wrapNames(tree));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    /** Kids-only nested tree; with lying Limits [aa,aa] the directed by-name search misses bb/cc. */
    private static byte[] nestedTree(boolean lyingLimits) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            List<PDPage> pages = blankPages(doc, 5);
            COSArray names = new COSArray();
            names.add(new COSString("aa"));
            names.add(xyz(pages, 0, 10).getCOSObject());
            names.add(new COSString("bb"));
            names.add(xyz(pages, 1, 20).getCOSObject());
            names.add(new COSString("cc"));
            names.add(xyz(pages, 2, 30).getCOSObject());
            COSDictionary leaf = new COSDictionary();
            leaf.setItem(COSName.NAMES, names);
            COSArray limits = new COSArray();
            limits.add(new COSString("aa"));
            limits.add(new COSString(lyingLimits ? "aa" : "cc"));
            leaf.setItem(COSName.LIMITS, limits);
            COSDictionary root = new COSDictionary();
            COSArray kids = new COSArray();
            kids.add(leaf);
            root.setItem(COSName.KIDS, kids);
            doc.getDocumentCatalog().getCOSObject().setItem(COSName.NAMES, wrapNames(root));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    @Test
    void repeatedResolutionMatchesEnumeratedDestinationsAndIsMemoised() throws Exception {
        try (PdfDocument doc = PdfDocument.open(synth(PAGES, DESTS))) {
            List<NamedDestination> listed = doc.namedDestinations();
            assertEquals(DESTS, listed.size());
            assertSame(listed, doc.namedDestinations(), "enumeration is served from cache");

            Map<String, NamedDestination> expected = new HashMap<>();
            for (NamedDestination dest : listed) {
                expected.putIfAbsent(dest.name(), dest);
            }

            // First resolution of every distinct name, then a memoised repeat:
            // values identical every time, repeat is the same instance.
            for (int i = 0; i < DESTS; i++) {
                NamedDestination found = doc.findNamedDestination(name(i));
                assertNotNull(found, name(i));
                assertEquals(expected.get(name(i)), found, name(i));
                assertEquals(i % PAGES, found.pageIndex(), name(i));
                assertSame(found, doc.findNamedDestination(name(i)), name(i));
            }

            // The raw-segment API over a retained segment shares the index.
            MemorySegment raw = doc.rawHandleForRead();
            NamedDestination viaRaw = PdfNamedDestinations.find(raw, name(4242));
            assertEquals(expected.get(name(4242)), viaRaw);
            assertSame(viaRaw, PdfNamedDestinations.find(raw, name(4242)));
            assertSame(listed, PdfNamedDestinations.list(raw));
        }
    }

    @Test
    void missingNamesStayMissing() throws Exception {
        try (PdfDocument doc = PdfDocument.open(synth(PAGES, DESTS))) {
            assertNull(doc.findNamedDestination("dest-99999"));
            assertNull(doc.findNamedDestination("dest-99999"), "misses are memoised too");
            assertNull(doc.findNamedDestination("DEST-00000"), "names are case-sensitive");
            assertNull(doc.findNamedDestination(""));
            assertNull(doc.findNamedDestination(null));
            MemorySegment raw = doc.rawHandleForRead();
            assertNull(PdfNamedDestinations.find(raw, "no-such-destination"));
            assertNull(PdfNamedDestinations.find(raw, null));
        }
    }

    @Test
    void duplicateAndDictionaryPrecedenceMatchesNativeLookup() throws Exception {
        try (PdfDocument doc = PdfDocument.open(controls())) {
            List<NamedDestination> listed = doc.namedDestinations();
            assertEquals(
                    List.of("aaa", "dup", "dup", "tree-a", "zzz", "dict-only", "tree-a"),
                    listed.stream().map(NamedDestination::name).toList());

            NamedDestination dup = doc.findNamedDestination("dup");
            assertNotNull(dup);
            assertEquals(1, dup.pageIndex(), "in-leaf duplicate: first entry wins, as natively");
            assertEquals(120, dup.x(), 0.001f);

            NamedDestination treeA = doc.findNamedDestination("tree-a");
            assertNotNull(treeA);
            assertEquals(1, treeA.pageIndex(), "name tree wins over the /Dests dictionary");
            assertEquals(111, treeA.x(), 0.001f);

            NamedDestination dictOnly = doc.findNamedDestination("dict-only");
            assertNotNull(dictOnly);
            assertEquals(4, dictOnly.pageIndex());

            assertSame(dup, doc.findNamedDestination("dup"), "repeat is memoised");
        }
    }

    @Test
    void damagedTreesKeepNativeByNameSemantics() throws Exception {
        // Enumeration flattens the whole leaf, but the native by-name search
        // binary-searches it: on this unsorted leaf only zzz resolves.
        // Memoising the native result (not the list) keeps that intact.
        try (PdfDocument doc = PdfDocument.open(unsortedLeaf())) {
            assertEquals(3, doc.namedDestinations().size());
            NamedDestination zzz = doc.findNamedDestination("zzz");
            assertNotNull(zzz);
            assertEquals(4, zzz.pageIndex());
            assertNull(doc.findNamedDestination("aaa"));
            assertNull(doc.findNamedDestination("aaa"), "memoised miss stays a miss");
            assertNull(doc.findNamedDestination("café-π"));
        }

        // Lying /Limits: enumeration lists bb/cc, directed search misses them.
        try (PdfDocument doc = PdfDocument.open(nestedTree(true))) {
            assertEquals(3, doc.namedDestinations().size());
            assertEquals(0, doc.findNamedDestination("aa").pageIndex());
            assertNull(doc.findNamedDestination("bb"));
            assertNull(doc.findNamedDestination("cc"));
        }
        try (PdfDocument doc = PdfDocument.open(nestedTree(false))) {
            assertEquals(0, doc.findNamedDestination("aa").pageIndex());
            assertEquals(1, doc.findNamedDestination("bb").pageIndex());
            assertEquals(2, doc.findNamedDestination("cc").pageIndex());
        }
    }

    @Test
    void mutationRefreshAndCloseDropTheCache() throws Exception {
        PdfDocument doc = PdfDocument.open(controls());
        try {
            NamedDestination first = doc.findNamedDestination("tree-a");
            assertNotNull(first);
            assertSame(first, doc.findNamedDestination("tree-a"));
            List<NamedDestination> firstList = doc.namedDestinations();
            assertSame(firstList, doc.namedDestinations());

            // A typed content edit bumps the generation: same values, new cache.
            assertTrue(doc.addAttachment("note.txt", new byte[] {1, 2, 3}));
            NamedDestination afterEdit = doc.findNamedDestination("tree-a");
            assertEquals(first, afterEdit);
            assertNotSame(first, afterEdit);
            assertNotSame(firstList, doc.namedDestinations());
            assertEquals(firstList, doc.namedDestinations());

            // A handle refresh (native replacement) drops it again.
            List<NamedDestination> beforeRefresh = doc.namedDestinations();
            doc.refreshRawHandle();
            assertNotSame(beforeRefresh, doc.namedDestinations());
            assertEquals(beforeRefresh, doc.namedDestinations());
        } finally {
            doc.close();
        }
        assertThrows(IllegalStateException.class, () -> doc.findNamedDestination("tree-a"));
        assertThrows(IllegalStateException.class, doc::namedDestinations);
    }

    @Test
    void callerMutationCannotPoisonTheCachedList() throws Exception {
        try (PdfDocument doc = PdfDocument.open(controls())) {
            List<NamedDestination> listed = doc.namedDestinations();
            assertThrows(UnsupportedOperationException.class, () -> listed.remove(0));
            assertThrows(
                    UnsupportedOperationException.class,
                    () -> listed.add(new NamedDestination("x", 0, 0, 0, 0, listed.get(0).viewType())));
            assertSame(listed, doc.namedDestinations());
            assertEquals(7, doc.namedDestinations().size());
        }
    }

    @Test
    void freshRawHandlePerCallStillResolvesCorrectly() throws Exception {
        // Taking rawHandle() per call bumps the generation, which drops the
        // index: such callers re-read natively (correct, just uncached).
        try (PdfDocument doc = PdfDocument.open(controls())) {
            for (int round = 0; round < 3; round++) {
                NamedDestination found = PdfNamedDestinations.find(doc.rawHandle(), "tree-a");
                assertNotNull(found);
                assertEquals(1, found.pageIndex());
                assertEquals(7, PdfNamedDestinations.list(doc.rawHandle()).size());
            }
        }
    }
}
