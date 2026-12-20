package stirling.software.jpdfium.text;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure unit tests for {@link PdfTableExtractor} using synthetic page text. */
class PdfTableExtractorTest {

    private static TextWord word(String text, float x, float y, float width, float height) {
        int count = text.length();
        float charWidth = count > 0 ? width / count : width;
        List<TextChar> chars = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            chars.add(new TextChar(
                    i, text.charAt(i), x + i * charWidth, y, charWidth, height,
                    "Helvetica", height));
        }
        return new TextWord(chars, x, y, width, height);
    }

    private static PageText page(TextWord... words) {
        List<TextLine> lines = new ArrayList<>(words.length);
        for (TextWord word : words) {
            lines.add(new TextLine(
                    List.of(word), word.x(), word.y(), word.width(), word.height()));
        }
        return new PageText(0, lines, List.of());
    }

    @Test
    void extractsStandardLeftAlignedTable() {
        PageText page = page(
                word("Name", 10, 700, 20, 10),
                word("Age", 100, 700, 15, 10),
                word("City", 200, 700, 20, 10),
                word("Alice", 10, 680, 25, 10),
                word("30", 100, 680, 10, 10),
                word("Paris", 200, 680, 25, 10),
                word("Bob", 10, 660, 15, 10),
                word("25", 100, 660, 10, 10),
                word("London", 200, 660, 30, 10));

        List<Table> tables = PdfTableExtractor.extractFromPageText(page);

        assertEquals(1, tables.size());
        Table table = tables.getFirst();
        assertEquals(3, table.rowCount());
        assertEquals(3, table.colCount());
        assertEquals(List.of("Name", "Age", "City"), table.rows().get(0));
        assertEquals(List.of("Alice", "30", "Paris"), table.rows().get(1));
        assertEquals(List.of("Bob", "25", "London"), table.rows().get(2));
        assertEquals(10f, table.x());
        assertEquals(660f, table.y());
        assertEquals(220f, table.width());
        assertEquals(50f, table.height());
        assertEquals("Name,Age,City\nAlice,30,Paris\nBob,25,London\n", table.toCsv());
    }

    @Test
    void keepsRightAlignedNumericColumnIntact() {
        PageText page = page(
                word("A", 10, 700, 5, 10),
                word("1", 195, 700, 5, 10),
                word("B", 10, 680, 5, 10),
                word("100", 185, 680, 15, 10),
                word("C", 10, 660, 5, 10),
                word("1,234.56", 160, 660, 40, 10));

        List<Table> tables = PdfTableExtractor.extractFromPageText(page);

        assertEquals(1, tables.size());
        Table table = tables.getFirst();
        assertEquals(3, table.rowCount());
        assertEquals(2, table.colCount());
        assertEquals(List.of("A", "1"), table.rows().get(0));
        assertEquals(List.of("B", "100"), table.rows().get(1));
        assertEquals(List.of("C", "1,234.56"), table.rows().get(2));
        assertEquals("A,1\nB,100\nC,\"1,234.56\"\n", table.toCsv());
    }

    @Test
    void rowDriftDoesNotChainAllWordsIntoOneRow() {
        float height = 10f;
        float step = 0.35f * height;
        PageText page = page(
                word("a1", 10, 100f, 10, height),
                word("b1", 100, 100f - step, 10, height),
                word("a2", 10, 100f - 2 * step, 10, height),
                word("b2", 100, 100f - 3 * step, 10, height),
                word("a3", 10, 100f - 4 * step, 10, height),
                word("b3", 100, 100f - 5 * step, 10, height));

        List<Table> tables = PdfTableExtractor.extractFromPageText(page);

        assertEquals(1, tables.size());
        Table table = tables.getFirst();
        assertEquals(3, table.rowCount());
        assertEquals(2, table.colCount());
        assertEquals(List.of("a1", "b1"), table.rows().get(0));
        assertEquals(List.of("a2", "b2"), table.rows().get(1));
        assertEquals(List.of("a3", "b3"), table.rows().get(2));
    }

    @Test
    void ordersWordsLeftToRightWithinMultiWordCells() {
        PageText page = page(
                word("World", 40, 700, 25, 10),
                word("Hello", 10, 699.5f, 25, 10),
                word("X", 150, 700, 5, 10),
                word("Bar", 35, 680, 15, 10),
                word("Foo", 10, 679.5f, 20, 10),
                word("Y", 150, 680, 5, 10));

        List<Table> tables = PdfTableExtractor.extractFromPageText(page);

        assertEquals(1, tables.size());
        Table table = tables.getFirst();
        assertEquals(2, table.rowCount());
        assertEquals(2, table.colCount());
        assertEquals(List.of("Hello World", "X"), table.rows().get(0));
        assertEquals(List.of("Foo Bar", "Y"), table.rows().get(1));
    }

    @Test
    void reportsBoundsForNegativePageCoordinates() {
        PageText page = page(
                word("AA", -200, -50, 10, 10),
                word("BB", -100, -50, 10, 10),
                word("CC", -200, -70, 10, 10),
                word("DD", -100, -70, 10, 10));

        List<Table> tables = PdfTableExtractor.extractFromPageText(page);

        assertEquals(1, tables.size());
        Table table = tables.getFirst();
        assertEquals(2, table.rowCount());
        assertEquals(2, table.colCount());
        assertEquals(-200f, table.x());
        assertEquals(-70f, table.y());
        assertEquals(110f, table.width());
        assertEquals(30f, table.height());
        assertTrue(table.x() < 0f);
        assertTrue(table.y() < 0f);
        assertTrue(table.width() > 0f);
        assertTrue(table.height() > 0f);
    }

    @Test
    void singleColumnProseReturnsNoTables() {
        PageText page = page(
                word("The", 10, 700, 15, 10),
                word("quick", 28, 700, 25, 10),
                word("brown", 56, 700, 25, 10),
                word("fox", 10, 680, 15, 10),
                word("jumps", 28, 680, 25, 10),
                word("over", 56, 680, 20, 10),
                word("lazy", 10, 660, 20, 10),
                word("dog", 34, 660, 15, 10));

        assertTrue(PdfTableExtractor.extractFromPageText(page).isEmpty());
    }

    @Test
    void wideSpanningHeaderDoesNotCollapseNarrowColumns() {
        PageText page = page(
                word("WideHeaderTitle", 10, 700, 260, 10),
                word("Alpha", 10, 680, 20, 10),
                word("BetaX", 120, 680, 20, 10),
                word("Gamma", 10, 660, 20, 10),
                word("Delta", 120, 660, 20, 10));

        List<Table> tables = PdfTableExtractor.extractFromPageText(page);

        assertEquals(1, tables.size());
        Table table = tables.getFirst();
        assertEquals(2, table.rowCount());
        assertEquals(2, table.colCount());
        assertEquals(List.of("Alpha", "BetaX"), table.rows().get(0));
        assertEquals(List.of("Gamma", "Delta"), table.rows().get(1));
    }

    @Test
    void nonFiniteAndZeroHeightWordsDoNotPoisonMedian() {
        PageText page = page(
                word("Name", 10, 700, 20, 10),
                word("Age", 100, 700, 15, 10),
                word("City", 200, 700, 20, 10),
                word("Alice", 10, 680, 25, 10),
                word("30", 100, 680, 10, 10),
                word("Paris", 200, 680, 25, 10),
                word("Bob", 10, 660, 15, 10),
                word("25", 100, 660, 10, 10),
                word("London", 200, 660, 30, 10),
                word("Bad", 10, 700, 15, Float.NaN),
                word("BadWidth", 10, 700, Float.NaN, 10),
                word("Zero", 10, 640, 20, 0));

        List<Table> tables = PdfTableExtractor.extractFromPageText(page);

        assertEquals(1, tables.size());
        Table table = tables.getFirst();
        assertEquals(3, table.rowCount());
        assertEquals(3, table.colCount());
        assertEquals(List.of("Name", "Age", "City"), table.rows().get(0));
    }

    @Test
    void rejectsNullInputsAndEmptyPages() {
        assertThrows(NullPointerException.class,
                () -> PdfTableExtractor.extract(null, 0));
        assertThrows(NullPointerException.class,
                () -> PdfTableExtractor.extractFromPageText(null));
        assertTrue(PdfTableExtractor.extractFromPageText(
                new PageText(0, List.of(), List.of())).isEmpty());
    }
}
