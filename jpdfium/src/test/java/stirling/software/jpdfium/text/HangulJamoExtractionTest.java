package stirling.software.jpdfium.text;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Decomposed Hangul jamo sequences extracted from a PDF must surface as
 * composed syllables in the text APIs, while glyph-level {@link TextChar}
 * records keep their original per-glyph codepoints.
 *
 * <p>The pure-Java tests need no native library. The synthesized-PDF test
 * runs only under the integration task ({@code jpdfium.integration=true}),
 * like the other real-PDFium tests.
 */
class HangulJamoExtractionTest {

    // "한글" as decomposed jamo: 한 + 글
    private static final int[] DECOMPOSED_HANGEUL = {0x1112, 0x1161, 0x11AB, 0x1100, 0x1173, 0x11AF};
    private static final String COMPOSED_HANGEUL = "\uD55C\uAE00";

    private static TextChar ch(int index, int unicode) {
        return new TextChar(index, unicode, index * 5f, 0, 5, 10, "Helvetica", 12);
    }

    private static TextWord word(int... unicodes) {
        List<TextChar> chars = new ArrayList<>(unicodes.length);
        for (int i = 0; i < unicodes.length; i++) chars.add(ch(i, unicodes[i]));
        return new TextWord(chars, 0, 0, unicodes.length * 5f, 10);
    }

    // --- pure Java: TextWord / composer -------------------------------------

    @Test
    void wordTextComposesDecomposedJamoSyllables() {
        assertEquals(COMPOSED_HANGEUL, word(DECOMPOSED_HANGEUL).text());
    }

    @Test
    void wordTextComposesLvSyllableAndTrailingJamo() {
        assertEquals("\uADF8", word(0x1100, 0x1173).text());       // ᄀ + ㅡ -> 그
        assertEquals("\uAC04", word(0xAC00, 0x11AB).text());       // 가 + ᆫ -> 간
    }

    @Test
    void loneJamoPassThroughUnchanged() {
        assertEquals("\u1100", word(0x1100).text());
        assertEquals("\u1161", word(0x1161).text());
        assertEquals("\u11AB", word(0x11AB).text());
        assertEquals("\u1100a", word(0x1100, 'a').text());
    }

    @Test
    void alreadyComposedAndNonHangulTextUnchanged() {
        assertEquals(COMPOSED_HANGEUL, word(0xD55C, 0xAE00).text());
        // No Hangul jamo present: extraction stays byte-identical,
        // including a canonical combining sequence in Latin text.
        assertEquals("cafe\u0301", word('c', 'a', 'f', 'e', 0x0301).text());
        assertEquals("\uD83D\uDE00", word(0x1F600).text());
    }

    @Test
    void composerGatesAndDecompose() {
        assertNull(HangulJamoComposer.compose(null));
        assertNull(HangulJamoComposer.decompose(null));
        String ascii = "plain text";
        assertSame(ascii, HangulJamoComposer.compose(ascii));
        assertSame(ascii, HangulJamoComposer.decompose(ascii));
        assertEquals(COMPOSED_HANGEUL,
                HangulJamoComposer.compose("\u1112\u1161\u11AB\u1100\u1173\u11AF"));
        assertEquals("\u1112\u1161\u11AB\u1100\u1173\u11AF",
                HangulJamoComposer.decompose(COMPOSED_HANGEUL));
    }

    @Test
    void plainTextComposesButCharsStayGlyphFaithful() {
        List<TextChar> chars = new ArrayList<>();
        int i = 0;
        for (int cp : DECOMPOSED_HANGEUL) chars.add(ch(i++, cp));
        chars.add(ch(i++, ' '));
        chars.add(ch(i++, 0xD55C));
        chars.add(ch(i++, 0xAE00));
        chars.add(ch(i++, ' '));
        chars.add(ch(i++, 0x1100));

        PageText page = new PageText(0, PdfTextExtractor.buildLines(chars), chars);

        assertEquals(COMPOSED_HANGEUL + " " + COMPOSED_HANGEUL + " \u1100", page.plainText());
        // Glyph-level view is untouched: six jamo glyphs for the first word.
        assertEquals(11, page.charCount());
        assertEquals(6, page.allWords().getFirst().chars().size());
        assertEquals(0x1112, page.allWords().getFirst().chars().getFirst().unicode());
    }

