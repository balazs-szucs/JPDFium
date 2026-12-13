package stirling.software.jpdfium.text;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfRenderer;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Type3 glyph spacing in extraction and rendering.
 *
 * <p>Synth trio in {@code synth/type3-spacing/}: {@code kern.pdf} (TJ kerning,
 * Tc/Tw/Tz against a Type3 whose CharProc {@code wx} deliberately disagrees
 * with /Widths, plus a d1 colour glyph), {@code bbox-lines.pdf} (CharProcs
 * with exotic tight boxes: deep descender, overshoot, tall glyph, leading
 * space) and {@code widths.pdf} (three Type3 fonts: /Widths covering only
 * the first code, FontMatrix 0.01, and /WMode 1 with wy-bearing CharProcs).
 * Expected plain text for each PDF is in the sibling {@code .txt} file;
 * see the README there for the MuPDF comparison behind every value.
 *
 * <p>Headline behaviours pinned here (all probed against MuPDF 1.28):
 * advance comes from /Widths scaled by FontMatrix at every font size:
 * CharProc wx/wy do not move glyphs when /Widths covers the code; TJ/Tc/Tw/Tz
 * apply in thousandths of an em exactly as for simple fonts; and tight
 * CharProc boxes must not shred lines in {@link PdfTextExtractor#buildLines}.
 */
class Type3SpacingSynthTest {

    // ---------- integration: synth trio plain text ----------

    @Test
    void synthKernPdfExtractsExpectedPlainText() throws Exception {
        assertPlainText("kern");
    }

    @Test
    void synthBboxLinesPdfExtractsExpectedPlainText() throws Exception {
        assertPlainText("bbox-lines");
    }

    @Test
    void synthWidthsPdfExtractsExpectedPlainText() throws Exception {
        assertPlainText("widths");
    }

    private static void assertPlainText(String name) throws Exception {
        byte[] pdf = resource("/synth/type3-spacing/" + name + ".pdf");
        String expected = new String(resource("/synth/type3-spacing/" + name + ".txt"),
                StandardCharsets.UTF_8).stripTrailing();
        String actual;
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            actual = PdfTextExtractor.extractPage(doc, 0).plainText();
        }
        assertEquals(expected.replace("\r\n", "\n"), actual.replace("\r\n", "\n"), name);
    }

    private static byte[] resource(String path) throws Exception {
        try (InputStream in = Type3SpacingSynthTest.class.getResourceAsStream(path)) {
            assertNotNull(in, path + " missing from test resources");
            return in.readAllBytes();
        }
    }

    // ---------- integration: kern.pdf positions (MuPDF-equal origins) ----------

    @Test
    void kernOriginsFollowWidthsNotCharProcWx() throws Exception {
        // /Widths is uniformly 1000 while CharProc wx is A600 B400 C800 D500:
        // every engine advances by Widths (20pt at 20pt), never by wx.
        List<TextChar> chars = charsOf("kern.pdf");
        assertEquals(List.of(100f, 120f, 140f, 160f), xsAtY(chars, 700f));
    }

    @Test
    void kernTjAdjustmentsMoveOriginsByThousandthsOfEm() throws Exception {
        List<TextChar> chars = charsOf("kern.pdf");
        // [(A)-200(B)-200(A)-200(B)] TJ loosens by 0.2em = 4pt per pair.
        assertEquals(List.of(100f, 124f, 148f, 172f), xsAtY(chars, 650f));
        // [(A)300(B)300(A)300(B)] TJ tightens by 0.3em = 6pt per pair.
        assertEquals(List.of(100f, 114f, 128f, 142f), xsAtY(chars, 600f));
    }

    @Test
    void kernTcTwTzApplyToType3Glyphs() throws Exception {
        List<TextChar> chars = charsOf("kern.pdf");
        // 10 Tw on a real space glyph: 20pt advance + 10pt word spacing.
        assertEquals(List.of(100f, 150f), xsAtY(chars, 500f));
        // 5 Tc adds 5pt after every glyph (the d1 B included).
        assertEquals(List.of(100f, 125f, 150f, 175f), xsAtY(chars, 450f));
        // Tz scales the advance (and the ink) horizontally.
        assertEquals(List.of(100f, 110f, 120f, 130f), xsAtY(chars, 400f));
        assertEquals(List.of(100f, 140f, 180f, 220f), xsAtY(chars, 350f));
    }

    @Test
    void kernTJWordGapsSplitWordsButTightKernDoesNot() throws Exception {
        byte[] pdf = resource("/synth/type3-spacing/kern.pdf");
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            List<TextLine> lines = PdfTextExtractor.extractPage(doc, 0).lines();
            assertEquals(List.of("ABAB"), wordsOf(lines.get(0)));
            assertEquals(List.of("A", "B", "A", "B"), wordsOf(lines.get(1)));
            assertEquals(List.of("ABAB"), wordsOf(lines.get(2)));
            assertEquals(List.of("A", "B"), wordsOf(lines.get(4)));
            assertEquals(List.of("AB", "C"), wordsOf(lines.get(8)));
            assertEquals(List.of("AB", "C"), wordsOf(lines.get(9)));
        }
    }

    // ---------- integration: kern.pdf rendering ----------

    @Test
    void kernRenderInkRunsMatchMuPdf() throws Exception {
        byte[] pdf = resource("/synth/type3-spacing/kern.pdf");
        BufferedImage img;
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            img = new PdfRenderer(doc).renderImageWithDPI(0, 72);
        }
        // Ink runs per text band (72dpi: 1pt = 1px), probed identically from
        // MuPDF's pixmap. TJ -200 shifts B ink +4px; TJ +300 shifts it -6px.
        assertEquals("[100-109][120-125][140-149][160-165]", inkRuns(img, 700f));
        assertEquals("[100-109][124-129][148-157][172-177]", inkRuns(img, 650f));
        assertEquals("[100-109][114-119][128-137][142-147]", inkRuns(img, 600f));
        assertEquals("[100-104][110-112][120-124][130-132]", inkRuns(img, 400f));
        assertEquals("[100-119][140-151][180-199][220-231]", inkRuns(img, 350f));
    }

    @Test
    void d1ColourGlyphRendersWithInheritedColourInPdfiumAndMuPdf() throws Exception {
        // The d1 CharProc sets `1 0 0 rg`; PDFium (and MuPDF, and Ghostscript
        // in probes) render the glyph in the inherited black instead. Pinned
        // as current engine behaviour (see README). Spacing is unaffected.
        byte[] pdf = resource("/synth/type3-spacing/kern.pdf");
        BufferedImage img;
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            img = new PdfRenderer(doc).renderImageWithDPI(0, 72);
        }
        int bCentre = img.getRGB(122, 792 - 707) & 0xFFFFFF;
        assertEquals(0, bCentre, "d1 glyph centre pixel");
        int aCentre = img.getRGB(105, 792 - 707) & 0xFFFFFF;
        assertEquals(0, aCentre, "d0 glyph centre pixel");
    }

    // ---------- integration: widths.pdf fallback & matrix behaviour ----------

    @Test
    void missingWidthsEntriesFallBackToCharProcAdvanceInPdfium() throws Exception {
        // /T3S Widths covers only code 65 (A=600). MuPDF collapses B/C/D to
        // zero advance; PDFium falls back per glyph: d1 B by wx (400 -> 8pt),
        // d0 C/D by CharProc bbox width (700 -> 14pt, 400 -> 8pt).
        List<TextChar> chars = charsOf("widths.pdf");
        assertEquals(List.of(100f, 112f, 120f, 134f, 142f, 154f, 162f, 176f), xsAtY(chars, 700f));
    }

    @Test
    void fontMatrixScalesWidthsAdvanceInBothEngines() throws Exception {
        // /T3M FontMatrix 0.01 with em-scale Widths 600/400/800/500:
        // advance = Widths * FontMatrix * fontsize = 120/80/160pt: MuPDF
        // and PDFium agree exactly, so glyphs spread far beyond their ink.
        List<TextChar> chars = charsOf("widths.pdf");
        assertEquals(List.of(100f, 220f, 300f, 460f), xsAtY(chars, 550f));
    }

    @Test
    void wModeOneType3StillLaysOutHorizontallyByWidths() throws Exception {
        // /T3V carries /WMode 1 and wy in its CharProcs; neither MuPDF nor
        // PDFium turns it vertical: both advance horizontally by /Widths.
        List<TextChar> chars = charsOf("widths.pdf");
        assertEquals(List.of(100f, 120f, 140f, 160f), xsAtY(chars, 350f));
        assertEquals(List.of(100f, 124f), xsAtY(chars, 300f));
    }

    // ---------- unit: buildLines with exotic tight boxes ----------

    @Test
    void descenderAndOvershootGlyphsStayOnLine() {
        List<TextChar> chars = List.of(
                glyph('A', 0f, 700f, 10f, 14f),
                glyph('G', 12f, 688f, 10f, 14f),
                glyph('Q', 24f, 696f, 14f, 22f),
                glyph('A', 40f, 700f, 10f, 14f),
                glyph('T', 52f, 700f, 10f, 28f));
        assertEquals(1, PdfTextExtractor.buildLines(chars).size());
        assertEquals("AGQAT", PdfTextExtractor.buildLines(chars).getFirst().text());
    }

    @Test
    void alternatingDescenderBaselineGlyphsStayOnLine() {
        List<TextChar> chars = new ArrayList<>();
        float x = 0f;
        for (char c : "GAGA".toCharArray()) {
            float y = c == 'G' ? 688f : 700f;
            chars.add(glyph(c, x, y, 10f, 14f));
            x += 12f;
        }
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size());
        assertEquals("GAGA", lines.getFirst().text());
    }

    @Test
    void leadingSpaceGlyphDoesNotSplitLine() {
        List<TextChar> chars = List.of(
                glyph(' ', 0f, 600f, 5f, 0.02f),
                glyph('A', 5f, 600f, 10f, 14f),
                glyph(' ', 17f, 600f, 5f, 0.02f),
                glyph('G', 22f, 588f, 10f, 14f));
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size());
        assertEquals(List.of("A", "G"), wordsOf(lines.getFirst()));
    }

    @Test
    void tightLeadingStillSplitsLines() {
        // Touching boxes (next top == prev bottom) do not overlap strictly,
        // and the bottoms are a full line apart: two lines.
        List<TextChar> chars = List.of(
                glyph('A', 0f, 700f, 10f, 14f),
                glyph('B', 0f, 686f, 10f, 14f));
        assertEquals(2, PdfTextExtractor.buildLines(chars).size());
    }

    @Test
    void disjointBoxesJoinByBottomProximity() {
        // Period + accent: boxes disjoint, bottoms within the line threshold.
        List<TextChar> chars = List.of(
                glyph('A', 0f, 700f, 10f, 14f),
                glyph('.', 12f, 700f, 2f, 2f),
                glyph('\'', 16f, 703f, 4f, 4f));
        assertEquals(1, PdfTextExtractor.buildLines(chars).size());
    }

    @Test
    void syntheticNewlineJoinsPreviousLineThenNextLineSplits() {
        List<TextChar> chars = List.of(
                glyph('A', 0f, 700f, 10f, 14f),
                new TextChar(1, '\n', 12f, 700f, 0f, 0f, "", 1f),
                glyph('B', 0f, 650f, 10f, 14f));
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(2, lines.size());
        assertEquals("A", lines.get(0).text());
        assertEquals("B", lines.get(1).text());
    }

    // ---------- helpers ----------

    private static TextChar glyph(char c, float x, float y, float w, float h) {
        return new TextChar(0, c, x, y, w, h, "Type3", 20f);
    }

    private static List<TextChar> charsOf(String pdfName) throws Exception {
        byte[] pdf = resource("/synth/type3-spacing/" + pdfName);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            return PdfTextExtractor.extractPage(doc, 0).chars();
        }
    }

    /** X positions of glyph chars (origin + tight-box left is x) at an exact baseline-bottom y. */
    private static List<Float> xsAtY(List<TextChar> chars, float y) {
        List<Float> xs = new ArrayList<>();
        for (TextChar c : chars) {
            if (c.y() == y && !c.isWhitespace()) {
                xs.add(c.x());
            }
        }
        return xs;
    }

    private static List<String> wordsOf(TextLine line) {
        return line.words().stream().map(TextWord::text).toList();
    }

    /** Non-white ink runs in the 14pt-tall band above baseline y (72dpi). */
    private static String inkRuns(BufferedImage img, float baselineY) {
        int top = Math.round(img.getHeight() - (baselineY + 14));
        int bot = Math.round(img.getHeight() - baselineY);
        StringBuilder sb = new StringBuilder();
        int runStart = -1;
        for (int x = 0; x < img.getWidth(); x++) {
            boolean ink = false;
            for (int yy = top; yy < bot && yy < img.getHeight() && !ink; yy++) {
                ink = (img.getRGB(x, yy) & 0xFFFFFF) != 0xFFFFFF;
            }
            if (ink && runStart < 0) {
                runStart = x;
            } else if (!ink && runStart >= 0) {
                sb.append('[').append(runStart).append('-').append(x - 1).append(']');
                runStart = -1;
            }
        }
        if (runStart >= 0) {
            sb.append('[').append(runStart).append('-').append(img.getWidth() - 1).append(']');
        }
        return sb.toString();
    }
}
