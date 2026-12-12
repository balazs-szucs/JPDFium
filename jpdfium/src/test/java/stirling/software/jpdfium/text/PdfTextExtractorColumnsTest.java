package stirling.software.jpdfium.text;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/* Reading order for two-column pages whose rows are drawn left then right on each baseline: the columns are read one after the other instead of alternating line by line. Pure geometry, so these tests need no native library. */
class PdfTextExtractorColumnsTest {

    private static final float CHAR_W = 5f;
    private static final float CHAR_H = 9f;

    @Test
    void rowInterleavedColumnsReadColumnByColumn() {
        List<TextChar> chars = new ArrayList<>();
        int index = 0;
        for (int i = 0; i < 6; i++) {
            index = word(chars, index, 72f, 100f + i * 14f, "L" + i);
            word(chars, index, 323f, 100f + i * 14f, "R" + i);
            index = chars.size();
        }
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(
                List.of("L0", "L1", "L2", "L3", "L4", "L5", "R0", "R1", "R2", "R3", "R4", "R5"),
                texts(lines));
    }

    @Test
    void columnMajorInputKeepsItsOrder() {
        List<TextChar> chars = new ArrayList<>();
        int index = 0;
        for (int i = 0; i < 6; i++) {
            index = word(chars, index, 72f, 100f + i * 14f, "L" + i);
        }
        for (int i = 0; i < 6; i++) {
            index = word(chars, index, 323f, 100f + i * 14f, "R" + i);
        }
        assertEquals(
                List.of("L0", "L1", "L2", "L3", "L4", "L5", "R0", "R1", "R2", "R3", "R4", "R5"),
                texts(PdfTextExtractor.buildLines(chars)));
    }

    @Test
    void narrowGutterColumnsReadColumnByColumn() {
        List<TextChar> chars = new ArrayList<>();
        int index = 0;
        for (int i = 0; i < 4; i++) {
            String left = "Left" + i + "x".repeat(18);
            index = word(chars, index, 72f, 100f + i * 14f, left);
            index = word(chars, index, 72f + left.length() * CHAR_W + 11f, 100f + i * 14f, "Right" + i);
        }
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            expected.add("Left" + i + "x".repeat(18));
        }
        for (int i = 0; i < 4; i++) {
            expected.add("Right" + i);
        }
        assertEquals(expected, texts(PdfTextExtractor.buildLines(chars)));
    }

    @Test
    void fullWidthHeaderStaysBeforeTheColumns() {
        List<TextChar> chars = new ArrayList<>();
        int index = word(chars, 0, 72f, 60f, "Head");
        for (int i = 0; i < 5; i++) {
            index = word(chars, index, 72f, 100f + i * 14f, "L" + i);
            index = word(chars, index, 323f, 100f + i * 14f, "R" + i);
        }
        assertEquals(
                List.of("Head", "L0", "L1", "L2", "L3", "L4", "R0", "R1", "R2", "R3", "R4"),
                texts(PdfTextExtractor.buildLines(chars)));
    }

    @Test
    void singleColumnKeepsInputOrder() {
        List<TextChar> chars = new ArrayList<>();
        int index = word(chars, 0, 72f, 120f, "Second");
        index = word(chars, index, 72f, 100f, "First");
        index = word(chars, index, 72f, 140f, "Third");
        assertEquals(List.of("Second", "First", "Third"), texts(PdfTextExtractor.buildLines(chars)));
    }

    private static List<String> texts(List<TextLine> lines) {
        List<String> out = new ArrayList<>(lines.size());
        for (TextLine line : lines) {
            out.add(line.text());
        }
        return out;
    }

    private static int word(List<TextChar> chars, int index, float x, float y, String text) {
        for (int i = 0; i < text.length(); i++) {
            chars.add(new TextChar(index++, text.charAt(i), x + i * CHAR_W, y, CHAR_W, CHAR_H, "Arial", 9f));
        }
        return index;
    }
}
