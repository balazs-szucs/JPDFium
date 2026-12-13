package stirling.software.jpdfium.text;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.SyntheticPdfFactory;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Search-cache tests: repeated finds on a page must be served from the
 * generation-stamped searchable text retained on the document, with hit
 * positions identical to the native find, and mutations must invalidate it.
 */
class PdfTextSearchCacheTest {

    /** Text-dense single page: 80 identical-shape lines separated by CRLF. */
    private static byte[] densePdf() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 9);
                cs.newLineAtOffset(36, 756);
                for (int i = 0; i < 80; i++) {
                    cs.showText("Line " + i + " the quick brown fox jumps over the lazy dog 0123456789 aa bb");
                    cs.newLineAtOffset(0, -9);
                }
                cs.endText();
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    /** Independent case-insensitive non-overlapping scan used as the oracle. */
    private static List<PdfTextSearcher.SearchMatch> expectedCi(String plain, String query, int pageIndex) {
        List<PdfTextSearcher.SearchMatch> out = new ArrayList<>();
        int qlen = query.length();
        for (int i = 0; i + qlen <= plain.length();) {
            if (plain.regionMatches(true, i, query, 0, qlen)) {
                out.add(new PdfTextSearcher.SearchMatch(pageIndex, i, qlen));
                i += qlen;
            } else {
                i++;
            }
        }
        return out;
    }

    @Test
    void repeatSearchesReuseCachedTextWithoutReextraction() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        try (PdfDocument doc = PdfDocument.open(densePdf())) {
            String plain;
            try (PdfPage page = doc.page(0)) {
                plain = page.extractText();
            }

            String[] queries = {"quick", "QUICK", "Line 12", "fox", "01234", "the", "lazy", "aa"};
            long before = SearchablePageText.nativeBuildCount();

            List<List<PdfTextSearcher.SearchMatch>> firstRound = new ArrayList<>();
            for (String q : queries) {
                List<PdfTextSearcher.SearchMatch> hits = PdfTextSearcher.searchPage(doc, 0, q);
                assertEquals(expectedCi(plain, q, 0), hits, "positions for query " + q);
                firstRound.add(hits);
            }

            // 100 further searches across the structured API and a fresh page
            // handle's find: identical hits, and the page is not re-extracted.
            try (PdfPage page = doc.page(0)) {
                for (int i = 0; i < 100; i++) {
                    int qi = i % queries.length;
                    assertEquals(firstRound.get(qi), PdfTextSearcher.searchPage(doc, 0, queries[qi]));
                    List<PdfTextSearcher.SearchMatch> viaJson =
                            PdfTextSearcher.parseMatchesJson(page.findTextJson(queries[qi]), 0);
                    assertEquals(firstRound.get(qi), viaJson);
                }
            }
            assertEquals(before + 1, SearchablePageText.nativeBuildCount(),
                    "repeat searches must scan the cached text, not re-extract the page");
        }
    }

    @Test
    void crossLineSpacePhrasesMatchNativeSpan() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        try (PdfDocument doc = PdfDocument.open(densePdf())) {
            // A pattern space spans the CRLF line break; the reported length
            // covers both break characters, exactly as the native find does.
            List<PdfTextSearcher.SearchMatch> hits = PdfTextSearcher.searchPage(doc, 0, "bb Line 1");
            assertEquals(new PdfTextSearcher.SearchMatch(0, 65, 10), hits.getFirst());
            assertEquals(hits, PdfTextSearcher.searchPage(doc, 0, "bb  Line 1"));
            assertEquals(hits, PdfTextSearcher.searchPage(doc, 0, "bb\r\nLine 1"));
            assertEquals(hits, PdfTextSearcher.searchPage(doc, 0, "bb \nLine 1"));

            assertTrue(PdfTextSearcher.searchPage(doc, 0, "bb\nLine 1").isEmpty());
            assertTrue(PdfTextSearcher.searchPage(doc, 0, "bb\rLine 1").isEmpty());
            assertTrue(PdfTextSearcher.searchPage(doc, 0, "bbLine").isEmpty());
        }
    }

    @Test
    void findTextJsonFormatCaseAndEmptyQuery() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        try (PdfDocument doc = PdfDocument.open(SyntheticPdfFactory.singlePageWithText("Hello World Hello"))) {
            try (PdfPage page = doc.page(0)) {
                long before = SearchablePageText.nativeBuildCount();
                assertEquals("[{\"start\":0,\"len\":5},{\"start\":12,\"len\":5}]", page.findTextJson("hello"));
                assertEquals("[{\"start\":0,\"len\":5},{\"start\":12,\"len\":5}]", page.findTextJson("HELLO"));
                assertEquals("[]", page.findTextJson("xyzzy_not_present"));
                assertEquals("[]", page.findTextJson(""));
                assertEquals(before + 1, SearchablePageText.nativeBuildCount());
            }
            assertTrue(PdfTextSearcher.searchPage(doc, 0, "").isEmpty());
        }
    }

    @Test
    void matchesAreNonOverlapping() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        try (PdfDocument doc = PdfDocument.open(SyntheticPdfFactory.singlePageWithText("aaaa bbbb ababa"))) {
            try (PdfPage page = doc.page(0)) {
                assertEquals("[{\"start\":0,\"len\":2},{\"start\":2,\"len\":2}]", page.findTextJson("aa"));
                assertEquals("[{\"start\":0,\"len\":3}]", page.findTextJson("aaa"));
                assertEquals("[{\"start\":10,\"len\":3}]", page.findTextJson("aba"));
            }
        }
    }

    @Test
    void mutationInvalidatesCachedSearchText() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        try (PdfDocument doc = PdfDocument.open(SyntheticPdfFactory.singlePageWithText("CacheAlpha Beta CacheAlpha"))) {
            assertEquals(2, PdfTextSearcher.searchPage(doc, 0, "CacheAlpha").size());

            try (PdfPage page = doc.page(0)) {
                int removed = page.redactWordsEx(new String[]{"CacheAlpha"}, 0xFF000000, 0f,
                        false, false, true, false);
                assertTrue(removed > 0, "expected CacheAlpha to be redacted, got " + removed);
            }

            long before = SearchablePageText.nativeBuildCount();
            assertTrue(PdfTextSearcher.searchPage(doc, 0, "CacheAlpha").isEmpty(),
                    "stale cached text survived a mutation");
            assertEquals(1, PdfTextSearcher.searchPage(doc, 0, "Beta").size());
            assertEquals(before + 1, SearchablePageText.nativeBuildCount(),
                    "post-mutation search must rebuild the searchable text exactly once");
        }
    }

    @Test
    void applyRedactionsInvalidatesCachedSearchText() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        try (PdfDocument doc = PdfDocument.open(SyntheticPdfFactory.singlePageWithText("MarkWord stays here"))) {
            assertEquals(1, PdfTextSearcher.searchPage(doc, 0, "MarkWord").size());

            try (PdfPage page = doc.page(0)) {
                page.markRedactWords(new String[]{"MarkWord"}, 0xFF000000, 0f, false, false, false);
                page.applyRedactions();
            }

            assertTrue(PdfTextSearcher.searchPage(doc, 0, "MarkWord").isEmpty(),
                    "stale cached text survived applyRedactions");
            assertEquals(1, PdfTextSearcher.searchPage(doc, 0, "stays").size());
        }
    }

    @Test
    void searchAcrossPagesCachesEachPageOnce() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        try (PdfDocument doc = PdfDocument.open(SyntheticPdfFactory.createDiverse(3))) {
            long before = SearchablePageText.nativeBuildCount();
            List<PdfTextSearcher.SearchMatch> first = PdfTextSearcher.search(doc, "Synthetic");
            assertEquals(3, first.size());
            assertEquals(before + 3, SearchablePageText.nativeBuildCount());

            assertEquals(first, PdfTextSearcher.search(doc, "SYNTHETIC"));
            assertEquals(first, PdfTextSearcher.search(doc, "synthetic"));
            assertEquals(before + 3, SearchablePageText.nativeBuildCount(),
                    "repeat whole-document searches must not re-extract any page");
        }
    }

    @Test
    void closedDocumentRefusesSearch() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        PdfDocument doc = PdfDocument.open(SyntheticPdfFactory.singlePageWithText("Closed probe"));
        assertEquals(1, PdfTextSearcher.searchPage(doc, 0, "Closed").size());
        doc.close();
        assertThrows(IllegalStateException.class, () -> PdfTextSearcher.searchPage(doc, 0, "Closed"));
    }

    @Test
    void buildMapsSupplementaryAndGapCharactersToNativeIndexes() {
        List<TextChar> chars = List.of(
                new TextChar(0, 'a', 0, 0, 5, 10, "F", 12),
                new TextChar(1, 0x1F600, 0, 0, 5, 10, "F", 12),
                new TextChar(3, 'b', 0, 0, 5, 10, "F", 12),
                new TextChar(4, 'c', 0, 0, 5, 10, "F", 12));
        SearchablePageText searchable = SearchablePageText.build(chars);

        // The emoji is one native character in two Java units; index 2 was
        // skipped by extraction and is a placeholder that blocks matches.
        assertEquals(List.of("1:1"), format(searchable.findPositions("😀")));
        assertEquals(List.of("0:2"), format(searchable.findPositions("a😀")));
        assertEquals(List.of("3:2"), format(searchable.findPositions("bc")));
        assertEquals(List.of("0:1"), format(searchable.findPositions("A")));
    }

    @Test
    void findPositionsSpansCrLfForPatternSpace() {
        List<TextChar> chars = new ArrayList<>();
        String raw = "ab\r\ncd";
        for (int i = 0; i < raw.length(); i++) {
            chars.add(new TextChar(i, raw.charAt(i), 0, 0, 5, 10, "F", 12));
        }
        SearchablePageText searchable = SearchablePageText.build(chars);

        assertEquals(List.of("0:6"), format(searchable.findPositions("ab cd")));
        assertEquals(List.of("0:6"), format(searchable.findPositions("ab  cd")));
        assertEquals(List.of("0:6"), format(searchable.findPositions("ab\r\ncd")));
        assertEquals(List.of("0:6"), format(searchable.findPositions("ab \ncd")));
        assertTrue(searchable.findPositions("ab\ncd").isEmpty());
        assertTrue(searchable.findPositions("abcd").isEmpty());
    }

    private static List<String> format(List<int[]> hits) {
        List<String> out = new ArrayList<>(hits.size());
        for (int[] hit : hits) {
            out.add(hit[0] + ":" + hit[1]);
        }
        return out;
    }
}
