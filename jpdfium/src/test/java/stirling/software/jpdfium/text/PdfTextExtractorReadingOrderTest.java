package stirling.software.jpdfium.text;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.util.Matrix;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Reading-order / line-grouping tests for {@link PdfTextExtractor#buildLines}.
 *
 * <p>The pure unit tests construct character boxes directly (native order
 * is the list order, mirroring what PDFium returns for the synthetic
 * layouts named in each test). The integration tests build the same
 * layouts with PDFBox and run the real native extractor, comparing
 * against the order MuPDF's stext device produces geometrically
 * (top-to-bottom, and column-major for genuine two-column prose).
 */
class PdfTextExtractorReadingOrderTest {

    private static final float ADV = 6.5f;
    private static final float H = 8f;
    private static final float SIZE = 12f;

    private static TextChar ch(int index, int unicode, float x, float y, float w, float h) {
        return new TextChar(index, unicode, x, y, w, h, "Helvetica", SIZE);
    }

    /** Appends a horizontal line of text starting at (x, y); spaces included. */
    private static void appendLine(List<TextChar> out, String text, float x, float y) {
        float cx = x;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            float w = c == ' ' ? 3f : 6f;
            out.add(ch(out.size(), c, cx, y, w, H));
            cx += ADV;
        }
    }

    private static List<String> lineTexts(List<TextChar> chars) {
        return PdfTextExtractor.buildLines(chars).stream().map(TextLine::text).toList();
    }

    @Test
    void twoColumnInterleavedStreamReadsColumnMajor() {
        List<TextChar> chars = new ArrayList<>();
        String[] left = {"LEFT1 alpha beta gamma", "LEFT2 alpha beta gamma", "LEFT3 alpha beta gamma"};
        String[] right = {"RIGHT1 delta epsilon zeta", "RIGHT2 delta epsilon zeta", "RIGHT3 delta epsilon zeta"};
        for (int i = 0; i < 3; i++) {
            float y = 600f - i * 20f;
            appendLine(chars, left[i], 72f, y);
            appendLine(chars, right[i], 330f, y);
        }
        assertEquals(List.of(left[0], left[1], left[2], right[0], right[1], right[2]), lineTexts(chars));
    }

    @Test
    void twoColumnRightColumnFirstInStreamStillReadsLeftFirst() {
        List<TextChar> chars = new ArrayList<>();
        String[] left = {"LEFT1 alpha beta gamma", "LEFT2 alpha beta gamma"};
        String[] right = {"RIGHT1 delta epsilon zeta", "RIGHT2 delta epsilon zeta"};
        for (int i = 0; i < right.length; i++) {
            appendLine(chars, right[i], 330f, 600f - i * 20f);
        }
        for (int i = 0; i < left.length; i++) {
            appendLine(chars, left[i], 72f, 600f - i * 20f);
        }
        assertEquals(List.of(left[0], left[1], right[0], right[1]), lineTexts(chars));
    }

    @Test
    void fullWidthHeadingPrecedesColumns() {
        List<TextChar> chars = new ArrayList<>();
        appendLine(chars, "FULL WIDTH HEADING ACROSS BOTH COLUMNS HERE", 72f, 640f);
        String[] left = {"LEFT1 alpha beta gamma", "LEFT2 alpha beta gamma", "LEFT3 alpha beta gamma"};
        String[] right = {"RIGHT1 delta epsilon zeta", "RIGHT2 delta epsilon zeta", "RIGHT3 delta epsilon zeta"};
        for (int i = 0; i < 3; i++) {
            float y = 600f - i * 20f;
            appendLine(chars, left[i], 72f, y);
            appendLine(chars, right[i], 330f, y);
        }
        assertEquals(
                List.of("FULL WIDTH HEADING ACROSS BOTH COLUMNS HERE",
                        left[0], left[1], left[2], right[0], right[1], right[2]),
                lineTexts(chars));
    }

    @Test
    void singleColumnStreamBottomUpReadsTopDown() {
        List<TextChar> chars = new ArrayList<>();
        // Stream emits bottom line first; visual order is top-down.
        appendLine(chars, "fourth bottom", 72f, 540f);
        appendLine(chars, "third line", 72f, 560f);
        appendLine(chars, "second line", 72f, 580f);
        appendLine(chars, "first top", 72f, 600f);
        assertEquals(List.of("first top", "second line", "third line", "fourth bottom"), lineTexts(chars));
    }

    @Test
    void verticalText90FormsOneLine() {
        List<TextChar> chars = vertical("VERTICAL LABEL", 1);
        assertEquals(List.of("VERTICAL LABEL"), lineTexts(chars));
    }

    @Test
    void verticalText270FormsOneLineInWritingOrder() {
        List<TextChar> chars = vertical("MARGIN NOTE", -1);
        assertEquals(List.of("MARGIN NOTE"), lineTexts(chars));
    }

    /** Stacked chars at constant x; word gap is geometric (no space char). */
    private static List<TextChar> vertical(String text, int dir) {
        List<TextChar> chars = new ArrayList<>();
        float y = 400f;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == ' ') {
                y += dir * 5f;
                continue;
            }
            chars.add(ch(chars.size(), c, 32f, y, 8f, 6f));
            y += dir * 7.5f;
        }
        return chars;
    }

    @Test
    void diagonalTextFormsOneLine() {
        List<TextChar> chars = new ArrayList<>();
        String text = "rotated marker";
        float x = 100f;
        float y = 400f;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            chars.add(ch(chars.size(), c, x, y, c == ' ' ? 4f : 9f, c == ' ' ? 4f : 9f));
            x += 4.5f;
            y += 4.5f;
        }
        assertEquals(List.of("rotated marker"), lineTexts(chars));
    }

    @Test
    void tableCellsStayRowMajor() {
        List<TextChar> chars = new ArrayList<>();
        String[][] rows = {
            {"Alice", "30", "Paris"},
            {"Bob", "7", "NewYork"},
            {"Carol", "121", "SanDiego"}
        };
        float[] colX = {72f, 220f, 360f};
        for (int r = 0; r < rows.length; r++) {
            float y = 600f - r * 20f;
            for (int c = 0; c < rows[r].length; c++) {
                appendLineNoSpaces(chars, rows[r][c], colX[c], y);
            }
        }
        assertEquals(List.of("Alice 30 Paris", "Bob 7 NewYork", "Carol 121 SanDiego"), lineTexts(chars));
    }

    private static void appendLineNoSpaces(List<TextChar> out, String text, float x, float y) {
        float cx = x;
        for (int i = 0; i < text.length(); i++) {
            out.add(ch(out.size(), text.charAt(i), cx, y, 6f, H));
            cx += ADV;
        }
    }

    @Test
    void wordsPositionedWithoutSpaceCharsSplitOnGaps() {
        List<TextChar> chars = new ArrayList<>();
        appendLineNoSpaces(chars, "alpha", 72f, 600f);
        appendLineNoSpaces(chars, "beta", 72f + 5 * ADV + 4f, 600f);
        assertEquals(List.of("alpha beta"), lineTexts(chars));
    }

    @Test
    void superscriptStaysOnSameLine() {
        List<TextChar> chars = new ArrayList<>();
        chars.add(ch(0, 'x', 72f, 600f, 6f, H));
        chars.add(ch(1, '2', 78.5f, 603f, 5f, 5f));
        chars.add(ch(2, 'y', 84f, 600f, 6f, H));
        assertEquals(List.of("x2y"), lineTexts(chars));
    }

    @Test
    void sidebarReadsAfterMainColumnWhenInterleaved() {
        List<TextChar> chars = new ArrayList<>();
        String[] main = {"MAIN first line here", "MAIN second line here", "MAIN third line here"};
        String[] side = {"SIDE_A note one", "SIDE_B note two", "SIDE_C note three"};
        for (int i = 0; i < main.length; i++) {
            float y = 600f - i * 18f;
            appendLine(chars, main[i], 72f, y);
            appendLine(chars, side[i], 420f, y);
        }
        assertEquals(List.of(main[0], main[1], main[2], side[0], side[1], side[2]), lineTexts(chars));
    }

    @Test
    void underscoreOffBaselineDoesNotShatterWord() {
        // Real glyph boxes: '_' sits below the baseline and is ~1pt tall,
        // so steps to/from it are diagonal although it belongs to the word.
        List<TextChar> chars = new ArrayList<>();
        String head = "SIDE";
        float x = 72f;
        for (int i = 0; i < head.length(); i++) {
            chars.add(ch(chars.size(), head.charAt(i), x, 600f, 6f, H));
            x += ADV;
        }
        chars.add(ch(chars.size(), '_', x, 597f, 6f, 1.5f));
        x += ADV;
        appendLine(chars, "A note", x, 600f);
        assertEquals(List.of("SIDE_A note"), lineTexts(chars));
    }

    @Test
    void whitespaceOnlyCharsProduceNoLines() {
        List<TextChar> chars = List.of(ch(0, ' ', 72f, 600f, 3f, H), ch(1, '\n', 80f, 600f, 0f, 0f));
        assertTrue(PdfTextExtractor.buildLines(chars).isEmpty());
    }

    // -- native integration (PDFBox-generated layouts) ---------------------

    private static byte[] pdfWithTwoColumnsInterleaved() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 11);
                for (int i = 0; i < 3; i++) {
                    float y = 700f - i * 20f;
                    showAt(cs, "LEFT" + (i + 1) + " alpha beta gamma", 72f, y);
                    showAt(cs, "RIGHT" + (i + 1) + " delta epsilon zeta", 330f, y);
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] pdfWithVerticalText() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 11);
                cs.beginText();
                cs.setTextMatrix(Matrix.getRotateInstance(Math.PI / 2, 40, 400));
                cs.showText("VERTICAL LABEL");
                cs.endText();
                showAt(cs, "Main heading line", 100f, 672f);
                showAt(cs, "Main second line", 100f, 652f);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] pdfWithTableCells() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 11);
                String[][] rows = {
                    {"Alice", "30", "Paris"},
                    {"Bob", "7", "NewYork"},
                    {"Carol", "121", "SanDiego"}
                };
                float[] colX = {72f, 220f, 360f};
                for (int r = 0; r < rows.length; r++) {
                    for (int c = 0; c < rows[r].length; c++) {
                        showAt(cs, rows[r][c], colX[c], 700f - r * 22f);
                    }
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static void showAt(PDPageContentStream cs, String text, float x, float y) throws Exception {
        cs.beginText();
        cs.newLineAtOffset(x, y);
        cs.showText(text);
        cs.endText();
    }

    @Test
    void nativeTwoColumnInterleavedReadsColumnMajor() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        try (PdfDocument doc = PdfDocument.open(pdfWithTwoColumnsInterleaved())) {
            assertEquals(
                    List.of(
                            "LEFT1 alpha beta gamma", "LEFT2 alpha beta gamma", "LEFT3 alpha beta gamma",
                            "RIGHT1 delta epsilon zeta", "RIGHT2 delta epsilon zeta", "RIGHT3 delta epsilon zeta"),
                    PdfTextExtractor.extractPage(doc, 0).lines().stream().map(TextLine::text).toList());
        }
    }

    @Test
    void nativeVerticalTextIsSingleLine() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        try (PdfDocument doc = PdfDocument.open(pdfWithVerticalText())) {
            List<String> texts = PdfTextExtractor.extractPage(doc, 0).lines().stream()
                    .map(TextLine::text).toList();
            assertTrue(texts.contains("VERTICAL LABEL"), "expected one vertical line, got " + texts);
            assertTrue(texts.contains("Main heading line"), "got " + texts);
        }
    }

    @Test
    void nativeTableCellsStayRowMajor() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        try (PdfDocument doc = PdfDocument.open(pdfWithTableCells())) {
            assertEquals(
                    List.of("Alice 30 Paris", "Bob 7 NewYork", "Carol 121 SanDiego"),
                    PdfTextExtractor.extractPage(doc, 0).lines().stream().map(TextLine::text).toList());
        }
    }
}
