package stirling.software.jpdfium.text;

import stirling.software.jpdfium.PdfDocument;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Kerning/tracking spacing that DOCX/PPTX/XLSX writers consume 
 * the JP text model. Integration case uses the synth trio under
 * synth/kern-writers/ (TJ/Tc matrix); unit cases construct TextChar
 * geometry directly (ink boxes: x/width/fontSize).
 */
class KernWriterSpacingTest {

    // ---------- integration: synth trio ----------

    @Test
    void synthTrackedTextExtractsAsIntactWords() throws Exception {
        byte[] pdf;
        String expected;
        try (InputStream in = KernWriterSpacingTest.class.getResourceAsStream("/synth/kern-writers/input.pdf")) {
            assertNotNull(in, "synth/kern-writers/input.pdf missing from test resources");
            pdf = in.readAllBytes();
        }
        try (InputStream in = KernWriterSpacingTest.class.getResourceAsStream("/synth/kern-writers/output.txt")) {
            assertNotNull(in, "synth/kern-writers/output.txt missing from test resources");
            expected = new String(in.readAllBytes(), StandardCharsets.UTF_8).stripTrailing();
        }
        String actual;
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            actual = PdfTextExtractor.extractPage(doc, 0).plainText();
        }
        assertEquals(expected.replace("\r\n", "\n"), actual.replace("\r\n", "\n"));
    }

    @Test
    void synthLetterSpacingReportedForTrackedWordsOnly() throws Exception {
        byte[] pdf;
        try (InputStream in = KernWriterSpacingTest.class.getResourceAsStream("/synth/kern-writers/input.pdf")) {
            assertNotNull(in, "synth/kern-writers/input.pdf missing from test resources");
            pdf = in.readAllBytes();
        }
        List<TextWord> words = new ArrayList<>();
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            for (TextLine line : PdfTextExtractor.extractPage(doc, 0).lines()) {
                words.addAll(line.words());
            }
        }
        // TJ -400 letterspaced heading at 12pt: true tracking 4.8pt, the
        // ink-gap estimate under-reports by the bearing allowance.
        assertTrue(spacingOf(words, "SPACED") > 3.0f && spacingOf(words, "SPACED") < 5.5f,
                "SPACED letterSpacing=" + spacingOf(words, "SPACED"));
        // Tc 4pt "Spread": estimate between 1.5pt and the true 4pt.
        assertTrue(spacingOf(words, "Spread") > 1.5f && spacingOf(words, "Spread") <= 4.0f,
                "Spread letterSpacing=" + spacingOf(words, "Spread"));
        // Normal, tightly kerned and small-TJ words report no spacing, so
        // writers emit no w:spacing/spc for them.
        assertEquals(0f, spacingOf(words, "Hello"), 0.001f);
        assertEquals(0f, spacingOf(words, "AVance"), 0.001f);
        assertEquals(0f, spacingOf(words, "world"), 0.001f);
        assertEquals(0f, spacingOf(words, "out"), 0.001f);
    }

    // ---------- unit: word grouping (writer run/cell identity) ----------

    @Test
    void syntheticSpacesBetweenEveryLetterStayOneWord() {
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
    void tightKerningAndSmallTjStayOneWordWithNoSpacing() {
        assertEquals(List.of("AVa"), words(glyphs("AVa", 72f, 6f, 12f, -1.5f)));
        assertEquals(List.of("Hello"), words(glyphs("Hello", 72f, 6f, 12f, 2.8f)));
    }

    // ---------- unit: letterSpacing() estimate ----------

    @Test
    void normalWordReportsZeroSpacing() {
        assertEquals(0f, wordOf(glyphs("Hello", 72f, 6f, 12f, 1.2f)).letterSpacing(), 0.001f);
        assertEquals(0f, wordOf(glyphs("Hello", 72f, 6f, 12f, -1.5f)).letterSpacing(), 0.001f);
    }

    @Test
    void uniformTrackingReportsPositiveSpacing() {
        // 0.55em ink gaps at 12pt: (0.55 - 0.20) * 12 = 4.2pt expected.
        float spacing = wordOf(glyphs("Tracked", 72f, 6f, 12f, 6.6f)).letterSpacing();
        assertTrue(spacing > 3.5f && spacing < 5.0f, "letterSpacing=" + spacing);
        // Same em tracking at 20pt scales to points: (0.55 - 0.20) * 20 = 7.0pt.
        float big = wordOf(glyphs("Tracked", 72f, 10f, 20f, 11f)).letterSpacing();
        assertTrue(big > 6.0f && big < 8.0f, "letterSpacing(20pt)=" + big);
    }

    @Test
    void syntheticTrackedWordReportsSpacing() {
        TextWord word = wordOf(tracked("SPACED"));
        assertEquals("SPACED", word.text());
        // 0.5em ink gaps at 12pt: (0.50 - 0.20) * 12 = 3.6pt expected.
        assertTrue(word.letterSpacing() > 3.0f && word.letterSpacing() < 4.2f,
                "letterSpacing=" + word.letterSpacing());
    }

    @Test
    void shortWordsReportZeroSpacing() {
        assertEquals(0f, wordOf(glyphs("AB", 72f, 6f, 12f, 6.6f)).letterSpacing(), 0.001f);
        assertEquals(0f, wordOf(glyphs("A", 72f, 6f, 12f, 6.6f)).letterSpacing(), 0.001f);
        assertEquals(0f, new TextWord(List.of(), 0, 0, 0, 0).letterSpacing(), 0.001f);
    }

    // ---------- helpers ----------

    private static float spacingOf(List<TextWord> words, String text) {
        for (TextWord w : words) {
            if (w.text().equals(text)) return w.letterSpacing();
        }
        throw new AssertionError("word not found: " + text + " in " + words.stream().map(TextWord::text).toList());
    }

    private static TextChar ch(char c, float x, float w, float size) {
        return new TextChar(0, c, x, 100f, w, size, "Helvetica", size);
    }

    private static TextChar syntheticSpace(float x, float size) {
        return new TextChar(0, ' ', x, 100f, 0f, 0f, "Helvetica", size);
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

    private static float nextX(List<TextChar> chars, float gapPt) {
        TextChar last = null;
        for (TextChar c : chars) if (c.unicode() != ' ') last = c;
        return last.x() + last.width() + gapPt;
    }

    private static TextWord wordOf(List<TextChar> chars) {
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size());
        assertEquals(1, lines.getFirst().words().size());
        return lines.getFirst().words().getFirst();
    }

    private static List<String> words(List<TextChar> chars) {
        List<String> out = new ArrayList<>();
        for (TextLine line : PdfTextExtractor.buildLines(chars)) {
            for (TextWord word : line.words()) out.add(word.text());
        }
        return out;
    }
}
