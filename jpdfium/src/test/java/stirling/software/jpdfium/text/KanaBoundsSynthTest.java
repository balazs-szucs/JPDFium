package stirling.software.jpdfium.text;

import stirling.software.jpdfium.PdfDocument;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Japanese kana word boundaries in extracted text.
 * Integration case uses the synth trio under synth/kana-bounds/ against
 * the MuPDF word/text oracle; unit cases construct TextChar geometry
 * directly (synthetic zero-width spaces are what PDFium inserts for
 * TJ/Tm gaps, real spaces report an advance width).
 */
class KanaBoundsSynthTest {

    // ---------- integration: synth trio ----------

    @Test
    void synthKanaBoundsPdfMatchesMuPdfWordsAndText() throws Exception {
        byte[] pdf;
        String expected;
        try (InputStream in = KanaBoundsSynthTest.class.getResourceAsStream("/synth/kana-bounds/input.pdf")) {
            assertNotNull(in, "synth/kana-bounds/input.pdf missing from test resources");
            pdf = in.readAllBytes();
        }
        try (InputStream in = KanaBoundsSynthTest.class.getResourceAsStream("/synth/kana-bounds/output.txt")) {
            assertNotNull(in, "synth/kana-bounds/output.txt missing from test resources");
            expected = new String(in.readAllBytes(), StandardCharsets.UTF_8).stripTrailing();
        }
        PageText page;
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            page = PdfTextExtractor.extractPage(doc, 0);
        }
        assertEquals(expected.replace("\r\n", "\n"), page.plainText().replace("\r\n", "\n"));
        assertEquals(
                List.of(
                        "私は学生です。",
                        "東京に行きます。",
                        "ひらがなカタカナです",
                        "私", "は", "学生", "です",
                        "Hello", "世界です",
                        "世界ですHello",
                        "私\u3000は\u3000学生"),
                page.allWords().stream().map(TextWord::text).toList());
    }

    // ---------- unit: synthetic-space glue after wide glyphs ----------

    @Test
    void syntheticGapsAtParticleAndKanjiKanaBoundariesStayOneWord() {
        // 私[syn]は[syn]学生[syn]です[syn]。 particle は, kanji->kana で.
        assertEquals(List.of("私は学生です。"), words(syntheticGaps("私は学生です。")));
        // 東京[syn]に[syn]行[syn]きます particle に, kanji 行 -> kana き.
        assertEquals(List.of("東京に行きます。"), words(syntheticGaps("東京に行きます。")));
    }

    @Test
    void syntheticGapsInsideHiraganaAndKatakanaRunsStayOneWord() {
        assertEquals(List.of("ひらがな"), words(syntheticGaps("ひらがな")));
        assertEquals(List.of("テキストです"), words(syntheticGaps("テキストです")));
        assertEquals(List.of("カタカナと漢字"), words(syntheticGaps("カタカナと漢字")));
    }

    @Test
    void syntheticGapAfterWideGlyphBeforeLatinGlues() {
        // MuPDF parity: 世界ですHello is one word when only the
        // CJK->Latin boundary carries a loose TJ adjustment.
        assertEquals(List.of("世界ですHello"), words(concat("世界です", synthetic(), "Hello")));
    }

    @Test
    void syntheticGapAfterLatinBeforeWideGlyphBreaks() {
        // MuPDF parity: Hello 世界です; the gap follows a narrow glyph.
        assertEquals(List.of("Hello", "世界です"), words(concat("Hello", synthetic(), "世界です")));
    }

    @Test
    void syntheticSpaceWithLooseBoxHeightStillGluesAfterWide() {
        // Per-char Tm fragments surface synthetic spaces with fontSize 1
        // and a non-zero loose-box height; width is still zero.
        List<TextChar> chars = glyphs("私は");
        chars.add(new TextChar(0, ' ', 200f, 100f, 0f, 1f, "Gothic", 1f));
        chars.addAll(glyphs("学生", 220f));
        assertEquals(List.of("私は学生"), words(chars));
    }

    @Test
    void syntheticSpacesAtLineEdgesAreIgnored() {
        List<TextChar> chars = new ArrayList<>();
        chars.add(syntheticSpace(0f));
        chars.addAll(glyphs("私です", 10f));
        chars.add(syntheticSpace(500f));
        assertEquals(List.of("私です"), words(chars));
    }

    @Test
    void fullwidthAndSupplementaryKanjiAreWide() {
        assertEquals(List.of("Ｈｅｌｌｏ世界です"), words(syntheticGaps("Ｈｅｌｌｏ世界です")));
        // U+20BB7 (CJK Ext B) before です.
        assertEquals(List.of("\uD842\uDFB7です"), words(syntheticGaps("\uD842\uDFB7です")));
    }

    // ---------- unit: real spaces and ideographic space ----------

    @Test
    void realSpacesBetweenCjkGroupsStillBreak() {
        assertEquals(List.of("私", "は", "学生", "です"), words(realSpaces("私 は 学生 です")));
        assertEquals("私 は 学生 です", lineText(realSpaces("私 は 学生 です")));
    }

    @Test
    void realSpaceBetweenEveryCjkCharStillBreaks() {
        // MuPDF also splits here: the spaces are real glyphs, not gaps.
        assertEquals(List.of("私", "は", "学", "生"), words(realSpaces("私 は 学 生")));
    }

    @Test
    void ideographicSpaceStaysInsideWord() {
        List<TextChar> chars = glyphs("私\u3000は\u3000学生");
        assertEquals(List.of("私\u3000は\u3000学生"), words(chars));
        assertEquals("私\u3000は\u3000学生", lineText(chars));
    }

    @Test
    void realSpacesStillBreakLatinWords() {
        assertEquals(List.of("Hello", "World"), words(realSpaces("Hello World")));
    }

    // ---------- helpers ----------

    private static TextChar glyph(int cp, float x) {
        return new TextChar(0, cp, x, 100f, 10f, 12f, "Gothic", 16f);
    }

    private static TextChar syntheticSpace(float x) {
        return new TextChar(0, ' ', x, 100f, 0f, 0f, "Gothic", 16f);
    }

    private static TextChar synthetic() {
        return syntheticSpace(0f);
    }

    private static TextChar realSpace(float x) {
        return new TextChar(0, ' ', x, 100f, 16f, 0.02f, "Gothic", 16f);
    }

    /** Glyphs of the string at successive x positions, no separators. */
    private static List<TextChar> glyphs(String s) {
        return glyphs(s, 72f);
    }

    private static List<TextChar> glyphs(String s, float x0) {
        List<TextChar> out = new ArrayList<>();
        float x = x0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            out.add(glyph(cp, x));
            x += 14f;
            i += Character.charCount(cp);
        }
        return out;
    }

    /** Glyphs separated by synthetic (zero-width) spaces, as PDFium emits for loose TJ. */
    private static List<TextChar> syntheticGaps(String s) {
        List<TextChar> out = new ArrayList<>();
        float x = 72f;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            if (!out.isEmpty()) out.add(syntheticSpace(x));
            out.add(glyph(cp, x + 1f));
            x += 20f;
            i += Character.charCount(cp);
        }
        return out;
    }

    /** Glyphs and real space glyphs from a string containing ASCII spaces. */
    private static List<TextChar> realSpaces(String s) {
        List<TextChar> out = new ArrayList<>();
        float x = 72f;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ' ') {
                out.add(realSpace(x));
                x += 16f;
            } else {
                out.add(glyph(c, x));
                x += 14f;
            }
        }
        return out;
    }

    /** left glyphs + marker chars + right glyphs, markers already TextChars. */
    private static List<TextChar> concat(String left, TextChar marker, String right) {
        List<TextChar> out = new ArrayList<>(glyphs(left));
        out.add(marker);
        out.addAll(glyphs(right, 500f));
        return out;
    }

    private static List<String> words(List<TextChar> chars) {
        List<String> out = new ArrayList<>();
        for (TextLine line : PdfTextExtractor.buildLines(chars)) {
            for (TextWord word : line.words()) out.add(word.text());
        }
        return out;
    }

    private static String lineText(List<TextChar> chars) {
        return PdfTextExtractor.buildLines(chars).getFirst().text();
    }
}
