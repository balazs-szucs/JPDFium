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
 * TJ kerning/tracking reconstruction along the vertical writing
 * direction (rotated Tm columns and CID vertical writing). Integration case
 * uses the synth trio under synth/tj-kerning-vertical/; unit cases construct
 * TextChar geometry directly (ink boxes, columns advancing toward smaller y
 * unless stated).
 */
class TjKerningVerticalSynthTest {

    // ---------- integration: synth trio ----------

    @Test
    void synthVerticalTjPdfExtractsExpectedPlainText() throws Exception {
        byte[] pdf;
        try (InputStream in = TjKerningVerticalSynthTest.class.getResourceAsStream("/synth/tj-kerning-vertical/input.pdf")) {
            assertNotNull(in, "synth/tj-kerning-vertical/input.pdf missing from test resources");
            pdf = in.readAllBytes();
        }
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertEquals(expected("output-p0.txt"), PdfTextExtractor.extractPage(doc, 0).plainText());
            assertEquals(expected("output-p1.txt"), PdfTextExtractor.extractPage(doc, 1).plainText());
        }
    }

    private static String expected(String name) throws Exception {
        try (InputStream in = TjKerningVerticalSynthTest.class.getResourceAsStream("/synth/tj-kerning-vertical/" + name)) {
            assertNotNull(in, name + " missing from test resources");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).stripTrailing().replace("\r\n", "\n");
        }
    }

    // ---------- unit: vertical word-boundary model ----------

    @Test
    void plainVerticalColumnIsOneLineOneWord() {
        List<TextChar> chars = column("Hello", 100f, 700f, 8f, 6f, 12f, 1.2f);
        assertEquals(1, PdfTextExtractor.buildLines(chars).size());
        assertEquals(List.of("Hello"), words(chars));
    }

    @Test
    void tightKerningVerticalColumnStaysOneWord() {
        // Positive TJ adjustments: ink boxes overlap along y.
        List<TextChar> chars = column("AVa", 100f, 700f, 8f, 6f, 12f, -1.5f);
        assertEquals(List.of("AVa"), words(chars));
    }

    @Test
    void syntheticSpacesBetweenEveryLetterMergeTrackedColumn() {
        assertEquals(List.of("Hello"), words(trackedColumn("Hello")));
        assertEquals(List.of("SPACED"), words(trackedColumn("SPACED")));
    }

    @Test
    void syntheticWordGapBreaksColumnIntoTwoWordsOnOneLine() {
        List<TextChar> chars = new ArrayList<>(column("Hello", 100f, 700f, 8f, 6f, 12f, 1.2f));
        float topY = nextTop(chars, 1.2f);
        chars.add(syntheticSpaceV(100f, topY, 12f));
        chars.addAll(column("world", 100f, topY - 10.2f, 8f, 6f, 12f, 1.2f));
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size());
        assertEquals(List.of("Hello", "world"), words(chars));
    }

    @Test
    void trackedColumnThenNormalWordBreaksAtWordGap() {
        List<TextChar> chars = new ArrayList<>(trackedColumn("SPACED"));
        float topY = nextTop(chars, 6f);
        chars.add(syntheticSpaceV(100f, topY, 12f));
        chars.addAll(column("out", 100f, topY - 10f, 8f, 6f, 12f, 1.2f));
        assertEquals(List.of("SPACED", "out"), words(chars));
    }

    @Test
    void uniformLooseTrackingWithoutSeparatorStaysOneWord() {
        // Tc-style vertical tracking: every ink gap ~0.55em, median guard holds.
        assertEquals(List.of("Tracked"), words(column("Tracked", 100f, 700f, 8f, 6f, 12f, 6.6f)));
    }

    @Test
    void tightStepCidColumnIsOneLineOneWord() {
        // CID vertical with 0.2em steps (spec-default DW2 form in probes):
        // ink boxes overlap, bottoms step down 2.4pt at constant x.
        List<TextChar> chars = new ArrayList<>();
        float y = 700f;
        for (char c : "Hello".toCharArray()) {
            chars.add(new TextChar(0, c, 94.5f, y, 6f, 8.64f, "FakeCID", 12f));
            y -= 2.4f;
        }
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size());
        assertEquals(List.of("Hello"), words(chars));
    }

    @Test
    void upwardColumnIsOneLineOneWord() {
        // Column advancing toward larger y: bottoms increase, ink below prev.
        List<TextChar> chars = new ArrayList<>();
        float y = 100f;
        for (char c : "Hello".toCharArray()) {
            chars.add(new TextChar(0, c, 100f, y, 8f, 6f, "Helvetica", 12f));
            y += 6f + 1.2f;
        }
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size());
        assertEquals(List.of("Hello"), words(chars));
    }

    @Test
    void narrowGlyphWithShiftedInkBoxStaysInColumn() {
        // Rotated text: a '.' ink box sits at the far side of the column
        // (x shifted by ~0.6em) but its x interval still overlaps the column.
        List<TextChar> chars = new ArrayList<>(column("Hi", 100f, 700f, 8f, 6f, 12f, 1.2f));
        float topY = nextTop(chars, 1.2f);
        chars.add(new TextChar(0, '.', 107f, topY - 3f, 1.5f, 1.5f, "Helvetica", 12f));
        assertEquals(1, PdfTextExtractor.buildLines(chars).size());
        assertEquals(List.of("Hi."), words(chars));
    }

    @Test
    void horizontalSubscriptStepStaysOnHorizontalLine() {
        // Baseline glyphs with a descended narrow glyph between them must not
        // be reclassified as a vertical column.
        List<TextChar> chars = List.of(
                ch('a', 72f, 100f, 6f, 12f),
                ch('2', 79.2f, 96.4f, 3.3f, 12f),
                ch('b', 83.7f, 100f, 6f, 12f));
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size());
        assertEquals(List.of("a2b"), words(chars));
    }

    @Test
    void columnFollowedByHorizontalLineFormsTwoLines() {
        List<TextChar> chars = new ArrayList<>(column("Hi", 100f, 700f, 8f, 6f, 12f, 1.2f));
        // Horizontal line well below the column, starting at the left margin.
        chars.add(ch('O', 60f, 600f, 8f, 12f));
        chars.add(ch('k', 69.2f, 600f, 6f, 12f));
        assertEquals(2, PdfTextExtractor.buildLines(chars).size());
        assertEquals(List.of("Hi", "Ok"), words(chars));
    }

    // ---------- helpers ----------

    private static TextChar ch(char c, float x, float y, float w, float size) {
        return new TextChar(0, c, x, y, w, size, "Helvetica", size);
    }

    private static TextChar syntheticSpaceV(float x, float y, float size) {
        return new TextChar(0, ' ', x, y, 0f, 0f, "Helvetica", size);
    }

    /**
     * Glyphs of a downward column: constant x, ink height hpt along y,
     * constant ink gap between boxes. First glyph bottom at topY.
     */
    private static List<TextChar> column(String s, float x, float topY, float w, float h, float size, float gapPt) {
        List<TextChar> out = new ArrayList<>();
        float y = topY;
        for (char c : s.toCharArray()) {
            out.add(new TextChar(0, c, x, y, w, h, "Helvetica", size));
            y -= h + gapPt;
        }
        return out;
    }

    /** Letterspaced column as PDFium delivers it: synthetic spaces, uniform 0.5em ink gaps. */
    private static List<TextChar> trackedColumn(String s) {
        List<TextChar> out = new ArrayList<>();
        float y = 700f;
        for (char c : s.toCharArray()) {
            if (!out.isEmpty()) out.add(syntheticSpaceV(100f, y + 3f, 12f));
            out.add(new TextChar(0, c, 100f, y, 8f, 6f, "Helvetica", 12f));
            y -= 6f + 6f;
        }
        return out;
    }

    /** Y just below the last glyph, allowing for a final separator-sized gap. */
    private static float nextTop(List<TextChar> chars, float gapPt) {
        TextChar last = null;
        for (TextChar c : chars) if (c.unicode() != ' ') last = c;
        return last.y() - gapPt;
    }

    private static List<String> words(List<TextChar> chars) {
        List<String> out = new ArrayList<>();
        for (TextLine line : PdfTextExtractor.buildLines(chars)) {
            for (TextWord word : line.words()) out.add(word.text());
        }
        return out;
    }
}
