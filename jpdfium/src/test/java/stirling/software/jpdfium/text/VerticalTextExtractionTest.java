package stirling.software.jpdfium.text;

import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.net.URL;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Vertical CJK text extraction: what PDFium's character boxes look like for
 * vertical-writing CID fonts, positioned vertical columns, ruby and
 * tatechuyoko, and how lines/words are rebuilt from them. MuPDF's stext
 * output for the same shapes (one glyph per line for positioned vertical
 * and for WMode=1 runs, tatechuyoko digits as one word) is the oracle these
 * expectations were checked against.
 */
class VerticalTextExtractionTest {

    private static TextChar glyph(int index, String text, float x, float y, float w, float h, float size) {
        return new TextChar(index, text.codePointAt(0), x, y, w, h, "Test", size);
    }

    /** Zero-size record PDFium inserts between text objects (size 1, no box, no font). */
    private static TextChar synthetic(int index, int unicode, float x, float y) {
        return new TextChar(index, unicode, x, y, 0f, 0f, "", 1f);
    }

    private static List<String> lineTexts(List<TextChar> chars) {
        return PdfTextExtractor.buildLines(chars).stream().map(TextLine::text).toList();
    }

    @Test
    void tatechuyokoDigitsSplitBySyntheticNewlineStayOneWord() {
        // Real PDFium boxes from a tatechuyoko "2026" whose digits were
        // emitted as separate text objects: a synthetic CR/LF pair lands
        // between the 2nd and 3rd digits although the ink gap is ~0.16em.
        List<TextChar> chars = List.of(
                glyph(0, "2", 250.47f, 652f, 4.45f, 7.34f, 10f),
                glyph(1, "0", 256.47f, 651.93f, 4.57f, 7.45f, 10f),
                glyph(2, "2", 262.47f, 652f, 4.45f, 7.34f, 10f),
                synthetic(3, '\r', 267.5f, 652f),
                synthetic(4, '\n', 267.5f, 652f),
                glyph(5, "6", 268.55f, 651.93f, 4.49f, 7.41f, 10f));

        List<TextLine> lines = PdfTextExtractor.buildLines(chars);

        assertEquals(1, lines.size());
        assertEquals("2026", lines.getFirst().text());
        assertEquals(1, lines.getFirst().words().size());
    }

    @Test
    void syntheticNewlineWithWideGapStillSplitsWords() {
        List<TextChar> chars = List.of(
                glyph(0, "H", 50f, 700f, 7f, 10f, 12f),
                glyph(1, "i", 58f, 700f, 7f, 10f, 12f),
                synthetic(2, '\r', 66f, 700f),
                synthetic(3, '\n', 66f, 700f),
                glyph(4, "Y", 110f, 700f, 7f, 10f, 12f),
                glyph(5, "o", 118f, 700f, 7f, 10f, 12f));

        List<TextLine> lines = PdfTextExtractor.buildLines(chars);

        assertEquals(1, lines.size());
        assertEquals("Hi Yo", lines.getFirst().text());
        assertEquals(2, lines.getFirst().words().size());
    }

    @Test
    void syntheticSpaceStillSplitsFragments() {
        // PDFium marks same-baseline fragment gaps with a synthetic space
        // (no box), not a newline; that behaviour is unchanged.
        List<TextChar> chars = List.of(
                glyph(0, "H", 50f, 700f, 7f, 10f, 12f),
                glyph(1, "i", 58f, 700f, 7f, 10f, 12f),
                synthetic(2, ' ', 66f, 700f),
                glyph(3, "Y", 70f, 700f, 7f, 10f, 12f),
                glyph(4, "o", 78f, 700f, 7f, 10f, 12f));

        assertEquals(List.of("Hi Yo"), lineTexts(chars));
    }

    @Test
    void realSpaceStillSplitsWords() {
        List<TextChar> chars = List.of(
                glyph(0, "H", 50f, 700f, 7f, 10f, 12f),
                glyph(1, "i", 58f, 700f, 7f, 10f, 12f),
                new TextChar(2, ' ', 66f, 700f, 6f, 10f, "Test", 12f),
                glyph(3, "Y", 73f, 700f, 7f, 10f, 12f),
                glyph(4, "o", 81f, 700f, 7f, 10f, 12f));

        assertEquals(List.of("Hi Yo"), lineTexts(chars));
    }

    @Test
    void syntheticNewlinesAtLineEdgesMakeNoEmptyWords() {
        List<TextChar> chars = List.of(
                synthetic(0, '\r', 50f, 700f),
                synthetic(1, '\n', 50f, 700f),
                glyph(2, "A", 50f, 700f, 7f, 10f, 12f),
                synthetic(3, '\r', 58f, 700f),
                synthetic(4, '\n', 58f, 700f));

        List<TextLine> lines = PdfTextExtractor.buildLines(chars);

        assertEquals(1, lines.size());
        assertEquals("A", lines.getFirst().text());
        assertEquals(1, lines.getFirst().words().size());
    }

    @Test
    void verticalCidColumnStaysOneGlyphPerLine() {
        // WMode=1 (90ms-RKSJ-V) run from cjk-dual-writing-mode.pdf: PDFium
        // boxes step straight down at DW spacing. MuPDF stext also emits
        // one glyph per line for this run, so the grouping is unchanged.
        List<TextChar> chars = List.of(
                glyph(0, "テ", 243.25f, 735.01f, 13.49f, 13.49f, 16f),
                glyph(1, "ス", 243.09f, 719.41f, 13.84f, 12.74f, 16f),
                glyph(2, "ト", 246.24f, 703.22f, 9.39f, 13.86f, 16f));

        assertEquals(List.of("テ", "ス", "ト"), lineTexts(chars));
    }

    @Test
    void positionedRubyColumnStaysInStreamOrder() {
        // Base kanji column plus smaller ruby column to its right, emitted
        // base-first (the usual producer order). Both MuPDF and PDFium keep
        // encounter order with one glyph per line for positioned vertical.
        List<TextChar> chars = List.of(
                glyph(0, "漢", 340.86f, 720.22f, 18.44f, 18.28f, 20f),
                glyph(1, "字", 341.32f, 696.14f, 17.36f, 18.42f, 20f),
                glyph(2, "か", 365.94f, 733.31f, 8.71f, 8.66f, 10f),
                glyph(3, "ん", 366.02f, 721.50f, 7.96f, 8.35f, 10f));

        assertEquals(List.of("漢", "字", "か", "ん"), lineTexts(chars));
    }

    @Test
    void dualWritingModeFixtureMatchesMuPdfPlainText() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        URL url = getClass().getResource("/pdfs/general/cjk-dual-writing-mode.pdf");
        assertNotNull(url, "cjk-dual-writing-mode.pdf missing");
        try (PdfDocument doc = PdfDocument.open(Path.of(url.toURI()))) {
            String plain = PdfTextExtractor.extractPage(doc, 0).plainText();
            // MuPDF `get_text()` on this fixture:
            // "テスト\nテ\nス\nト\nテスト\n" (horizontal, WMode=1 vertical, horizontal).
            assertEquals("テスト\nテ\nス\nト\nテスト", plain);
            assertTrue(plain.lines().count() == 5);
        }
    }
}
