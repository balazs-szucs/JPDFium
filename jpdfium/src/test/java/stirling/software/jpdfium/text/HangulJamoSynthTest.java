package stirling.software.jpdfium.text;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.doc.PdfPageEditor;
import stirling.software.jpdfium.panama.FontLib;
import stirling.software.jpdfium.panama.PageEditBindings;

import org.junit.jupiter.api.Test;
import org.tukaani.xz.XZInputStream;

import java.io.InputStream;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Hangul Jamo shaping clusters. Conjoining jamo L/V/T sequences are
 * canonically equivalent to precomposed syllables; extraction, search and
 * text-object creation must compose them (see
 * {@link HangulComposer}). Integration case uses the synth trio under
 * synth/jamo/.
 */
class HangulJamoSynthTest {

    private static final String DECOMPOSED_HAN = "한"; // U+1112 U+1161 U+11AB
    private static final String COMPOSED_HAN = "한";       // U+D55C

    private static byte[] synthPdf() throws Exception {
        try (InputStream in = HangulJamoSynthTest.class.getResourceAsStream("/synth/jamo/input.pdf")) {
            assertNotNull(in, "synth/jamo/input.pdf missing from test resources");
            return in.readAllBytes();
        }
    }

    private static String expectedText() throws Exception {
        try (InputStream in = HangulJamoSynthTest.class.getResourceAsStream("/synth/jamo/output.txt")) {
            assertNotNull(in, "synth/jamo/output.txt missing from test resources");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).stripTrailing().replace("\r\n", "\n");
        }
    }

    // ---------- unit: composition algorithm ----------

    @Test
    void composesLvAndLvtClusters() {
        assertEquals("가", HangulComposer.composeHangul("가"));
        assertEquals(COMPOSED_HAN, HangulComposer.composeHangul(DECOMPOSED_HAN));
        assertEquals("한글", HangulComposer.composeHangul("한글"));
        assertEquals("A" + COMPOSED_HAN + "B", HangulComposer.composeHangul("A" + DECOMPOSED_HAN + "B"));
    }

    @Test
    void composesLvSyllableWithFollowingTrailingJamo() {
        assertEquals("각", HangulComposer.composeHangul("각"));
        assertEquals("각", HangulComposer.composeHangul("각"));
    }

    @Test
    void orphanAndExtendedJamoPassThroughUnchanged() {
        String orphans = "ᅡᆫᄒ"; // V T L with no composable cluster
        assertSame(orphans, HangulComposer.composeHangul(orphans));
        String extended = "ꥠힰ"; // U+A960 U+D7B0: no canonical composition
        assertSame(extended, HangulComposer.composeHangul(extended));
        assertEquals("ᄀ가", HangulComposer.composeHangul("ᄀ가")); // first L orphan
        assertEquals("각ᆨ", HangulComposer.composeHangul("각ᆨ"));   // second T orphan
    }

    @Test
    void nonHangulTextIsReturnedAsIs() {
        String plain = "Hello wörld - e\u0301";
        assertSame(plain, HangulComposer.composeHangul(plain));
        assertEquals("", HangulComposer.composeHangul(""));
    }

    @Test
    void wordTextComposesButCharsStayRaw() {
        List<TextChar> chars = new ArrayList<>();
        int[] jamo = {0x1112, 0x1161, 0x11AB};
        for (int cp : jamo) chars.add(new TextChar(chars.size(), cp, 0, 0, 5, 10, "SynthKR", 12));
        TextWord word = new TextWord(chars, 0, 0, 15, 10);
        assertEquals(COMPOSED_HAN, word.text());
        assertEquals(0x1112, word.chars().get(0).unicode());
        assertEquals(3, word.chars().size());
    }

    // ---------- integration: synth trio ----------

    @Test
    void synthJamoPdfExtractsComposedSyllables() throws Exception {
        try (PdfDocument doc = PdfDocument.open(synthPdf())) {
            assertEquals(expectedText(), PdfTextExtractor.extractPage(doc, 0).plainText());
        }
    }

    @Test
    void synthJamoPdfExtractTextComposesEqually() throws Exception {
        try (PdfDocument doc = PdfDocument.open(synthPdf());
             PdfPage page = doc.page(0)) {
            String actual = page.extractText().replace("\r\n", "\n").stripTrailing();
            assertEquals(expectedText(), actual);
        }
    }

    @Test
    void rawCharsKeepDecomposedCodepoints() throws Exception {
        try (PdfDocument doc = PdfDocument.open(synthPdf())) {
            PageText pt = PdfTextExtractor.extractPage(doc, 0);
            assertEquals(0x1112, pt.chars().get(0).unicode());
            assertEquals(0x1161, pt.chars().get(1).unicode());
            assertEquals(0x11AB, pt.chars().get(2).unicode());
        }
    }

    // ---------- search: canonical equivalence both ways ----------

    @Test
    void composedAndDecomposedQueriesFindTheSameMatches() throws Exception {
        try (PdfDocument doc = PdfDocument.open(synthPdf())) {
            var composed = PdfTextSearcher.searchPage(doc, 0, COMPOSED_HAN);
            var decomposed = PdfTextSearcher.searchPage(doc, 0, DECOMPOSED_HAN);
            assertEquals(decomposed, composed);
            // Line 1 is the decomposed jamo sequence at page char 0, length 3.
            assertTrue(composed.contains(new PdfTextSearcher.SearchMatch(0, 0, 3)),
                    "composed query must find decomposed text: " + composed);

            var composedGa = PdfTextSearcher.searchPage(doc, 0, "가");
            var decomposedGa = PdfTextSearcher.searchPage(doc, 0, "가");
            assertEquals(decomposedGa, composedGa);
            assertTrue(!composedGa.isEmpty(), "가 must be found in both forms: " + composedGa);
        }
    }

    // ---------- write direction: decomposed input renders as syllables ----------

    @Test
    void setTextComposesDecomposedJamoForSyllableOnlyFont() throws Exception {
        assumeTrue(PageEditBindings.FPDFPageObj_CreateTextObj != null,
                "FPDFPageObj_CreateTextObj not available in this native build");
        byte[] fontData;
        try (InputStream in = HangulJamoSynthTest.class.getResourceAsStream(
                "/fonts/DroidSansFallbackFull.ttf.xz")) {
            assumeTrue(in != null, "bundled DroidSansFallbackFull missing");
            try (XZInputStream xz = new XZInputStream(in)) {
                fontData = xz.readAllBytes();
            }
        }
        // Premise: the bundled CJK fallback has syllable glyphs but no
        // conjoining-jamo glyphs, so decomposed input must be composed
        // before it reaches the font or it renders as missing glyphs.
        boolean[] covers = FontLib.coversText(fontData, new int[] {0xD55C, 0x1112});
        assumeTrue(covers[0] && !covers[1], "premise font coverage changed: " + java.util.Arrays.toString(covers));

        byte[] emptyBytes;
        try (PdfDocument empty = PdfDocument.createEmpty()) {
            emptyBytes = empty.saveBytes();
        }
        byte[] saved;
        try (PdfDocument doc = PdfDocument.open(emptyBytes)) {
            // CID font (as the native fission path loads embedded fonts):
            // a simple font would truncate syllable codepoints to one byte.
            MemorySegment font = PdfPageEditor.loadFont(doc.rawHandle(), fontData, 2, true);
            assumeTrue(font != null && !font.equals(MemorySegment.NULL), "FPDFText_LoadFont failed");
            try {
                MemorySegment rawPage = PdfPageEditor.newPage(doc.rawHandle(), 0, 612, 792);
                try {
                    MemorySegment obj = PdfPageEditor.createTextObject(doc.rawHandle(), font, 20f);
                    assertTrue(PdfPageEditor.setText(obj, DECOMPOSED_HAN + "글"));
                    PdfPageEditor.setFillColor(obj, 0, 0, 0, 255);
                    PdfPageEditor.transform(obj, 1, 0, 0, 1, 72, 720);
                    PdfPageEditor.insertObject(rawPage, obj);
                    assertTrue(PdfPageEditor.generateContent(rawPage));
                } finally {
                    try {
                        PageEditBindings.FPDF_ClosePage.invokeExact(rawPage);
                    } catch (Throwable t) {
                        throw new AssertionError("FPDF_ClosePage failed", t);
                    }
                }
            } finally {
                PdfPageEditor.closeFont(font);
            }
            saved = doc.saveBytes();
        }
        try (PdfDocument doc = PdfDocument.open(saved)) {
            PageText pt = PdfTextExtractor.extractPage(doc, 0);
            List<Integer> codepoints = pt.chars().stream().map(TextChar::unicode).toList();
            assertTrue(codepoints.contains(0xD55C), "setText must compose to syllable U+D55C: " + codepoints);
            assertTrue(codepoints.contains(0xAE00), "setText must compose to syllable U+AE00: " + codepoints);
            assertTrue(!codepoints.contains(0x1112), "raw jamo must not reach the font: " + codepoints);
            assertEquals("한글", pt.plainText());
        }
    }
}
