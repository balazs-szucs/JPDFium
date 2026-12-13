package stirling.software.jpdfium.text;

import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Colour-font (COLR/sbix) glyphs with an empty base-glyph outline get
 * advance width but only an epsilon-height box from PDFium. SOC extraction
 * must not turn that into 0pt-tall words/lines or split lines around
 * descenders. See {@code synth/color-adv/README.txt} for the probe data
 * (MuPDF char cells are advance x em) and the documented residual for
 * glyphs whose base inkbox differs from their colour layers.
 */
class ColorAdvSynthTest {

    private static TextChar synthChar(int unicode, float x, float y, float w, float h, float size) {
        return new TextChar(0, unicode, x, y, w, h, "SynthColr", size);
    }

    @Test
    void repairsEpsilonHeightOfEmptyBaseColourGlyph() {
        // As PDFium reports the synth 'A' (COLR) and 'D' (sbix) at 100pt:
        // advance width, 0.1pt height sitting on the baseline (y=700).
        TextChar a = synthChar('A', 50, 700, 70, 0.1f, 100);
        TextChar d = synthChar('D', 50, 400, 60, 0.1f, 100);

        List<TextChar> repaired = PdfTextExtractor.repairDegenerateHeights(List.of(a, d));

        assertEquals(100f, repaired.get(0).height(), 0.001f);
        assertEquals(70f, repaired.get(0).width(), 0.001f);
        assertEquals(700f, repaired.get(0).y(), 0.001f);
        assertEquals(100f, repaired.get(1).height(), 0.001f);
        assertEquals(60f, repaired.get(1).width(), 0.001f);
    }

    @Test
    void leavesSyntheticAndOrdinaryInkBoxesUntouched() {
        TextChar syntheticBreak = new TextChar(3, '\n', 260, 700, 0, 0, "", 1);
        TextChar period = synthChar('.', 50, 700, 28, 11, 100);
        TextChar plain = synthChar('C', 50, 500, 80, 70, 100);

        List<TextChar> repaired = PdfTextExtractor.repairDegenerateHeights(
                List.of(syntheticBreak, period, plain));

        assertEquals(syntheticBreak, repaired.get(0));
        assertEquals(period, repaired.get(1));
        assertEquals(plain, repaired.get(2));
    }

    @Test
    void descenderAfterColourGlyphStaysOnSameLine() {
        // Unrepaired, the 'A' height (0.1) sets a ~0pt line threshold and
        // the descender 'g' (bottom 20pt below the baseline) splits the line.
        List<TextChar> chars = PdfTextExtractor.repairDegenerateHeights(List.of(
                synthChar('A', 50, 190, 70, 0.1f, 100),
                synthChar('g', 120, 170, 40, 70, 100),
                synthChar('A', 165, 190, 70, 0.1f, 100)));

        List<TextLine> lines = PdfTextExtractor.buildLines(chars);

        assertEquals(1, lines.size());
        assertEquals("AgA", lines.getFirst().text());
    }

    @Test
    void synthColourFontExtractsWithAdvanceWidthsAndEmHeights() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        byte[] pdf;
        String expected;
        try (InputStream in = getClass().getResourceAsStream("/synth/color-adv/input.pdf")) {
            assertNotNull(in, "synth input.pdf missing");
            pdf = in.readAllBytes();
        }
        try (InputStream in = getClass().getResourceAsStream("/synth/color-adv/output.txt")) {
            assertNotNull(in, "synth output.txt missing");
            expected = new String(in.readAllBytes(), StandardCharsets.UTF_8).stripTrailing();
        }

        try (PdfDocument doc = PdfDocument.open(pdf)) {
            PageText page = PdfTextExtractor.extractPage(doc, 0);

            assertEquals(expected, page.plainText());
            assertEquals(8, page.lineCount());

            // Empty-base COLR 'A' and sbix 'D': advance width (as MuPDF),
            // repaired em height instead of PDFium's 0.1pt epsilon box.
            for (TextChar c : page.chars()) {
                if (c.unicode() == 'A' && "SynthColr".equals(c.fontName())) {
                    assertEquals(70f, c.width(), 0.5f);
                    assertEquals(100f, c.height(), 0.5f);
                }
                if (c.unicode() == 'D') {
                    assertEquals(60f, c.width(), 0.5f);
                    assertEquals(100f, c.height(), 0.5f);
                }
                // Residual (see README): 'B' keeps its base-glyph ink width
                // (20pt), not the COLR layer union / MuPDF advance (50pt).
                if (c.unicode() == 'B' && "SynthColr".equals(c.fontName())) {
                    assertEquals(20f, c.width(), 0.5f);
                    assertEquals(50f, c.height(), 0.5f);
                }
            }

            TextWord aaa = page.allWords().stream()
                    .filter(w -> w.text().equals("AAA") && w.y() > 600).findFirst().orElseThrow();
            assertEquals(210f, aaa.width(), 0.5f);
            assertEquals(100f, aaa.height(), 0.5f);
            assertTrue(page.lines().stream().anyMatch(l -> l.text().equals("AgA")),
                    "AgA must stay on one line");
        }
    }
}
