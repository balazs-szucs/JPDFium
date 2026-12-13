package stirling.software.jpdfium.text;

import java.util.Collections;
import java.util.List;

/**
 * A contiguous run of characters that forms a visual "word" on the page.
 * Words are separated by whitespace or significant gaps between characters.
 *
 * @param chars list of characters composing this word
 * @param x     left edge of the word bounding box (PDF points)
 * @param y     bottom edge of the word bounding box (PDF points)
 * @param width width of the word bounding box (PDF points)
 * @param height height of the word bounding box (PDF points)
 */
public record TextWord(
        List<TextChar> chars,
        float x,
        float y,
        float width,
        float height
) {
    public TextWord {
        chars = Collections.unmodifiableList(chars);
    }

    // Ink-gap baseline for letterSpacing(): normal intra-word ink gaps
    // (side-bearing sums) measured on Helvetica probes are at most ~0.16em,
    // while Tc/TJ tracking pushes the median gap to ~0.24em (Tc 2pt/12pt),
    // ~0.41em (Tc 4pt) and ~0.57em (Tc 6pt). 0.20em sits above the normal
    // range; the deadband below it keeps small TJ kerning adjustments
    // (median ~0.23em for TJ -120) from being reported as tracking.
    private static final double LETTER_SPACING_BASELINE_EM = 0.20;
    private static final double LETTER_SPACING_DEADBAND_EM = 0.08;

    /**
     * Estimated extra letter-spacing of this word, in PDF points per
     * character, for writers that emit a spacing attribute (DOCX
     * {@code w:spacing}, PPTX {@code spc}). Returns {@code 0} for normal and
     * tightly kerned words. Computed from the median ink gap between
     * consecutive chars less a normal side-bearing allowance, so it is an
     * estimate (it under-reports Tc by roughly the allowance above the true
     * bearings) and it needs at least three chars; writers should still
     * apply their own clamps/thresholds before emitting, and XLSX writers
     * (which have no letter-spacing attribute) should use the word grouping
     * from {@link PdfTextExtractor} instead of this value.
     */
    public float letterSpacing() {
        if (chars.size() < 3) return 0f;
        double[] gapsEm = new double[chars.size() - 1];
        double[] refs = new double[chars.size() - 1];
        int count = 0;
        for (int i = 1; i < chars.size(); i++) {
            TextChar prev = chars.get(i - 1);
            TextChar curr = chars.get(i);
            float ref = Math.max(prev.fontSize(), curr.fontSize());
            if (!(ref > 0f)) ref = Math.max(prev.height(), curr.height());
            if (!(ref > 0f) || !Float.isFinite(ref)) continue;
            double gap = (double) curr.x() - ((double) prev.x() + prev.width());
            if (!Double.isFinite(gap)) continue;
            gapsEm[count] = gap / ref;
            refs[count] = ref;
            count++;
        }
        if (count < 2) return 0f;
        java.util.Arrays.sort(gapsEm, 0, count);
        int mid = count / 2;
        double medianGapEm = count % 2 == 1 ? gapsEm[mid] : (gapsEm[mid - 1] + gapsEm[mid]) / 2.0;
        double excessEm = medianGapEm - LETTER_SPACING_BASELINE_EM;
        if (!(excessEm >= LETTER_SPACING_DEADBAND_EM)) return 0f;
        java.util.Arrays.sort(refs, 0, count);
        double medianRef = count % 2 == 1 ? refs[mid] : (refs[mid - 1] + refs[mid]) / 2.0;
        return (float) (excessEm * medianRef);
    }

    /** Returns the word text as a String. */
    public String text() {
        // appendCodePoint avoids the per-char String allocation that toText() would incur.
        StringBuilder sb = new StringBuilder(chars.size());
        for (TextChar c : chars) {
            sb.appendCodePoint(c.unicode());
        }
        return sb.toString();
    }
}
