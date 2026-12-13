package stirling.software.jpdfium.fonts;

import java.io.InputStream;
import java.util.List;

import org.junit.jupiter.api.Test;

import java.net.URL;
import java.nio.file.Path;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.model.ShapedGlyph;
import stirling.software.jpdfium.panama.FontLib;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.text.PdfTextExtractor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Vertical glyph forms: {@code vert} (CJK punctuation) and {@code vrt2}
 * (rotated Latin/ASCII) in {@link FontLib#shapeText}.
 *
 * <p>The synth font ({@code /fonts/vert-synth.ttf}, glyph-id map in
 * {@code synth/vert-forms/README.txt}) is a subset of DejaVuSerif with GSUB
 * single substitutions: {@code comma->comma.vert} etc. under {@code vert}
 * (lookup 0) and {@code A->A.vrt2} etc. under {@code vrt2} (lookup 1).
 * Horizontal glyphs: A=5, comma=2, period=3, colon=4, exclam=1,
 * U+3001=6, U+3002=7, U+FF0C=8, U+FF1A=9. Vertical forms: comma.vert=10,
 * period.vert=11, colon.vert=12, U+3001.vert=13, U+3002.vert=14,
 * U+FF0C.vert=15, U+FF1A.vert=16; rotated forms: A.vrt2=17, comma.vrt2=18,
 * period.vrt2=19, exclam.vrt2=20.
 */
class VerticalShapeTest {

    private static byte[] synthFont() throws Exception {
        try (InputStream in = VerticalShapeTest.class.getResourceAsStream("/fonts/vert-synth.ttf")) {
            assumeTrue(in != null, "vert-synth.ttf test font missing");
            return in.readAllBytes();
        }
    }

    /** Vertical shaping needs the vertical native entry points; skip (not fail) on older builds. */
    private static List<ShapedGlyph> shapeVertical(byte[] font, String text, float size) {
        try {
            return FontLib.shapeText(font, text, size, true);
        } catch (JPDFiumException e) {
            assumeTrue(false, "vertical shaping not in this native build: " + e.getMessage());
            throw e; // unreachable: assumeTrue(false, ...) throws
        }
    }

    private static List<Integer> glyphIds(List<ShapedGlyph> glyphs) {
        return glyphs.stream().map(ShapedGlyph::glyphId).toList();
    }

    @Test
    void horizontalFormsUnchanged() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real native library");
        byte[] font = synthFont();

        List<ShapedGlyph> glyphs = FontLib.shapeText(font, "A\u3001\u3002,!", 12f);
        assertEquals(List.of(5, 6, 7, 2, 1), glyphIds(glyphs),
                "horizontal shaping must not apply vert/vrt2 forms");
        for (ShapedGlyph g : glyphs) {
            assertTrue(g.advanceX() > 0, "horizontal advanceX positive, gid " + g.glyphId());
            assertEquals(0f, g.advanceY(), 0f, "horizontal advanceY zero, gid " + g.glyphId());
        }
    }

    @Test
    void verticalAppliesVertToCjkPunctuation() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real native library");
        byte[] font = synthFont();

        List<ShapedGlyph> glyphs = shapeVertical(font, "、。", 12f);
        assertEquals(List.of(13, 14), glyphIds(glyphs),
                "U+3001/U+3002 must take their vert forms in vertical shaping");
    }

    @Test
    void verticalAppliesVrt2ToLatinAndVertWinsOnOverlap() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real native library");
        byte[] font = synthFont();

        // A is only mapped by vrt2 (rotated form); comma is mapped by both
        // vert (lookup 0) and vrt2 (lookup 1), so the vert form wins.
        List<ShapedGlyph> glyphs = shapeVertical(font, "A,!", 12f);
        assertEquals(List.of(17, 10, 20), glyphIds(glyphs),
                "A.vrt2, comma.vert (lookup order), exclam.vrt2 expected");
        for (ShapedGlyph g : glyphs) {
            assertEquals(0f, g.advanceX(), 0f, "vertical advanceX zero, gid " + g.glyphId());
            assertTrue(g.advanceY() < 0, "vertical advanceY negative (TTB), gid " + g.glyphId());
        }
    }

    @Test
    void verticalAppliesVertToFullwidthForms() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real native library");
        byte[] font = synthFont();

        assertEquals(List.of(8, 9), glyphIds(FontLib.shapeText(font, "，：", 12f)),
                "horizontal fullwidth comma/colon");
        assertEquals(List.of(15, 16), glyphIds(shapeVertical(font, "，：", 12f)),
                "vertical fullwidth comma/colon .vert forms");
    }

    @Test
    void verticalOnFontWithoutVertFeaturesOnlyChangesDirection() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real native library");
        byte[] font;
        try (InputStream in = VerticalShapeTest.class.getResourceAsStream("/fonts/DejaVuSerif.ttf")) {
            assumeTrue(in != null, "DejaVuSerif test font missing");
            font = in.readAllBytes();
        }

        List<ShapedGlyph> horizontal = FontLib.shapeText(font, "A,", 12f);
        List<ShapedGlyph> vertical = shapeVertical(font, "A,", 12f);
        assertEquals(glyphIds(horizontal), glyphIds(vertical),
                "a font without vert/vrt2 must keep the same glyphs when shaped vertical");
        for (ShapedGlyph g : vertical) {
            assertTrue(g.advanceY() < 0, "vertical advanceY negative (TTB), gid " + g.glyphId());
        }
    }

    /**
     * Trio fixture: a hand-written PDF embedding the synth font draws the
     * horizontal glyphs as authored. PDFium draws CID glyphs as-is (it does
     * not apply GSUB {@code vert}/{@code vrt2}), so vertical forms must be
     * selected at authoring/shaping time -- the API exercised above.
     */
    @Test
    void trioPdfExtractsHorizontalFormsAsAuthored() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real native library");
        URL url = VerticalShapeTest.class.getResource("/synth/vert-forms/input.pdf");
        assumeTrue(url != null, "synth/vert-forms/input.pdf missing");
        try (PdfDocument doc = PdfDocument.open(Path.of(url.toURI()))) {
            String text = PdfTextExtractor.extractAll(doc).stream()
                    .map(p -> p.plainText())
                    .reduce("", String::concat);
            assertEquals("A\u3001\u3002,!", text.trim(),
                    "trio PDF must extract the authored horizontal forms");
        }
    }

    @Test
    void badInputsRejectedForVertical() throws Exception {
        byte[] font = synthFont();
        assertThrows(IllegalArgumentException.class, () -> FontLib.shapeText(new byte[0], "x", 12f, true));
        assertThrows(IllegalArgumentException.class, () -> FontLib.shapeText(font, "", 12f, true));
        assertThrows(IllegalArgumentException.class, () -> FontLib.shapeText(font, "x", 0f, true));
        assertThrows(IllegalArgumentException.class, () -> FontLib.shapeText(font, "x", Float.NaN, true));
    }
}
