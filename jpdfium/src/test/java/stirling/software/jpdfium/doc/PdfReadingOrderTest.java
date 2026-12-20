package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.doc.PdfReadingOrder.Region;
import stirling.software.jpdfium.doc.PdfReadingOrder.TextBlock;
import stirling.software.jpdfium.text.PageText;
import stirling.software.jpdfium.text.TextChar;
import stirling.software.jpdfium.text.TextLine;
import stirling.software.jpdfium.text.TextWord;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure-Java tests for {@link PdfReadingOrder}; no native runtime required.
 */
class PdfReadingOrderTest {

    private static final float PAGE_W = 612f;
    private static final float PAGE_H = 792f;

    @Test
    void shortHeadingStaysBodyAndSortsBeforeParagraph() {
        PageText page = page(
                line("Overview", 72f, 650f),
                line("This is a wide body paragraph that spans most of the page width for testing.", 72f, 600f));

        List<TextBlock> blocks = PdfReadingOrder.analyzePageText(page, PAGE_W, PAGE_H);

        assertEquals(2, blocks.size());
        assertEquals(Region.BODY, blocks.get(0).region());
        assertEquals("Overview", blocks.get(0).text());
        assertEquals(0, blocks.get(0).order());
        assertEquals(Region.BODY, blocks.get(1).region());
        assertEquals(1, blocks.get(1).order());
    }

    @Test
    void twoColumnLayoutKeepsColumnsInOrderWithoutCaption() {
        PageText page = page(
                line("Left column first line here", 50f, 600f),
                line("Right column first line text", 380f, 600f),
                line("Left column second line here", 50f, 584f),
                line("Right column second line text", 380f, 584f));

        List<TextBlock> blocks = PdfReadingOrder.analyzePageText(page, PAGE_W, PAGE_H);

        assertEquals(2, blocks.size());
        for (TextBlock block : blocks) {
            assertEquals(Region.BODY, block.region());
            assertTrue(block.width() < PAGE_W * 0.5f);
        }
        assertEquals("Left column first line here\nLeft column second line here", blocks.get(0).text());
        assertEquals("Right column first line text\nRight column second line text", blocks.get(1).text());
    }

    @Test
    void realCaptionIsCaptionAndStaysAheadOfLowerBody() {
        PageText page = page(
                line("Figure 1: System overview", 100f, 500f),
                line("A wide body paragraph below the caption extends across the page.", 72f, 300f));

        List<TextBlock> blocks = PdfReadingOrder.analyzePageText(page, PAGE_W, PAGE_H);

        assertEquals(2, blocks.size());
        assertEquals(Region.CAPTION, blocks.get(0).region());
        assertEquals("Figure 1: System overview", blocks.get(0).text());
        assertEquals(Region.BODY, blocks.get(1).region());
        assertEquals(1, blocks.get(1).order());
    }

    @Test
    void headerSidebarAndFootnoteRegionsSortInOrder() {
        PageText page = page(
                line("Top running header", 200f, 750f),
                line("Central body text spanning the main column of the page.", 200f, 400f),
                line("Margin note", 10f, 300f),
                line("Footnote line at the bottom of the page.", 72f, 40f));

        List<TextBlock> blocks = PdfReadingOrder.analyzePageText(page, PAGE_W, PAGE_H);

        assertEquals(4, blocks.size());
        assertEquals(Region.HEADER, blocks.get(0).region());
        assertEquals(Region.BODY, blocks.get(1).region());
        assertEquals(Region.SIDEBAR, blocks.get(2).region());
        assertEquals(Region.FOOTNOTE, blocks.get(3).region());
    }

    @Test
    void negativeMediaBoxOriginClassifiesRegionsRelativeToOrigin() {
        float originX = -100f;
        float originY = -200f;
        float width = 600f;
        float height = 800f;
        PageText page = page(
                line("Header text", 50f, 550f),
                line("Body paragraph spanning the relative page width in this test.", 50f, 300f),
                line("Side note", -90f, 150f),
                line("Bottom footnote", 50f, -180f));

        List<TextBlock> blocks =
                PdfReadingOrder.analyzePageText(page, originX, originY, width, height);

        assertEquals(4, blocks.size());
        assertEquals(Region.HEADER, blocks.get(0).region());
        assertEquals(Region.BODY, blocks.get(1).region());
        assertEquals(Region.SIDEBAR, blocks.get(2).region());
        assertEquals(Region.FOOTNOTE, blocks.get(3).region());
    }

    @Test
    void negativeCoordinatesPreserveBlockBounds() {
        PageText page = page(line("Edge", -80f, -50f, 12f, 6f));

        List<TextBlock> blocks = PdfReadingOrder.analyzePageText(page, 0f, 0f, 400f, 400f);

        assertEquals(1, blocks.size());
        TextBlock block = blocks.get(0);
        assertEquals(-80f, block.x(), 0.001f);
        assertEquals(-50f, block.y(), 0.001f);
        assertEquals(24f, block.width(), 0.001f);
        assertEquals(12f, block.height(), 0.001f);
    }

    @Test
    void emptyPageAndZeroSizePageReturnEmptyList() {
        PageText empty = new PageText(0, List.of(), List.of());
        PageText populated = page(line("Some text", 72f, 400f));

        assertEquals(List.of(), PdfReadingOrder.analyzePageText(empty, PAGE_W, PAGE_H));
        assertEquals(List.of(), PdfReadingOrder.analyzePageText(populated, 0f, PAGE_H));
        assertEquals(List.of(), PdfReadingOrder.analyzePageText(populated, PAGE_W, 0f));
        assertEquals(List.of(), PdfReadingOrder.analyzePageText(null, PAGE_W, PAGE_H));
    }

    @Test
    void readingOrderFixtureTrioIsPresentAndValid() throws IOException {
        String pdf = resource("/synth/reading-order-sort-and-bugs/input.pdf");
        String expected = resource("/synth/reading-order-sort-and-bugs/expected.txt");
        String readme = resource("/synth/reading-order-sort-and-bugs/README.txt");

        assertTrue(pdf.startsWith("%PDF-"));
        assertTrue(pdf.contains("startxref"));
        assertTrue(pdf.stripTrailing().endsWith("%%EOF"));
        assertTrue(expected.contains("HEADER"));
        assertTrue(readme.contains("reading-order-sort-and-bugs"));
    }

    private static String resource(String path) throws IOException {
        try (InputStream in = PdfReadingOrderTest.class.getResourceAsStream(path)) {
            assertNotNull(in, path + " test resource missing");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static PageText page(TextLine... lines) {
        List<TextChar> chars = new ArrayList<>();
        for (TextLine line : lines) {
            for (TextWord word : line.words()) {
                chars.addAll(word.chars());
            }
        }
        return new PageText(0, List.of(lines), chars);
    }

    private static TextLine line(String text, float x, float y) {
        return line(text, x, y, 12f, 6f);
    }

    private static TextLine line(String text, float x, float y, float height, float charWidth) {
        List<TextChar> chars = new ArrayList<>(text.length());
        for (int i = 0; i < text.length(); i++) {
            chars.add(new TextChar(i, text.charAt(i), x + i * charWidth, y,
                    charWidth, height, "Helvetica", height));
        }
        float width = chars.size() * charWidth;
        TextWord word = new TextWord(chars, x, y, width, height);
        return new TextLine(List.of(word), x, y, width, height);
    }
}
