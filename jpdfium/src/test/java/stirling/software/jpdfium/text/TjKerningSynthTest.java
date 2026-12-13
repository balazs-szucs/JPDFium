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
 * TJ kerning/tracking reconstruction in the word model.
 * Integration case uses the synth trio under synth/tj-kerning/; unit cases
 * construct TextChar geometry directly (ink boxes: x/width/fontSize).
 */
class TjKerningSynthTest {

    // ---------- integration: synth trio ----------

    @Test
    void synthTjKerningPdfExtractsExpectedPlainText() throws Exception {
        byte[] pdf;
        String expected;
        try (InputStream in = TjKerningSynthTest.class.getResourceAsStream("/synth/tj-kerning/input.pdf")) {
            assertNotNull(in, "synth/tj-kerning/input.pdf missing from test resources");
            pdf = in.readAllBytes();
        }
        try (InputStream in = TjKerningSynthTest.class.getResourceAsStream("/synth/tj-kerning/output.txt")) {
            assertNotNull(in, "synth/tj-kerning/output.txt missing from test resources");
            expected = new String(in.readAllBytes(), StandardCharsets.UTF_8).stripTrailing();
        }
        String actual;
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            actual = PdfTextExtractor.extractPage(doc, 0).plainText();
        }
        assertEquals(expected.replace("\r\n", "\n"), actual.replace("\r\n", "\n"));
    }

    // ---------- unit: geometric word-boundary model ----------

    @Test
    void positiveTjKerningNegativeGapsStayOneWord() {
        // Tight kerning (positive TJ adjustments): next glyph starts before prev ink box ends.
        List<TextChar> chars = glyphs("AVa", 72f, 6f, 12f, -1.5f);
        assertEquals(List.of("AVa"), words(chars));
    }

    @Test
    void smallNegativeTjIntraWordGapsStayOneWord() {
        // -50/-120 TJ inside a word: ink gaps of roughly 0.15-0.24em with no separator.
        List<TextChar> chars = glyphs("Hello", 72f, 6f, 12f, 2.4f);
        assertEquals(List.of("Hello"), words(chars));
    }

    @Test
    void syntheticSpaceWordGapBreaks() {
        List<TextChar> chars = new ArrayList<>(glyphs("Hello", 72f, 6f, 12f, 1.2f));
        float x = nextX(chars, 1.2f);
        chars.add(syntheticSpace(x, 12f));
        chars.addAll(glyphs("world", x + 4.2f, 6f, 12f, 1.2f));
        assertEquals(List.of("Hello", "world"), words(chars));
    }

    @Test
    void syntheticSpacesBetweenEveryLetterMergeTrackedWord() {
        // Letterspaced via TJ: PDFium synthetic space between every letter, uniform large gaps.
        assertEquals(List.of("SPACED"), words(tracked("SPACED")));
        assertEquals(List.of("Hello"), words(tracked("Hello")));
    }

    @Test
    void trackedRunThenNormalWordBreaksAtWordGap() {
        List<TextChar> chars = new ArrayList<>(tracked("SPACED"));
        float x = nextX(chars, 6f);
        chars.add(syntheticSpace(x, 12f));
        chars.addAll(glyphs("out", x + 4.0f, 6f, 12f, 1.2f));
        assertEquals(List.of("SPACED", "out"), words(chars));
    }

    @Test
    void realSpacesAlwaysBreakEvenBetweenSingleLetters() {
        List<TextChar> chars = new ArrayList<>();
        float x = 72f;
        for (char c : "SPACED".toCharArray()) {
            if (!chars.isEmpty()) chars.add(realSpace(x, 3.3f, 12f));
            chars.add(ch(c, x, 6f, 12f));
            x += 6f + 3.3f + 4.8f;
        }
        assertEquals(List.of("S", "P", "A", "C", "E", "D"), words(chars));
    }

    @Test
    void largeSeparatorlessGapBreaksWhenLineBaselineIsTight() {
        // No separator glyph (PDFium missed the break): 0.8em gap vs 0.1em intra-word gaps.
        List<TextChar> chars = new ArrayList<>(glyphs("Hello", 72f, 6f, 12f, 1.2f));
        float x = nextX(chars, 1.2f);
        chars.addAll(glyphs("world", x + 9.6f, 6f, 12f, 1.2f));
        assertEquals(List.of("Hello", "world"), words(chars));
    }

    @Test
    void uniformLooseTrackingWithoutSeparatorStaysOneWord() {
        // Tc-style tracking: every gap ~0.55em, median guard must not shred the word.
        assertEquals(List.of("Tracked"), words(glyphs("Tracked", 72f, 6f, 12f, 6.6f)));
        // Tc 4pt/12pt-like: 0.4em gaps are below the absolute geometry break too.
        assertEquals(List.of("Spread"), words(glyphs("Spread", 72f, 6f, 12f, 4.8f)));
    }

    @Test
    void geometryThresholdScalesWithFontSize() {
        // Same 6pt ink gap: 0.3em at 20pt (no break) vs 0.75em at 8pt (break).
        List<TextChar> big = new ArrayList<>(glyphs("Hello", 72f, 10f, 20f, 2f));
        big.addAll(glyphs("world", nextX(big, 2f) + 6f, 10f, 20f, 2f));
        assertEquals(List.of("Helloworld"), words(big));

        List<TextChar> small = new ArrayList<>(glyphs("Hello", 72f, 4f, 8f, 0.8f));
        small.addAll(glyphs("world", nextX(small, 0.8f) + 6f, 4f, 8f, 0.8f));
        assertEquals(List.of("Hello", "world"), words(small));
    }

    // ---------- helpers ----------

    private static TextChar ch(char c, float x, float w, float size) {
        return new TextChar(0, c, x, 100f, w, size, "Helvetica", size);
    }

    private static TextChar syntheticSpace(float x, float size) {
        return new TextChar(0, ' ', x, 100f, 0f, 0f, "Helvetica", size);
    }

    private static TextChar realSpace(float x, float w, float size) {
        return new TextChar(0, ' ', x, 100f, w, 0.01f, "Helvetica", size);
    }

    /** Glyphs of fixed ink width separated by a constant ink gap (points). */
    private static List<TextChar> glyphs(String s, float x, float w, float size, float gapPt) {
        List<TextChar> out = new ArrayList<>();
        float cx = x;
        for (char c : s.toCharArray()) {
            out.add(ch(c, cx, w, size));
            cx += w + gapPt;
        }
        return out;
    }

    /** Letterspaced text as PDFium delivers it: synthetic spaces, uniform 0.5em ink gaps. */
    private static List<TextChar> tracked(String s) {
        List<TextChar> out = new ArrayList<>();
        float x = 72f;
        for (char c : s.toCharArray()) {
            if (!out.isEmpty()) out.add(syntheticSpace(x - 1f, 12f));
            out.add(ch(c, x, 6f, 12f));
            x += 6f + 6f;
        }
        return out;
    }

    /** X just past the last glyph, allowing for a final separator-sized gap. */
    private static float nextX(List<TextChar> chars, float gapPt) {
        TextChar last = null;
        for (TextChar c : chars) if (c.unicode() != ' ') last = c;
        return last.x() + last.width() + gapPt;
    }

    private static List<String> words(List<TextChar> chars) {
        List<String> out = new ArrayList<>();
        for (TextLine line : PdfTextExtractor.buildLines(chars)) {
            for (TextWord word : line.words()) out.add(word.text());
        }
        return out;
    }
}
