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
 * CIDFont vertical metrics (W2/DW2) and vertical kerning in text
 * extraction for vertical writing (Identity-V).
 *
 * <p>The synth trio under {@code synth/cid-vmetrics/} is a non-embedded
 * Type0/CIDFontType2 font whose glyph origins come from the PDF metrics, not
 * from outlines: W2 format 1 entries with distinct vertical advances,
 * W2 format 2 range entries, a CID with no W2 entry (DW2 default), and a TJ
 * adjustment in vertical mode. Expected advances at 20pt:
 * column x=520 steps -16pt (w1y=-800) then -24pt (w1y=-1200; the third glyph
 * itself falls back to DW2 w1y=-1000 for any following glyph);
 * column x=470 steps -16pt (format 1 for that column's first CID) then
 * -20pt (format 2, w1y=-1000);
 * column x=420 is the same glyphs as x=520 but with TJ 250 between glyphs
 * 2 and 3, which loosens that step to -29pt.
 *
 * <p>The W2 displacement vectors (vx) are deliberately varied per entry
 * (300/350/320): with the pinned PDFium build, a non-embedded vertical font
 * whose W2 entries all carry the same vx (in particular the textbook
 * default vx=500) loses whole text objects at text-page insertion. That is
 * an upstream substitute-font quirk, documented in the trio README; the
 * advances under test here (w1y and DW2) are unaffected by it.
 *
 * <p>PDFium already positions vertical glyphs from W2/DW2/TJ (verified
 * against MuPDF on the probe PDF, including the TJ/Tc signs); the Java
 * extractor grouped purely by y proximity, shredding every column into
 * per-glyph lines. These tests pin the column grouping and the spacings.
 */
class CidVerticalMetricsSynthTest {

    // ---------- integration: synth trio ----------

    @Test
    void synthVerticalCidPdfExtractsColumnsAsSingleLines() throws Exception {
        byte[] pdf;
        String expected;
        try (InputStream in = CidVerticalMetricsSynthTest.class.getResourceAsStream("/synth/cid-vmetrics/input.pdf")) {
            assertNotNull(in, "synth/cid-vmetrics/input.pdf missing from test resources");
            pdf = in.readAllBytes();
        }
        try (InputStream in = CidVerticalMetricsSynthTest.class.getResourceAsStream("/synth/cid-vmetrics/output.txt")) {
            assertNotNull(in, "synth/cid-vmetrics/output.txt missing from test resources");
            expected = new String(in.readAllBytes(), StandardCharsets.UTF_8).stripTrailing();
        }
        PageText pageText;
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            pageText = PdfTextExtractor.extractPage(doc, 0);
        }
        assertEquals(expected.replace("\r\n", "\n"), pageText.plainText().replace("\r\n", "\n"));

        // One horizontal control line plus three vertical columns, in the
        // order PDFium returns the chars (left to right by box).
        assertEquals(4, pageText.lineCount());
        assertEquals(List.of("日本語", "日本語", "テスト", "日本語"),
                pageText.lines().stream().map(TextLine::text).toList());
        for (TextLine line : pageText.lines()) {
            assertEquals(1, line.words().size(), "line should be a single word: " + line.text());
        }
    }

    @Test
    void verticalAdvancesFollowW2Dw2AndTj() throws Exception {
        byte[] pdf;
        try (InputStream in = CidVerticalMetricsSynthTest.class.getResourceAsStream("/synth/cid-vmetrics/input.pdf")) {
            assertNotNull(in, "synth/cid-vmetrics/input.pdf missing from test resources");
            pdf = in.readAllBytes();
        }
        List<TextChar> chars;
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            chars = PdfTextExtractor.extractPage(doc, 0).chars();
        }
        // W2 format 1 advances (x=520 column, box lefts roughly 489..498).
        List<TextChar> format1 = column(chars, 480f, 520f);
        assertEquals(3, format1.size());
        assertStep(format1.get(0), format1.get(1), -16.0f);   // CID1 w1y=-800 at 20pt
        assertStep(format1.get(1), format1.get(2), -24.0f);   // CID2 w1y=-1200 at 20pt

        // Mixed entry forms (x=470 column): CID4 is W2 format 1, CID5..6 are
        // the format 2 range; the step into CID6 uses CID5's format 2 w1y.
        List<TextChar> format2 = column(chars, 430f, 470f);
        assertEquals(3, format2.size());
        assertStep(format2.get(0), format2.get(1), -16.0f);   // CID4 w1y=-800
        assertStep(format2.get(1), format2.get(2), -20.0f);   // range w1y=-1000

        // TJ 250 in vertical mode loosens the advance by 250/1000em = 5pt.
        List<TextChar> tj = column(chars, 380f, 430f);
        assertEquals(3, tj.size());
        assertStep(tj.get(0), tj.get(1), -16.0f);
        assertStep(tj.get(1), tj.get(2), -29.0f);             // -24pt advance, -5pt TJ
    }

    private static List<TextChar> column(List<TextChar> chars, float minX, float maxX) {
        List<TextChar> out = new ArrayList<>();
        for (TextChar c : chars) {
            if (c.unicode() >= 0x3000 && c.x() >= minX && c.x() <= maxX) out.add(c);
        }
        return out;
    }

    private static void assertStep(TextChar from, TextChar to, float expectedDy) {
        assertEquals(expectedDy, to.y() - from.y(), 0.8f,
                () -> "y step " + from.toText() + " -> " + to.toText());
    }

    // ---------- unit: vertical line/word grouping ----------

    @Test
    void verticalColumnFormsOneLineTopToBottom() {
        List<TextChar> chars = new ArrayList<>();
        float y = 700f;
        for (char c : "日本語".toCharArray()) {
            chars.add(glyph(c, 500f, y, 18f, 18f, 20f));
            y -= 20f;
        }
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size());
        assertEquals("日本語", lines.get(0).text());
        assertEquals(58f, lines.get(0).height(), 0.1f);
    }

    @Test
    void tightVerticalAdvanceStillFormsOneLine() {
        // Advance of 0.35em (small w1y, or a tight TJ kern): still a column.
        List<TextChar> chars = List.of(
                glyph('日', 500f, 700f, 18f, 18f, 20f),
                glyph('本', 500f, 693f, 18f, 18f, 20f),
                glyph('語', 500f, 686f, 18f, 18f, 20f));
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size());
        assertEquals("日本語", lines.get(0).text());
    }

    @Test
    void upwardVerticalColumnFormsOneLine() {
        // Bottom-to-top vertical text (rotated Latin labels): y increases.
        List<TextChar> chars = List.of(
                glyph('A', 500f, 700f, 10f, 12f, 12f),
                glyph('B', 500f, 712f, 10f, 12f, 12f),
                glyph('C', 500f, 724f, 10f, 12f, 12f));
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size());
        assertEquals("ABC", lines.get(0).text());
    }

    @Test
    void secondColumnStartsANewLine() {
        List<TextChar> chars = new ArrayList<>();
        float y = 700f;
        for (char c : "日本語".toCharArray()) {
            chars.add(glyph(c, 520f, y, 18f, 18f, 20f));
            y -= 20f;
        }
        y = 700f;
        for (char c : "テスト".toCharArray()) {
            chars.add(glyph(c, 480f, y, 18f, 18f, 20f));
            y -= 20f;
        }
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(2, lines.size());
        assertEquals("日本語", lines.get(0).text());
        assertEquals("テスト", lines.get(1).text());
    }

    @Test
    void syntheticSpaceInsideVerticalColumnDoesNotSplitWord() {
        List<TextChar> chars = List.of(
                glyph('日', 500f, 700f, 18f, 18f, 20f),
                glyph('本', 500f, 680f, 18f, 18f, 20f),
                new TextChar(0, ' ', 500f, 645f, 0f, 0f, "FakeCJK-V", 20f),
                glyph('語', 500f, 645f, 18f, 18f, 20f));
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size());
        assertEquals(1, lines.get(0).words().size());
        assertEquals("日本語", lines.get(0).text());
    }

    @Test
    void drawnSpaceInsideVerticalColumnStillSplitsWords() {
        List<TextChar> chars = List.of(
                glyph('日', 500f, 700f, 18f, 18f, 20f),
                new TextChar(0, ' ', 500f, 680f, 10f, 10f, "FakeCJK-V", 20f),
                glyph('本', 500f, 660f, 18f, 18f, 20f));
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size());
        assertEquals(List.of("日", "本"),
                lines.get(0).words().stream().map(TextWord::text).toList());
    }

    @Test
    void horizontalLinesAreUnchanged() {
        List<TextChar> chars = new ArrayList<>();
        float x = 100f;
        for (char c : "HELLO".toCharArray()) {
            chars.add(glyph(c, x, 700f, 10f, 12f, 12f));
            x += 12f;
        }
        x = 100f;
        for (char c : "WORLD".toCharArray()) {
            chars.add(glyph(c, x, 680f, 10f, 12f, 12f));
            x += 12f;
        }
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(2, lines.size());
        assertEquals("HELLO", lines.get(0).text());
        assertEquals("WORLD", lines.get(1).text());
    }

    @Test
    void superscriptOffsetIsNotAVerticalStep() {
        // Raised glyph: y offset smaller than the x advance to it.
        List<TextChar> chars = List.of(
                glyph('a', 100f, 700f, 10f, 12f, 12f),
                glyph('2', 112f, 706f, 6f, 8f, 8f),
                glyph('b', 120f, 700f, 10f, 12f, 12f));
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).text().contains("a2b"));
    }

    private static TextChar glyph(char c, float x, float y, float w, float h, float size) {
        return new TextChar(0, c, x, y, w, h, "FakeCJK-V", size);
    }
}
