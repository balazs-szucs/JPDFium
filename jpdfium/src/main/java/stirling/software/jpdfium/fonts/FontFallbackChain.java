package stirling.software.jpdfium.fonts;

import java.util.ArrayList;
import java.util.List;

import stirling.software.jpdfium.exception.MissingGlyphException;
import stirling.software.jpdfium.panama.FontLib;

/**
 * Per-codepoint font fallback resolution, the way browsers and PDF.js
 * consumers expect it: try the primary font first, then each fallback in
 * order, and report which font owns every codepoint.
 *
 * <p>Ecosystem pain this addresses: pdf.js {@code disableFontFace} forces an
 * all-or-nothing choice between embedded and system fonts, fontkit/pyftsubset
 * pipelines silently map uncovered codepoints onto {@code .notdef}, and a
 * missing glyph in subsetting renumbers or blanks a character with no signal
 * to the caller. Resolution here is explicit: every codepoint is assigned to
 * the first font that covers it or reported uncovered.
 *
 * <pre>{@code
 * var resolution = FontFallbackChain.resolve(
 *         List.of(primaryBytes, arabicFallbackBytes), codepoints,
 *         FontFallbackChain.UncoveredPolicy.FAIL);
 * }</pre>
 */
public final class FontFallbackChain {

    /** What to do with codepoints no font in the chain covers. */
    public enum UncoveredPolicy {
        /** Leave them assigned to no font ({@code -1}); shaping renders their .notdef. */
        NOTDEF,
        /** Throw {@link MissingGlyphException} listing every uncovered codepoint. */
        FAIL
    }

    /**
     * A maximal run of consecutive codepoints resolved to the same font.
     *
     * @param fontIndex index into the chain, or {@code -1} for an uncovered (.notdef) run
     * @param start     index of the first codepoint in the run
     * @param endExclusive index one past the last codepoint in the run
     */
    public record Segment(int fontIndex, int start, int endExclusive) {}

    /**
     * @param fontIndexPerCodepoint owning font index per input codepoint, {@code -1} if uncovered
     * @param uncoveredCodepoints every codepoint no font covers, in input order
     * @param segments runs of equal ownership covering the whole input
     */
    public record Resolution(
            int[] fontIndexPerCodepoint,
            int[] uncoveredCodepoints,
            List<Segment> segments) {

        public boolean allCovered() {
            return uncoveredCodepoints.length == 0;
        }
    }

    private FontFallbackChain() {}

    /**
     * Resolve each codepoint to the first font in priority order that covers it.
     *
     * @param fontsInPriorityOrder font programs, primary first; must not be empty
     * @param codepoints Unicode codepoints to resolve; out-of-range values are uncovered
     * @param policy handling for codepoints no font covers
     * @return ownership per codepoint, the uncovered list, and ownership runs
     * @throws MissingGlyphException under {@link UncoveredPolicy#FAIL} when any codepoint is uncovered
     * @throws IllegalArgumentException on null/empty fonts or codepoints, or a null policy
     */
    public static Resolution resolve(
            List<byte[]> fontsInPriorityOrder, int[] codepoints, UncoveredPolicy policy) {
        if (fontsInPriorityOrder == null || fontsInPriorityOrder.isEmpty()) {
            throw new IllegalArgumentException("at least one font is required");
        }
        if (codepoints == null || codepoints.length == 0) {
            throw new IllegalArgumentException("codepoints must not be empty");
        }
        if (policy == null) {
            throw new IllegalArgumentException("policy must not be null");
        }
        for (byte[] font : fontsInPriorityOrder) {
            if (font == null || font.length == 0) {
                throw new IllegalArgumentException("font must not be empty");
            }
        }

        int[] owner = new int[codepoints.length];
        java.util.Arrays.fill(owner, -1);
        int remaining = codepoints.length;
        for (int f = 0; f < fontsInPriorityOrder.size() && remaining > 0; f++) {
            boolean[] covered = FontLib.coversText(fontsInPriorityOrder.get(f), codepoints);
            for (int i = 0; i < codepoints.length; i++) {
                if (owner[i] < 0 && covered[i]) {
                    owner[i] = f;
                    remaining--;
                }
            }
        }

        List<Integer> missing = new ArrayList<>();
        for (int i = 0; i < codepoints.length; i++) {
            if (owner[i] < 0) {
                missing.add(codepoints[i]);
            }
        }
        int[] uncovered = missing.stream().mapToInt(Integer::intValue).toArray();

        if (policy == UncoveredPolicy.FAIL && uncovered.length > 0) {
            StringBuilder msg = new StringBuilder("no font in the chain covers ");
            for (int i = 0; i < uncovered.length; i++) {
                if (i > 0) msg.append(", ");
                msg.append("U+").append(Integer.toHexString(uncovered[i]).toUpperCase());
            }
            throw new MissingGlyphException(msg.toString());
        }

        List<Segment> segments = new ArrayList<>();
        int start = 0;
        for (int i = 1; i <= owner.length; i++) {
            if (i == owner.length || owner[i] != owner[start]) {
                segments.add(new Segment(owner[start], start, i));
                start = i;
            }
        }
        return new Resolution(owner, uncovered, List.copyOf(segments));
    }
}
