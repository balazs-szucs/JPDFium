package stirling.software.jpdfium.text;

import stirling.software.jpdfium.PdfDocument;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TJ kerning/tracking inside a repeated Form XObject (replay
 * path). The synth trio under synth/form-tj/ invokes the same Form at
 * several translations and scales, with TJ-tracked words, TJ word gaps,
 * Tc tracking, Td-relative text and externally-set Tc per placement.
 *
 * Assertions are at character level on purpose: whether a TJ-tracked word
 * shreds into single-letter words in plainText is the word model
 * (absent on origin/main, where it shreds identically with and without a
 * form). What this test pins is the form-specific question: does replaying
 * the same Form XObject preserve spacing per placement, or does cached
 * replay corrupt it? It preserves it (see README.txt in the trio).
 */
class FormTjSynthTest {

    private static PageText extractSynth() throws Exception {
        byte[] pdf;
        try (InputStream in = FormTjSynthTest.class.getResourceAsStream("/synth/form-tj/input.pdf")) {
            assertNotNull(in, "synth/form-tj/input.pdf missing from test resources");
            pdf = in.readAllBytes();
        }
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            return PdfTextExtractor.extractPage(doc, 0);
        }
    }

    /** PDFium synthetic spaces and line separators carry a zero box; real glyphs do not. */
    private static boolean isZeroBox(TextChar c) {
        return c.width() == 0f && c.height() == 0f;
    }

    /** Start positions (in glyphs-only indexing) of every occurrence of {@code glyphs}. */
    private static List<Integer> occurrences(List<TextChar> glyphs, String text) {
        List<Integer> starts = new ArrayList<>();
        int[] want = text.codePoints().toArray();
        outer:
        for (int i = 0; i + want.length <= glyphs.size(); i++) {
            for (int j = 0; j < want.length; j++) {
                if (glyphs.get(i + j).unicode() != want[j]) continue outer;
            }
            starts.add(i);
        }
        return starts;
    }

    /**
     * Raw-char pattern of one glyph-sequence occurrence, relative to its
     * first glyph: (unicode, dx, dy, w, h) per raw char, synthetic spaces
     * included. Two placements of the same form must produce equal patterns.
     */
    private static List<String> relativePattern(
            List<TextChar> raw, int[] glyphRawIndex, int glyphStart, int glyphCount) {
        int from = glyphRawIndex[glyphStart];
        int to = glyphRawIndex[glyphStart + glyphCount - 1];
        TextChar first = raw.get(from);
        List<String> pattern = new ArrayList<>();
        for (int i = from; i <= to; i++) {
            TextChar c = raw.get(i);
            pattern.add(String.format(Locale.ROOT, "%d|%.2f|%.2f|%.3f|%.3f|%s",
                    c.unicode(), c.x() - first.x(), c.y() - first.y(),
                    c.width(), c.height(), isZeroBox(c) ? "zero" : "glyph"));
        }
        return pattern;
    }

    private record Synth(PageText page, List<TextChar> glyphs, int[] glyphRawIndex) {}

    private static Synth load() throws Exception {
        PageText page = extractSynth();
        List<TextChar> glyphs = new ArrayList<>();
        List<Integer> rawIndex = new ArrayList<>();
        List<TextChar> raw = page.chars();
        for (int i = 0; i < raw.size(); i++) {
            if (!isZeroBox(raw.get(i))) {
                glyphs.add(raw.get(i));
                rawIndex.add(i);
            }
        }
        return new Synth(page, glyphs, rawIndex.stream().mapToInt(Integer::intValue).toArray());
    }

    @Test
    void repeatedFormPlacementsPreserveRelativeSpacing() throws Exception {
        Synth s = load();
        List<TextChar> raw = s.page().chars();

        // TJ-tracked word [(Hello)-200(e)-200(l)-200(l)-200(o)] TJ:
        // direct (occ 0) and Fm1 placements 1/2/4 (occ 1,2,4) are 1x copies.
        List<Integer> tracked = occurrences(s.glyphs(), "Helloello");
        assertEquals(5, tracked.size(), "direct + 4 Fm1 placements (incl. 2x)");
        List<String> direct = relativePattern(raw, s.glyphRawIndex(), tracked.get(0), 9);
        for (int occ : new int[] {1, 2, 4}) {
            assertEquals(direct, relativePattern(raw, s.glyphRawIndex(), tracked.get(occ), 9),
                    "Fm1 placement occurrence " + occ + " must be an exact translated copy");
        }
        // Every tracked occurrence carries exactly 4 synthetic spaces (one per -200 gap).
        for (int occ : tracked) {
            long synth = relativePattern(raw, s.glyphRawIndex(), occ, 9).stream()
                    .filter(p -> p.endsWith("|zero")).count();
            assertEquals(4, synth, "synthetic spaces in tracked occurrence " + occ);
        }

        // TJ word gap [(Hello)-300(world)] TJ: direct + 4 Fm1 + direct cm-2x control.
        List<Integer> gaps = occurrences(s.glyphs(), "Helloworld");
        assertEquals(6, gaps.size(), "direct + 4 Fm1 placements + direct scaled control");
        List<String> directGap = relativePattern(raw, s.glyphRawIndex(), gaps.get(0), 10);
        for (int occ : new int[] {1, 2, 4}) {
            assertEquals(directGap, relativePattern(raw, s.glyphRawIndex(), gaps.get(occ), 10),
                    "Fm1 word-gap placement occurrence " + occ);
        }
    }

    @Test
    void scaledFormPlacementScalesBoxesButNotReportedFontSize() throws Exception {
        Synth s = load();
        List<TextChar> raw = s.page().chars();

        // Occurrence 3 of each sequence is the cm-2x placement.
        List<Integer> tracked = occurrences(s.glyphs(), "Helloello");
        List<String> oneX = relativePattern(raw, s.glyphRawIndex(), tracked.get(0), 9);
        List<String> twoX = relativePattern(raw, s.glyphRawIndex(), tracked.get(3), 9);
        assertEquals(oneX.size(), twoX.size());
        for (int i = 0; i < oneX.size(); i++) {
            String[] a = oneX.get(i).split("\\|");
            String[] b = twoX.get(i).split("\\|");
            assertEquals(a[0], b[0], "same codepoint sequence at 2x");
            assertEquals(a[5], b[5], "synthetic/glyph pattern preserved at 2x");
            // dx, dy, w, h all double under cm 2x.
            assertEquals(2.0 * Double.parseDouble(a[1]), Double.parseDouble(b[1]), 0.05, "dx " + i);
            assertEquals(2.0 * Double.parseDouble(a[3]), Double.parseDouble(b[3]), 0.05, "w " + i);
            assertEquals(2.0 * Double.parseDouble(a[4]), Double.parseDouble(b[4]), 0.05, "h " + i);
        }
        // PDFium reports the Tf size (12), not the CTM-scaled effective size,
        // for form and direct cm-scaled text alike. The em-based model
        // must not assume fontSize tracks box scale. Pinned here as observed.
        for (int occ : tracked) {
            for (int g = occ; g < occ + 9; g++) {
                assertEquals(12f, s.glyphs().get(g).fontSize(), 0.001f);
            }
        }
        // The direct cm-2x control (last word-gap occurrence) matches the
        // Fm1 2x placement exactly: scaling behaviour is not form-specific.
        List<Integer> gaps = occurrences(s.glyphs(), "Helloworld");
        assertEquals(relativePattern(raw, s.glyphRawIndex(), gaps.get(3), 10),
                relativePattern(raw, s.glyphRawIndex(), gaps.get(5), 10),
                "direct cm-2x control vs Fm1 cm-2x placement");
    }

    @Test
    void tdRelativeFormDoesNotAccumulateTextMatrixAcrossReplays() throws Exception {
        Synth s = load();
        // Fm3 uses Td (no Tm): invoked twice at the identical cm origin
        // (72,360), then at (300,360). A replay cache that mutated the
        // cached text object would shift occurrence 2 by another Td step.
        List<Integer> formWord = occurrences(s.glyphs(), "FormWord");
        assertEquals(3, formWord.size());
        for (int g = 0; g < 8; g++) {
            TextChar first = s.glyphs().get(formWord.get(0) + g);
            TextChar second = s.glyphs().get(formWord.get(1) + g);
            TextChar third = s.glyphs().get(formWord.get(2) + g);
            assertEquals(first.x(), second.x(), 0.001f, "identical-cm replay must not drift, glyph " + g);
            assertEquals(first.y(), second.y(), 0.001f, "identical-cm replay must not drift, glyph " + g);
            assertEquals(first.x() + 228f, third.x(), 0.01f, "third placement translated by 300-72, glyph " + g);
            assertEquals(first.y(), third.y(), 0.001f, "third placement same baseline, glyph " + g);
        }
    }

    @Test
    void externalTextStateIsHonouredPerPlacementNotCachedFromFirst() throws Exception {
        Synth s = load();
        // Fm4 sets no Tc internally. Page sets Tc=6 before Do #1 and Tc=0
        // before Do #2. First-parse caching would freeze one spacing for
        // both placements; per-placement replay gives tracked then normal.
        List<Integer> placed = occurrences(s.glyphs(), "Placed");
        assertEquals(2, placed.size());
        TextChar p1 = s.glyphs().get(placed.get(0));
        TextChar l1 = s.glyphs().get(placed.get(0) + 1);
        TextChar p2 = s.glyphs().get(placed.get(1));
        TextChar l2 = s.glyphs().get(placed.get(1) + 1);
        float inkGap1 = l1.x() - (p1.x() + p1.width());
        float inkGap2 = l2.x() - (p2.x() + p2.width());
        assertTrue(inkGap1 > 6f, "Tc=6 placement must be tracked, ink gap was " + inkGap1);
        assertTrue(inkGap2 < 2f, "Tc=0 placement must be normal, ink gap was " + inkGap2);
    }

    @Test
    void wordGapAndTcLinesExtractCorrectlyAtEveryPlacement() throws Exception {
        PageText page = extractSynth();
        List<String> lines = page.plainText().lines().toList();
        // TJ word gaps (-300/-400) and Tc tracking survive every placement.
        // Tracked-TJ lines ("Hello e l l o" on origin/main) are deliberately
        // not pinned here: that word split is the model, not form replay.
        assertEquals(6, lines.stream().filter("Hello world"::equals).count());
        assertEquals(3, lines.stream().filter("Loose words here"::equals).count());
        assertEquals(3, lines.stream().filter("Tracked"::equals).count());
        assertEquals(2, lines.stream().filter("Placed"::equals).count());
        assertEquals(2, lines.stream().filter("Second"::equals).count());
        assertTrue(lines.contains("Form Word Form Word Form Word"),
                "three Fm3 invocations share one visual line, got " + lines);
    }
}
