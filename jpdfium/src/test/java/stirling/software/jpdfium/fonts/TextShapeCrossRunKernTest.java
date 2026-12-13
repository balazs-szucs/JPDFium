package stirling.software.jpdfium.fonts;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import stirling.software.jpdfium.model.ShapedGlyph;

import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.panama.FontLib;
import stirling.software.jpdfium.panama.NativeRuntime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Kerning semantics across shaping-run boundaries.
 *
 * <p>{@link FontLib#shapeText} shapes one run. HarfBuzz applies kerning (and
 * ligatures/GPOS) only between glyphs inside a single call, matching the
 * CSS/HarfBuzz shaping model: a run boundary is a change of font, size,
 * script, direction or style, and there is no cross-font kern pair. These
 * tests pin the measured consequence so a future "helpful" cross-run kern in
 * the Java layer cannot silently change widths at genuine style boundaries,
 * and so callers know adjacent same-style fragments must be merged before
 * shaping if they want the pair adjustment.
 */
class TextShapeCrossRunKernTest {

    private static File systemFont() {
        String[] candidates = {
                "/System/Library/Fonts/Supplemental/Arial.ttf",
                "/usr/share/fonts/dejavu/DejaVuSans.ttf",
                "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
                "/usr/share/fonts/TTF/DejaVuSans.ttf",
                "C:\\Windows\\Fonts\\arial.ttf"
        };
        for (String p : candidates) {
            File f = new File(p);
            if (f.isFile()) return f;
        }
        return null;
    }

    private static byte[] fontBytes() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real native library");
        File ttf = systemFont();
        assumeTrue(ttf != null, "no system TTF found");
        return Files.readAllBytes(ttf.toPath());
    }

    private static float width(byte[] font, String text, float size) {
        List<ShapedGlyph> glyphs = FontLib.shapeText(font, text, size);
        float total = 0;
        for (ShapedGlyph g : glyphs) total += g.advanceX();
        return total;
    }

    @Test
    void kernAppliesWithinRun() throws Exception {
        byte[] font = fontBytes();
        float size = 100f;
        // Arial at 100pt: AV together 125.984 vs A+V split 133.406 (kern -7.422).
        float together = width(font, "AV", size);
        float split = width(font, "A", size) + width(font, "V", size);
        assertTrue(together < split - 1.0f,
                "AV kern must tighten the pair within one run: together=" + together + " split=" + split);
    }

    @Test
    void kernIsLostAcrossRunSplit() throws Exception {
        byte[] font = fontBytes();
        float size = 100f;
        // Splitting at the AV boundary loses exactly the within-run adjustment;
        // splitting AVAV between the pairs loses only the boundary (VA) kern.
        float avTogether = width(font, "AV", size);
        float avSplit = width(font, "A", size) + width(font, "V", size);
        assertTrue(avSplit - avTogether > 1.0f, "split must lose the AV kern (chosen within-run semantics)");

        float avavTogether = width(font, "AVAV", size);
        float avavSplitAtPair = 2 * avTogether;
        float avavPerChar = 2 * avSplit;
        assertTrue(avavTogether < avavSplitAtPair - 1.0f,
                "boundary VA kern lost when splitting AV|AV");
        assertTrue(avavSplitAtPair < avavPerChar - 1.0f,
                "inner AV kerns lost when splitting per character");
    }

    @Test
    void pairWithoutKernUnaffectedBySplit() throws Exception {
        byte[] font = fontBytes();
        float size = 100f;
        // "oo" carries no kern pair in Arial (split == together), so splitting is lossless.
        float together = width(font, "oo", size);
        float split = width(font, "o", size) + width(font, "o", size);
        assertEquals(split, together, 0.5f, "no-kern pair must not change width when split");
    }

    @Test
    void kernScalesLinearlyWithSize() throws Exception {
        byte[] font = fontBytes();
        float kern100 = (width(font, "A", 100f) + width(font, "V", 100f)) - width(font, "AV", 100f);
        float kern200 = (width(font, "A", 200f) + width(font, "V", 200f)) - width(font, "AV", 200f);
        assertEquals(2 * kern100, kern200, kern100 * 0.05f,
                "kern must scale with font size (within-run pair adjustment)");
    }
}
