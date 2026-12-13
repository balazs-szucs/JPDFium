package stirling.software.jpdfium.text;

import stirling.software.jpdfium.PdfDocument;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Kerning across ligature boundaries in text extraction.
 * Integration case uses the synth trio under synth/lig-kern/; unit cases
 * construct TextChar geometry directly. PDFium expands a merged ligature
 * glyph into its component chars, each sharing the ligature's full ink box.
 */
class LigKernSynthTest {

    // ---------- integration: synth trio ----------

    @Test
    void synthLigKernPdfExtractsExpectedPlainText() throws Exception {
        byte[] pdf;
        String expected;
        try (InputStream in = LigKernSynthTest.class.getResourceAsStream("/synth/lig-kern/input.pdf")) {
            assertNotNull(in, "synth/lig-kern/input.pdf missing from test resources");
            pdf = in.readAllBytes();
        }
        try (InputStream in = LigKernSynthTest.class.getResourceAsStream("/synth/lig-kern/output.txt")) {
            assertNotNull(in, "synth/lig-kern/output.txt missing from test resources");
            expected = new String(in.readAllBytes(), StandardCharsets.UTF_8).stripTrailing();
        }
        String actual;
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            actual = PdfTextExtractor.extractPage(doc, 0).plainText();
        }
        assertEquals(expected.replace("\r\n", "\n"), actual.replace("\r\n", "\n"));
    }

    // ---------- unit: ligature geometry ----------

    @Test
    void degenerateLigatureBoxAtLineStartDoesNotSplitLine() {
        // Merged ffi glyph reported as component chars sharing one degenerate
        // box (h=0.01), followed by kerned "ce" whose ink bottom sits 0.17pt
        // higher. The word must stay on one line (synth line 7/8).
        List<TextChar> chars = new ArrayList<>();
        chars.add(ch('f', 72f, 720f, 12f, 0.01f, 12f));
        chars.add(ch('f', 72f, 720f, 12f, 0.01f, 12f));
        chars.add(ch('i', 72f, 720f, 12f, 0.01f, 12f));
        chars.add(ch('c', 85.92f, 719.83f, 5.36f, 6.62f, 12f));
        chars.add(ch('e', 91.92f, 719.83f, 5.71f, 6.62f, 12f));
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size(), lines.toString());
        assertEquals(List.of("ffice"), words(lines));
    }

    @Test
    void tightKernAfterLigatureStaysOneWord() {
        // Positive TJ after the merged fi glyph: 'l' starts before the
        // ligature ink box ends (negative ink gap). One word "file".
        List<TextChar> chars = new ArrayList<>();
        chars.add(ch('f', 72f, 720f, 5.04f, 8.72f, 12f));
        chars.add(ch('i', 72f, 720f, 5.04f, 8.72f, 12f));
        chars.add(ch('l', 77f, 720f, 1.06f, 8.62f, 12f));
        chars.add(ch('e', 80.02f, 719.83f, 5.71f, 6.62f, 12f));
        assertEquals(List.of("file"), words(PdfTextExtractor.buildLines(chars)));
    }

    @Test
    void kernAcrossLigatureBoundaryBothSidesStaysOneWord() {
        // Word as PDFium delivers a tight-kerned (synth line 2 geometry):
        // o, fi-ligature components sharing one box, c, e - with TJ
        // adjustments on both ligature boundaries.
        List<TextChar> chars = new ArrayList<>();
        chars.add(ch('o', 72.42f, 719.84f, 5.83f, 6.61f, 12f));
        chars.add(ch('f', 77.04f, 720f, 5.04f, 8.72f, 12f));
        chars.add(ch('i', 77.04f, 720f, 5.04f, 8.72f, 12f));
        chars.add(ch('c', 81.55f, 719.83f, 5.36f, 6.62f, 12f));
        chars.add(ch('e', 85.75f, 719.83f, 5.71f, 6.62f, 12f));
        assertEquals(List.of("ofice"), words(PdfTextExtractor.buildLines(chars)));
    }

    @Test
    void realNewLineStillBreaksAfterDegenerateLigature() {
        // The floored threshold must not glue genuine lines together: a
        // following line 20pt below still breaks, even after an ffi glyph.
        List<TextChar> chars = new ArrayList<>();
        chars.add(ch('f', 72f, 720f, 12f, 0.01f, 12f));
        chars.add(ch('f', 72f, 720f, 12f, 0.01f, 12f));
        chars.add(ch('i', 72f, 720f, 12f, 0.01f, 12f));
        chars.add(ch('c', 85.92f, 719.83f, 5.36f, 6.62f, 12f));
        chars.add(ch('e', 91.92f, 719.83f, 5.71f, 6.62f, 12f));
        chars.add(ch('n', 72f, 700f, 5.11f, 6.46f, 12f));
        chars.add(ch('o', 79f, 699.84f, 5.83f, 6.61f, 12f));
        chars.add(ch('w', 86f, 700f, 8.34f, 6.28f, 12f));
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(2, lines.size(), lines.toString());
        assertEquals(List.of("ffice", "now"), words(lines));
    }

    @Test
    void lineThresholdScalesWithFontSizeForDegenerateBoxes() {
        // Same degenerate box at 20pt: a 0.3pt ink-bottom offset is still
        // intra-line, while a 14pt drop (next line) still breaks.
        List<TextChar> chars = new ArrayList<>();
        chars.add(ch('f', 72f, 720f, 20f, 0.01f, 20f));
        chars.add(ch('i', 72f, 720f, 20f, 0.01f, 20f));
        chars.add(ch('l', 95f, 719.7f, 1.8f, 14f, 20f));
        chars.add(ch('e', 98f, 719.7f, 9.5f, 11f, 20f));
        assertEquals(1, PdfTextExtractor.buildLines(chars).size());
        assertEquals(List.of("file"), words(PdfTextExtractor.buildLines(chars)));
    }

    // ---------- helpers ----------

    private static TextChar ch(char c, float x, float y, float w, float h, float size) {
        return new TextChar(0, c, x, y, w, h, "Helvetica", size);
    }

    private static List<String> words(List<TextLine> lines) {
        List<String> out = new ArrayList<>();
        for (TextLine line : lines) {
            for (TextWord word : line.words()) out.add(word.text());
        }
        return out;
    }
}
