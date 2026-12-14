package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.model.PageSize;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.text.PageText;
import stirling.software.jpdfium.text.PdfTextExtractor;
import stirling.software.jpdfium.text.TextWord;

import java.net.URL;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfPrintBookletTest {

    private static final float A3_LANDSCAPE_WIDTH = 1190f;
    private static final float A3_LANDSCAPE_HEIGHT = 842f;

    @BeforeAll
    static void requireFullNative() {
        assumeTrue(NativeRuntime.isFull(), "booklet imposition requires real PDFium natives");
    }

    private static PdfDocument openFixture() throws Exception {
        URL url = PdfPrintBookletTest.class.getResource("/synth/booklet-imposition/input.pdf");
        assertNotNull(url, "booklet fixture missing");
        return PdfDocument.open(Path.of(url.toURI()));
    }

    private static Map<Integer, Float> pageNumberX(PdfDocument doc, int pageIndex) {
        PageText text = PdfTextExtractor.extractPage(doc, pageIndex);
        Map<Integer, Float> result = new HashMap<>();
        for (TextWord word : text.allWords()) {
            String value = word.text();
            if (!value.matches("\\d+")) {
                continue;
            }
            result.put(Integer.parseInt(value), word.x());
        }
        return result;
    }

    private static void assertLeft(Map<Integer, Float> xs, int pageNumber, float midpoint) {
        Float x = xs.get(pageNumber);
        assertNotNull(x, "page " + pageNumber + " missing");
        assertTrue(x < midpoint, "page " + pageNumber + " should be on the left half, x=" + x);
    }

    private static void assertRight(Map<Integer, Float> xs, int pageNumber, float midpoint) {
        Float x = xs.get(pageNumber);
        assertNotNull(x, "page " + pageNumber + " missing");
        assertTrue(x >= midpoint, "page " + pageNumber + " should be on the right half, x=" + x);
    }

    @Test
    void oddPageCountIsPaddedWithBlanksAndImposedInFoldOrder() throws Exception {
        try (PdfDocument source = openFixture();
             PdfDocument booklet = PdfPrint.booklet(source)) {
            assertEquals(4, booklet.pageCount(), "5 source pages need 2 sheets = 4 sides");
            try (var page = booklet.page(0)) {
                assertEquals(A3_LANDSCAPE_WIDTH, page.size().width(), 1f);
                assertEquals(A3_LANDSCAPE_HEIGHT, page.size().height(), 1f);
            }
            float mid = A3_LANDSCAPE_WIDTH / 2f;
            Map<Integer, Float> p0 = pageNumberX(booklet, 0);
            assertRight(p0, 1, mid);
            assertFalse(p0.containsKey(5), "page 5 belongs on the last back side");
            Map<Integer, Float> p1 = pageNumberX(booklet, 1);
            assertLeft(p1, 2, mid);
            Map<Integer, Float> p2 = pageNumberX(booklet, 2);
            assertRight(p2, 3, mid);
            Map<Integer, Float> p3 = pageNumberX(booklet, 3);
            assertLeft(p3, 4, mid);
            assertRight(p3, 5, mid);
            assertFalse(source.isContentModified(), "imposition must not mark the source modified");
        }
    }

    @Test
    void fourPageBookletHasOuterFrontAndBackInReadingOrder() throws Exception {
        try (PdfDocument source = openFixture();
             PdfDocument four = source.extractPages(0, 1, 2, 3);
             PdfDocument booklet = PdfPrint.booklet(four)) {
            assertEquals(2, booklet.pageCount());
            float mid = A3_LANDSCAPE_WIDTH / 2f;
            Map<Integer, Float> front = pageNumberX(booklet, 0);
            assertLeft(front, 4, mid);
            assertRight(front, 1, mid);
            Map<Integer, Float> back = pageNumberX(booklet, 1);
            assertLeft(back, 2, mid);
            assertRight(back, 3, mid);
        }
    }

    @Test
    void rightBindingSwapsTheHalvesOnEverySide() throws Exception {
        PdfPrint.BookletOptions options = PdfPrint.BookletOptions.builder()
                .sheetSize(PageSize.A3)
                .binding(PdfPrint.Binding.RIGHT)
                .build();
        try (PdfDocument source = openFixture();
             PdfDocument four = source.extractPages(0, 1, 2, 3);
             PdfDocument booklet = PdfPrint.booklet(four, options)) {
            assertEquals(2, booklet.pageCount());
            float mid = A3_LANDSCAPE_WIDTH / 2f;
            Map<Integer, Float> front = pageNumberX(booklet, 0);
            assertLeft(front, 1, mid);
            assertRight(front, 4, mid);
            Map<Integer, Float> back = pageNumberX(booklet, 1);
            assertLeft(back, 3, mid);
            assertRight(back, 2, mid);
        }
    }

    @Test
    void customSheetSizeIsRotatedToLandscapeAndCreepCompensationRemainsValid() throws Exception {
        PdfPrint.BookletOptions options = PdfPrint.BookletOptions.builder()
                .sheetSize(PageSize.LETTER)
                .creepCompensation(true)
                .build();
        try (PdfDocument source = openFixture();
             PdfDocument four = source.extractPages(0, 1, 2, 3);
             PdfDocument booklet = PdfPrint.booklet(four, options)) {
            assertEquals(2, booklet.pageCount());
            try (var page = booklet.page(0)) {
                assertEquals(792f, page.size().width(), 1f);
                assertEquals(612f, page.size().height(), 1f);
            }
            Map<Integer, Float> front = pageNumberX(booklet, 0);
            assertNotNull(front.get(4));
            assertNotNull(front.get(1));
            assertTrue(front.get(4) < front.get(1));
        }
    }

    @Test
    void emptyDocumentIsRejected() {
        try (PdfDocument empty = PdfDocument.createEmpty()) {
            assertThrows(IllegalArgumentException.class, () -> PdfPrint.booklet(empty));
        }
    }
}
