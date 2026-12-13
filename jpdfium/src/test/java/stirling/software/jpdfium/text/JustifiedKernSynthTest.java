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
 * Justification expansion vs kerning in the word model.
 * Integration case uses the synth trio under synth/justify-kern/; unit
 * cases construct TextChar geometry directly (ink boxes: x/width/fontSize).
 * Word gaps may grow (justification) or every letter gap may grow uniformly
 * (letter-spacing last resort), but kerned pairs must never become breaks.
 */
class JustifiedKernSynthTest {

    // ---------- integration: synth trio ----------

    @Test
    void synthJustifyKernPdfExtractsExpectedPlainText() throws Exception {
        byte[] pdf;
        String expected;
        try (InputStream in = JustifiedKernSynthTest.class.getResourceAsStream("/synth/justify-kern/input.pdf")) {
            assertNotNull(in, "synth/justify-kern/input.pdf missing from test resources");
            pdf = in.readAllBytes();
        }
        try (InputStream in = JustifiedKernSynthTest.class.getResourceAsStream("/synth/justify-kern/output.txt")) {
            assertNotNull(in, "synth/justify-kern/output.txt missing from test resources");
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
    void uniformLetterSpacingSyntheticSpacesMergeBackIntoWords() {
        // PDFium inserts a synthetic space between every letter of a word
        // expanded by uniform TJ letter-spacing (letter ink totals ~0.23em
        // at 12pt); the wider word gaps (~0.73em) must stay breaks.
        assertEquals(List.of("AVATAR", "Woven", "Kern"), words(trackedLine()));
    }

    @Test
    void justifiedWordGapsWithoutSeparatorBreakOnLineOutliers() {
        // TJ -120 word gaps, no space glyphs and no synthetic spaces:
        // ink gaps ~0.17/0.26em vs intra-word gaps <= ~0.12em.
        assertEquals(List.of("AVATAR", "Woven", "Kern"), words(plainJustified(1.7f, 2.7f)));
    }

    @Test
    void tinyJustifiedGapsBelowBearingRangeStayMerged() {
        // TJ -80 word gaps: the first (~0.13em) is inside the bearing
        // range and stays merged; the second (~0.22em) is a clear outlier.
        assertEquals(List.of("AVATARWoven", "Kern"), words(plainJustified(1.2f, 2.2f)));
    }

    @Test
    void syntheticWordGapNextToTightKernedPairsBreaks() {
        List<TextChar> chars = new ArrayList<>(glyphs("Hello", 6f, 1.2f));
        chars.add(syntheticSpace(nextX(chars, 1.2f)));
        chars.addAll(glyphs("world", nextX(chars, 1.2f) + 3.5f, 6f, 1.2f));
        assertEquals(List.of("Hello", "world"), words(chars));
    }

    @Test
    void tightKernedPairsNeverBreak() {
        // Overlapping ink boxes (positive TJ kerning) stay one word.
        assertEquals(List.of("AVATAR"), words(glyphs("AVATAR", 7f, -1.2f)));
    }

    @Test
    void uniformTcTrackingWithoutSeparatorsStaysOneWord() {
        // Tc-style tracking: every plain gap ~0.25em; the line median rises
        // with the gaps, so no gap is an outlier.
        assertEquals(List.of("Tracked"), words(glyphs("Tracked", 6f, 3f)));
    }

    @Test
    void egregiousSeparatorlessGapBreaks() {
        List<TextChar> chars = new ArrayList<>(glyphs("Hello", 6f, 1.2f));
        chars.addAll(glyphs("world", nextX(chars, 1.2f) + 8.4f, 6f, 1.2f));
        assertEquals(List.of("Hello", "world"), words(chars));
    }

    @Test
    void realSpacesAlwaysBreakEvenBetweenSingleLetters() {
        List<TextChar> chars = new ArrayList<>();
        float x = 72f;
        for (char c : "AB".toCharArray()) {
            if (!chars.isEmpty()) {
                chars.add(new TextChar(chars.size(), ' ', x, 700f, 3.3f, 0.01f, "Helvetica", 12f));
                x += 3.3f;
            }
            chars.add(ch(c, x, 6f));
            x += 9.3f;
        }
        assertEquals(List.of("A", "B"), words(chars));
    }

    // ---------- helpers (geometry mirrors the probe PDFs) ----------

    private static final float SIZE = 12f;
    private static final float Y = 700f;

    private static TextChar ch(char c, float x, float inkW) {
        return new TextChar(0, c, x, Y, inkW, 8.62f, "Helvetica", SIZE);
    }

    private static TextChar syntheticSpace(float x) {
        return new TextChar(0, ' ', x, Y, 0f, 0f, "Helvetica", SIZE);
    }

    /** Letters of {@code s} starting at {@code startX} with fixed ink box and pitch. */
    private static List<TextChar> glyphs(String s, float startX, float inkW, float gapPt) {
        List<TextChar> out = new ArrayList<>();
        float x = startX;
        for (char c : s.toCharArray()) {
            out.add(ch(c, x, inkW));
            x += inkW + gapPt;
        }
        return out;
    }

    private static List<TextChar> glyphs(String s, float inkW, float gapPt) {
        return glyphs(s, 72f, inkW, gapPt);
    }

    private static float nextX(List<TextChar> chars, float gapPt) {
        TextChar last = chars.getLast();
        return last.x() + last.width() + gapPt;
    }

    private static List<String> words(List<TextChar> chars) {
        List<String> out = new ArrayList<>();
        for (TextLine line : PdfTextExtractor.buildLines(chars)) {
            for (TextWord word : line.words()) {
                out.add(word.text());
            }
        }
        return out;
    }

    /** Uniform TJ letter-spacing: synthetic space between letters (ink totals ~0.23em), wide synth word gaps. */
    private static List<TextChar> trackedLine() {
        List<TextChar> out = new ArrayList<>();
        float x = 72f;
        for (String word : List.of("AVATAR", "Woven", "Kern")) {
            boolean first = true;
            for (char c : word.toCharArray()) {
                if (!first) {
                    out.add(syntheticSpace(x - 1.4f));
                }
                first = false;
                out.add(ch(c, x, 6f));
                x += 8.8f;
            }
            out.add(syntheticSpace(x - 1.4f));
            x += 6f;
        }
        return out;
    }

    /** Justified words with no separator glyphs; only the two word gaps are widened. */
    private static List<TextChar> plainJustified(float widen1, float widen2) {
        List<TextChar> out = new ArrayList<>(glyphs("AVATAR", 7f, 0.4f));
        float x = nextX(out, 0.4f) + widen1;
        out.addAll(glyphs("Woven", x, 6f, 0.4f));
        x = nextX(out, 0.4f) + widen2;
        out.addAll(glyphs("Kern", x, 6f, 0.4f));
        return out;
    }
}
