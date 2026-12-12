package stirling.software.jpdfium.text;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VerticalLinesTest {

    private static TextChar ch(int i, int cp, float x, float y) {
        return new TextChar(i, cp, x, y, 20, 20, "Test", 24);
    }

    private static List<TextChar> column(int startIdx, String s, float x, float yTop, boolean downward) {
        List<TextChar> out = new ArrayList<>();
        int[] cps = s.codePoints().toArray();
        for (int i = 0; i < cps.length; i++) {
            out.add(ch(startIdx + i, cps[i], x, downward ? yTop - i * 26 : yTop + i * 26));
        }
        return out;
    }

    @Test
    void verticalColumnIsOneLine() {
        var chars = column(0, "縦書きのテスト", 480, 720, true);
        var lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size());
        assertEquals("縦書きのテスト", lines.getFirst().text());
    }

    @Test
    void twoColumnsKeepReadingOrder() {
        List<TextChar> chars = new ArrayList<>(column(0, "縦書きのテ", 480, 720, true));
        chars.addAll(column(5, "スト123", 440, 720, true));
        var lines = PdfTextExtractor.buildLines(chars);
        assertEquals(2, lines.size());
        assertEquals("縦書きのテ", lines.get(0).text());
        assertEquals("スト123", lines.get(1).text());
    }

    @Test
    void rotatedLineGoingUpIsOneLine() {
        var chars = column(0, "日本語のテキストです", 180, 150, false);
        var lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size());
        assertEquals("日本語のテキストです", lines.getFirst().text());
    }

    @Test
    void mongolianColumnIsOneLine() {
        var chars = column(0, "ᠮᠣᠩᠭᠣᠯᠪᠢᠴᠢᠭ", 300, 720, true);
        var lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size());
        assertEquals("ᠮᠣᠩᠭᠣᠯᠪᠢᠴᠢᠭ", lines.getFirst().text());
    }

    @Test
    void horizontalCjkLinesUnchanged() {
        List<TextChar> chars = new ArrayList<>();
        String first = "日本語のテキストです";
        int[] cps = first.codePoints().toArray();
        for (int i = 0; i < cps.length; i++) chars.add(ch(i, cps[i], 72 + i * 24, 720));
        int[] cps2 = "縦書きのテスト123".codePoints().toArray();
        for (int i = 0; i < cps2.length; i++) chars.add(ch(10 + i, cps2[i], 72 + i * 24, 680));
        var lines = PdfTextExtractor.buildLines(chars);
        assertEquals(2, lines.size());
        assertEquals(first, lines.get(0).text());
        assertEquals("縦書きのテスト123", lines.get(1).text());
    }

    @Test
    void twoCharStackIsNotAColumn() {
        var chars = column(0, "日本", 300, 720, true);
        var lines = PdfTextExtractor.buildLines(chars);
        assertEquals(2, lines.size());
    }

    @Test
    void syntheticSeparatorsDoNotBreakColumn() {
        List<TextChar> chars = new ArrayList<>(column(0, "縦書きの", 480, 720, true));
        chars.add(new TextChar(4, 13, 504, 616, 0, 0, "", 1));
        chars.add(new TextChar(5, 10, 504, 616, 0, 0, "", 1));
        chars.addAll(column(6, "テスト123", 480, 616, true).stream()
                .map(c -> new TextChar(c.index() + 2, c.unicode(), c.x(), c.y(), c.width(), c.height(),
                        c.fontName(), c.fontSize()))
                .toList());
        var lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size());
        assertEquals("縦書きの テスト123", lines.getFirst().text());
    }
}
