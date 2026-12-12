package stirling.software.jpdfium.text;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PdfTextExtractorLineBuildTest {

    private static TextChar ch(int idx, int cp, float x, float y, float w, float h) {
        return new TextChar(idx, cp, x, y, w, h, "Helvetica", 12f);
    }

    private static List<TextChar> alongBaseline(int n, double angleDeg, float step, float x0, float y0) {
        double a = Math.toRadians(angleDeg);
        double ca = Math.abs(Math.cos(a)), sa = Math.abs(Math.sin(a));
        float w = (float) (7 * ca + 12 * sa);
        float h = (float) (7 * sa + 12 * ca);
        List<TextChar> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            float cx = x0 + (float) (i * step * Math.cos(a));
            float cy = y0 + (float) (i * step * Math.sin(a));
            out.add(ch(i, 'A' + (i % 26), cx - w / 2, cy - h / 2, w, h));
        }
        return out;
    }

    @Test
    void rotated45BaselineStaysOneLine() {
        List<TextLine> lines = PdfTextExtractor.buildLines(alongBaseline(10, 45, 12f, 150f, 400f));
        assertEquals(1, lines.size(), "45-degree baseline must be one line, got " + lines.size());
        assertEquals(10, lines.getFirst().words().stream().mapToInt(w -> w.chars().size()).sum());
    }

    @Test
    void vertical90BaselineStaysOneLine() {
        List<TextLine> lines = PdfTextExtractor.buildLines(alongBaseline(10, 90, 7f, 300f, 200f));
        assertEquals(1, lines.size(), "90-degree baseline must be one line, got " + lines.size());
    }

    @Test
    void rotatedMinus30TwoLinesStaySeparate() {
        List<TextChar> chars = new ArrayList<>(alongBaseline(6, -30, 7f, 150f, 600f));
        double a = Math.toRadians(-30);
        chars.addAll(alongBaseline(6, -30, 7f, (float) (150 + 18 * -Math.sin(a)), (float) (600 + 18 * Math.cos(a)))
                .stream().map(c -> ch(c.index() + 6, c.unicode(), c.x(), c.y(), c.width(), c.height())).toList());
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(2, lines.size(), "two rotated lines 18pt apart must stay separate, got " + lines.size());
    }

    @Test
    void twoHorizontalLinesStaySeparate() {
        List<TextChar> chars = new ArrayList<>();
        for (int i = 0; i < 5; i++) chars.add(ch(i, 'a', 72 + i * 7, 700, 6, 9));
        for (int i = 0; i < 5; i++) chars.add(ch(5 + i, 'b', 72 + i * 7, 680, 6, 9));
        assertEquals(2, PdfTextExtractor.buildLines(chars).size());
    }

    @Test
    void staircaseDriftStaysOneLine() {
        List<TextChar> chars = new ArrayList<>();
        for (int i = 0; i < 14; i++) chars.add(ch(i, 'a', 72 + i * 6.7f, 720 - i * 1.2f, 6, 9));
        assertEquals(1, PdfTextExtractor.buildLines(chars).size(),
                "gradual baseline drift (1.2pt/char) is one visual line");
    }

    @Test
    void superscriptStaysInLine() {
        List<TextChar> chars = new ArrayList<>();
        for (int i = 0; i < 4; i++) chars.add(ch(i, 'a', 72 + i * 7, 700, 6, 12));
        chars.add(ch(4, '2', 100, 705, 4, 8));
        chars.add(ch(5, 'b', 104, 700, 6, 12));
        assertEquals(1, PdfTextExtractor.buildLines(chars).size());
    }

    @Test
    void zeroBoxCharsDoNotBreakLinesOrPoisonBBox() {
        List<TextChar> chars = new ArrayList<>();
        for (int i = 0; i < 5; i++) chars.add(ch(i, 'a', 72 + i * 7, 700, 6, 9));
        chars.add(ch(5, '\r', 0, 0, 0, 0));
        chars.add(ch(6, '\n', 0, 0, 0, 0));
        for (int i = 0; i < 5; i++) chars.add(ch(7 + i, 'b', 72 + i * 7, 680, 6, 9));
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(2, lines.size(), "zero-box chars must not create/break lines, got " + lines.size());
        TextLine first = lines.getFirst();
        assertEquals(72f, first.x(), 0.01f, "line bbox must ignore zero-box chars");
        assertEquals(700f, first.y(), 0.01f);
        assertEquals(34f, first.width(), 0.01f);
        assertEquals(9f, first.height(), 0.01f);
    }

    @Test
    void zeroHeightFirstCharDoesNotShatterLine() {
        List<TextChar> chars = new ArrayList<>();
        chars.add(ch(0, ' ', 0, 0, 0, 0));
        for (int i = 0; i < 5; i++) chars.add(ch(i + 1, 'a', 80 + i * 7, 700, 6, 9));
        assertEquals(1, PdfTextExtractor.buildLines(chars).size());
    }

    @Test
    void trackedTextSplitsIntoWords() {
        List<TextChar> chars = new ArrayList<>();
        for (int i = 0; i < 5; i++) chars.add(ch(i, 'A' + i, 72 + i * 14, 700, 7, 9));
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size());
        assertEquals(5, lines.getFirst().words().size(),
                "0.5em+ gaps with no space glyph must split words, got " + lines.getFirst().words());
    }

    @Test
    void tightKerningDoesNotSplitWord() {
        List<TextChar> chars = new ArrayList<>();
        chars.add(ch(0, 'l', 72, 700, 1.06f, 9));
        chars.add(ch(1, 'l', 72 + 1.06f + 2.57f, 700, 1.06f, 9));
        chars.add(ch(2, 'o', 72 + 1.06f + 2.57f + 1.06f + 1.2f, 700, 6, 9));
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertTrue(lines.getFirst().words().size() == 1,
                "kern gaps <=0.25em must not split, got " + lines.getFirst().words());
    }

    @Test
    void crLfSeparatedTightLinesStaySeparate() {
        List<TextChar> chars = new ArrayList<>();
        for (int i = 0; i < 5; i++) chars.add(ch(i, 'a', 72 + i * 7, 720, 6, 8.62f));
        chars.add(ch(5, '\r', 110, 720, 0, 0));
        chars.add(ch(6, '\n', 110, 720, 0, 0));
        for (int i = 0; i < 5; i++) chars.add(ch(7 + i, 'b', 72 + i * 7, 714, 6, 8.62f));
        assertEquals(2, PdfTextExtractor.buildLines(chars).size());
    }

    @Test
    void crLfSameBaselineContinuationStaysOneLine() {
        List<TextChar> chars = new ArrayList<>();
        for (int i = 0; i < 4; i++) chars.add(ch(i, 'a', 72 + i * 7, 720, 6, 8.62f));
        chars.add(ch(4, '\r', 100, 720, 0, 0));
        chars.add(ch(5, '\n', 100, 720, 0, 0));
        for (int i = 0; i < 4; i++) chars.add(ch(6 + i, 'b', 120 + i * 7, 720, 6, 8.62f));
        assertEquals(1, PdfTextExtractor.buildLines(chars).size(),
                "CR/LF with zero perpendicular offset is a same-baseline continuation");
    }

    @Test
    void rotatedGeometricGapSplitsWordsNotLine() {
        List<TextChar> chars = new ArrayList<>(alongBaseline(4, 45, 7f, 150f, 400f));
        chars.addAll(alongBaseline(4, 45, 7f, 150f + 4 * 7 + 28, 400f + 4 * 7 + 28)
                .stream().map(c -> ch(c.index() + 4, c.unicode(), c.x(), c.y(), c.width(), c.height())).toList());
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size(), "same rotated baseline with a word gap is one line");
        assertEquals(2, lines.getFirst().words().size(),
                "28pt along-baseline gap with no space glyph must split words");
    }
}