    @Test
    void mergeMatchesSortsAndDedupes() {
        var a = new PdfTextSearcher.SearchMatch(0, 7, 2);
        var b = new PdfTextSearcher.SearchMatch(0, 0, 6);
        assertEquals(List.of(b, a), PdfTextSearcher.mergeMatches(List.of(a), List.of(b, a)));
        assertTrue(PdfTextSearcher.mergeMatches(List.of(), List.of()).isEmpty());
    }

    // --- integration: synthesized PDF through the real native text layer ----

    @Test
    @EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
    void synthesizedDecomposedJamoPdfExtractsAsComposedSyllables() throws Exception {
        String expected = COMPOSED_HANGEUL + " " + COMPOSED_HANGEUL + " \u1100 \u1161 \u11AB";
        try (PdfDocument doc = PdfDocument.open(synthPdf())) {
            try (PdfPage page = doc.page(0)) {
                assertEquals(expected, page.extractText());
                assertEquals(expected, PdfBoundedText.extractAll(page.rawHandle()));
                assertEquals(expected, PdfBoundedText.extract(page.rawHandle(), 0, 792, 612, 0));

                PageText pt = PdfTextExtractor.extractPage(doc, 0);
                assertEquals(expected, pt.plainText());
                assertEquals(15, pt.charCount());
                assertEquals(COMPOSED_HANGEUL, pt.allWords().getFirst().text());
                assertEquals(6, pt.allWords().getFirst().chars().size());
            }

            // A composed query must find text stored as decomposed jamo
            // (native span 0..6) as well as text stored composed (7..9),
            // and a decomposed query must find both forms too.
            List<PdfTextSearcher.SearchMatch> both = List.of(
                    new PdfTextSearcher.SearchMatch(0, 0, 6),
                    new PdfTextSearcher.SearchMatch(0, 7, 2));
            assertEquals(both, PdfTextSearcher.search(doc, COMPOSED_HANGEUL));
            assertEquals(both, PdfTextSearcher.search(doc, "\u1112\u1161\u11AB\u1100\u1173\u11AF"));
            assertEquals(
                    List.of(new PdfTextSearcher.SearchMatch(0, 0, 3),
                            new PdfTextSearcher.SearchMatch(0, 7, 1)),
                    PdfTextSearcher.search(doc, "\uD55C"));
        }
    }

    /**
     * Minimal PDF whose only font maps single-byte codes through
     * {@code /ToUnicode} to (a) the six jamo of "한글", (b) a space,
     * (c) the two precomposed syllables, (d) lone leading, vowel and
     * trailing jamo separated by spaces.
     */
    static byte[] synthPdf() {
        String cmap = "/CIDInit /ProcSet findresource begin 12 dict begin begincmap\n"
                + "/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n"
                + "/CMapName /Custom-ToUnicode def\n"
                + "1 begincodespacerange <00> <FF> endcodespacerange\n"
                + "12 beginbfchar\n"
                + "<01> <1112>\n<02> <1161>\n<03> <11AB>\n<04> <1100>\n<05> <1173>\n<06> <11AF>\n"
                + "<20> <0020>\n<07> <D55C>\n<08> <AE00>\n<09> <1100>\n<0A> <1161>\n<0B> <11AB>\n"
                + "endbfchar\n"
                + "endcmap CMapName currentdict /CMap defineresource pop end end\n";
        String content = "BT /F1 12 Tf 72 700 Td <0102030405062007082009200A200B> Tj ET";
        List<String> objs = new ArrayList<>(List.of(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R "
                        + "/Resources << /Font << /F1 5 0 R >> >> >>",
                "<< /Length " + content.length() + " >>\nstream\n" + content + "\nendstream",
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /ToUnicode 6 0 R >>",
                "<< /Length " + cmap.length() + " >>\nstream\n" + cmap + "\nendstream"));
        StringBuilder sb = new StringBuilder("%PDF-1.4\n");
        List<Integer> offsets = new ArrayList<>(objs.size());
        for (int i = 0; i < objs.size(); i++) {
            offsets.add(sb.length());
            sb.append(i + 1).append(" 0 obj\n").append(objs.get(i)).append("\nendobj\n");
        }
        int xref = sb.length();
        sb.append("xref\n0 ").append(objs.size() + 1).append("\n0000000000 65535 f \n");
        for (int off : offsets) sb.append(String.format("%010d 00000 n \n", off));
        sb.append("trailer\n<< /Size ").append(objs.size() + 1)
                .append(" /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF");
        return sb.toString().getBytes(StandardCharsets.ISO_8859_1);
    }
}
