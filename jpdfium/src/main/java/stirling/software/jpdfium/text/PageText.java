package stirling.software.jpdfium.text;

import java.util.Collections;
import java.util.List;

/**
 * Structured text extraction result for a single PDF page.
 * Provides access at multiple granularity levels: page -> lines -> words -> chars.
 *
 * @param pageIndex zero-based page index
 * @param lines     text lines in reading order
 * @param chars     all characters in page order
 */
public record PageText(
        int pageIndex,
        List<TextLine> lines,
        List<TextChar> chars
) {
    public PageText {
        lines = Collections.unmodifiableList(lines);
        chars = Collections.unmodifiableList(chars);
    }

    /** Returns the full page text with newlines between lines. */
    public String plainText() {
        // Plain length is bounded by the char count plus one separator per
        // line; lines*80 alone badly underallocates long-line pages.
        int capacity = (int) Math.min(Integer.MAX_VALUE - 8L,
                Math.max((long) lines.size() * 80L, (long) chars.size() + lines.size()));
        StringBuilder sb = new StringBuilder(capacity);
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(lines.get(i).text());
        }
        return sb.toString();
    }

    /** Returns all words across all lines. */
    public List<TextWord> allWords() {
        return lines.stream()
                .flatMap(line -> line.words().stream())
                .toList();
    }

    /** Total number of characters. */
    public int charCount() { return chars.size(); }

    /** Total number of words without materializing the flattened list. */
    public int wordCount() {
        int total = 0;
        for (var line : lines) total += line.words().size();
        return total;
    }

    /** Total number of lines. */
    public int lineCount() { return lines.size(); }
}
