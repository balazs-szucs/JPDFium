package stirling.software.jpdfium.text;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Eojeol (Korean space-separated unit) preservation in structured extraction.
 * Justified Korean stretches inter-syllable spacing past the text layer's
 * space-insertion threshold; the extractor must keep one word per eojeol
 * instead of one word per syllable, and split tight eojeol boundaries that
 * carry no space glyph at all.
 */
class EojeolWordSplittingTest {

    private static final float FONT_SIZE = 12f;
    private static final float GLYPH_WIDTH = 9.5f;

    private static TextChar syllable(int index, int unicode, float x) {
        return new TextChar(index, unicode, x, 700f, GLYPH_WIDTH, 10.6f, "TestHangul", FONT_SIZE);
    }

    private static TextChar syllable(int index, int unicode, float x, float y) {
        return new TextChar(index, unicode, x, y, GLYPH_WIDTH, 10.6f, "TestHangul", FONT_SIZE);
    }

    /** Zero-sized space as reported for text-layer-inserted spaces. */
    private static TextChar phantomSpace(int index, float x) {
        return new TextChar(index, 32, x, 700f, 0f, 0f, "", 1f);
    }

    /** Drawn space glyph: carries the font's advance width. */
    private static TextChar realSpace(int index, float x) {
        return new TextChar(index, 32, x, 700f, 3.16f, 0.01f, "TestHangul", FONT_SIZE);
    }

    private static List<String> wordTexts(List<TextChar> chars) {
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size());
        return lines.getFirst().words().stream().map(TextWord::text).toList();
    }

    private static List<String> plainTextLines(List<TextChar> chars) {
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        return lines.stream().map(TextLine::text).toList();
    }

    /**
     * Builds "나는 한국어를 공부한다" with the given per-pair steps between
     * syllables and space characters inserted as requested.
     */
    private static List<TextChar> sentence(
            float intraStep, float boundaryStep, int spaceKind) {
        // spaceKind: 0 = none, 1 = phantom between every pair, 2 = real at boundaries only
        String[] eojeols = {"나는", "한국어를", "공부한다"};
        List<TextChar> chars = new ArrayList<>();
        int index = 0;
        float x = 72f;
        boolean firstGlyph = true;
        for (int e = 0; e < eojeols.length; e++) {
            int[] cps = eojeols[e].codePoints().toArray();
            for (int s = 0; s < cps.length; s++) {
                if (!firstGlyph) {
                    boolean boundary = s == 0;
                    float step = boundary ? boundaryStep : intraStep;
                    float spaceX = x - step / 2f;
                    if (spaceKind == 1) {
                        chars.add(phantomSpace(index++, spaceX));
                    } else if (spaceKind == 2 && boundary) {
                        chars.add(realSpace(index++, spaceX));
                    }
                }
                chars.add(syllable(index++, cps[s], x));
                firstGlyph = false;
                x += (s == cps.length - 1 && e < eojeols.length - 1) ? boundaryStep : intraStep;
            }
        }
        return chars;
    }

    @Test
    void justifiedHangulWithInsertedSpacesKeepsEojeolTogether() {
        // Every syllable pair carries an inserted space, but eojeol steps
        // (16.2) stand out from intra-eojeol steps (13.0).
        List<TextChar> chars = sentence(13.0f, 16.2f, 1);
        assertEquals(List.of("나는", "한국어를", "공부한다"), wordTexts(chars));
        assertEquals(List.of("나는 한국어를 공부한다"), plainTextLines(chars));
    }

    @Test
    void tightEojeolBoundariesWithoutSpaceGlyphsSplitByStep() {
        // No space characters at all; boundary steps (11.6) stand out from
        // intra-eojeol steps (10.4) by more than glyph-bearing noise.
        List<TextChar> chars = sentence(10.4f, 11.6f, 0);
        assertEquals(List.of("나는", "한국어를", "공부한다"), wordTexts(chars));
    }

    @Test
    void uniformlySpacedHangulFallsBackToInsertedSpaceSplitting() {
        // Intra steps equal boundary steps: no geometric signal separates
        // eojeol, so the legacy inserted-space splitting is kept.
        List<TextChar> chars = sentence(13.5f, 13.5f, 1);
        assertEquals(
                List.of("나", "는", "한", "국", "어", "를", "공", "부", "한", "다"),
                wordTexts(chars));
    }

    @Test
    void drawnSpaceGlyphsAlwaysBreakEojeol() {
        List<TextChar> chars = sentence(13.5f, 13.5f, 2);
        assertEquals(List.of("나는", "한국어를", "공부한다"), wordTexts(chars));
    }

    @Test
    void latinOnlyLineKeepsWhitespaceSplitting() {
        List<TextChar> chars = new ArrayList<>();
        int index = 0;
        float x = 72f;
        for (char c : "HELLO WORLD".toCharArray()) {
            if (c == ' ') {
                chars.add(realSpace(index++, x));
                x += 3.16f;
            } else {
                chars.add(new TextChar(index++, c, x, 700f, 7f, 10f, "Helvetica", FONT_SIZE));
                x += 7.4f;
            }
        }
        assertEquals(List.of("HELLO", "WORLD"), wordTexts(chars));
    }

    @Test
    void shortHangulFragmentFallsBackToInsertedSpaceSplitting() {
        List<TextChar> chars = List.of(
                syllable(0, '나', 72f),
                phantomSpace(1, 85f),
                syllable(2, '는', 89f));
        assertEquals(List.of("나", "는"), wordTexts(chars));
    }

    @Test
    void rotatedHangulFallsBackToInsertedSpaceSplitting() {
        // Baseline drift exceeds the horizontal-text guard, so geometric
        // splitting must not engage.
        List<TextChar> chars = new ArrayList<>();
        int index = 0;
        float x = 72f;
        float y = 700f;
        for (char c : "한국어를".toCharArray()) {
            if (index > 0) {
                chars.add(new TextChar(index++, 32, x - 6f, y - 1.5f, 0f, 0f, "", 1f));
            }
            chars.add(syllable(index++, c, x, y));
            x += 13f;
            y += 3f;
        }
        assertEquals(List.of("한", "국", "어", "를"), wordTexts(chars));
    }
}
