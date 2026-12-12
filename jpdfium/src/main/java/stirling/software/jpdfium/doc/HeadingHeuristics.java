package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.text.TextChar;
import stirling.software.jpdfium.text.TextLine;
import stirling.software.jpdfium.text.TextWord;

import java.util.List;

/**
 * Shared shape rules for font-size heading detection (ef16).
 *
 * <p>Font size alone is not structure: a wrapped paragraph typeset large
 * (e.g. 16pt prose) must not be promoted to a heading outline entry or
 * EPUB navigation item. A heading candidate block must therefore also look
 * like a heading: one or two short lines, and predominantly at the heading
 * size (not just one large character in the line).
 */
final class HeadingHeuristics {

    static final int MAX_HEADING_LINES = 2;
    static final int MAX_HEADING_CHARS = 120;
    static final int MAX_HEADING_LINE_CHARS = 90;
    /** Two lines belong to one heading only when their sizes are this close. */
    static final float SIZE_BUCKET_TOLERANCE = 1.0f;
    /** Fraction of non-whitespace chars that must reach the heading size. */
    private static final double MIN_HEADING_FRACTION = 0.8;

    private HeadingHeuristics() {}

    /** Median font size of the line's non-whitespace characters, or 0 if none. */
    static float lineDominantSize(TextLine line) {
        java.util.List<Float> sizes = new java.util.ArrayList<>();
        for (TextWord word : line.words()) {
            for (TextChar ch : word.chars()) {
                if (!ch.isWhitespace() && ch.fontSize() > 0) {
                    sizes.add(ch.fontSize());
                }
            }
        }
        if (sizes.isEmpty()) return 0f;
        java.util.Collections.sort(sizes);
        return sizes.get(sizes.size() / 2);
    }

    /** True when at least {@value #MIN_HEADING_FRACTION} of the line's text is at {@code minSize}. */
    static boolean lineAtHeadingSize(TextLine line, float minSize) {
        int total = 0;
        int large = 0;
        for (TextWord word : line.words()) {
            for (TextChar ch : word.chars()) {
                if (!ch.isWhitespace()) {
                    total++;
                    if (ch.fontSize() >= minSize) {
                        large++;
                    }
                }
            }
        }
        return total > 0 && large >= total * MIN_HEADING_FRACTION;
    }

    static boolean sameSizeBucket(float a, float b) {
        return Math.abs(a - b) <= SIZE_BUCKET_TOLERANCE;
    }

    static String joinText(List<TextLine> lines) {
        StringBuilder sb = new StringBuilder();
        for (TextLine line : lines) {
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(line.text().strip());
        }
        return sb.toString().strip();
    }

    /**
     * A block is a heading only if it is short (1-2 lines, bounded text) and
     * predominantly set at {@code minSize}. Wrapped prose blocks fail the
     * line/character bounds regardless of their font size.
     */
    static boolean isHeadingBlock(List<TextLine> lines, float minSize) {
        if (lines == null || lines.isEmpty() || lines.size() > MAX_HEADING_LINES) {
            return false;
        }
        String text = joinText(lines);
        if (text.length() <= 1 || text.length() > MAX_HEADING_CHARS) {
            return false;
        }
        for (TextLine line : lines) {
            if (line.text().strip().length() > MAX_HEADING_LINE_CHARS) {
                return false;
            }
        }
        for (TextLine line : lines) {
            if (!lineAtHeadingSize(line, minSize)) {
                return false;
            }
        }
        return true;
    }
}
