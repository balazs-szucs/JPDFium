package stirling.software.jpdfium.text;

import stirling.software.jpdfium.PdfPage;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Searchable plain text of one page, with a mapping from Java string units
 * back to PDFium text-page character indexes.
 *
 * <p>The text is built once from the structured character list (the same
 * characters the native find searches), so a hit found by scanning this
 * string can be reported in the native index space via the mapping even
 * when characters were skipped by extraction or a codepoint occupies a
 * surrogate pair. Extraction gaps are filled with a NUL placeholder so a
 * query cannot spuriously match across a character extraction dropped.
 *
 * <p><strong>Internal use only.</strong> Instances are retained by
 * {@code PdfDocument} under a content-generation stamp; external callers
 * must not build or retain them.
 */
public final class SearchablePageText {

    /**
     * Number of times the native character extraction actually ran to build
     * a searchable text (cache misses). Exposed for tests and diagnostics
     * that prove repeat searches do not re-extract the page.
     */
    static final AtomicLong nativeBuildCount = new AtomicLong();

    static long nativeBuildCount() {
        return nativeBuildCount.get();
    }

    private final String text;
    private final int[] charIndexes;

    SearchablePageText(String text, int[] charIndexes) {
        this.text = text;
        this.charIndexes = charIndexes.clone();
    }

    /**
     * Build the searchable text for a page from its native character list.
     *
     * <p><strong>Internal use only.</strong> Used by the search caches;
     * external callers must not invoke this.
     *
     * @param page open page to extract once
     * @return searchable text snapshot for the page
     */
    public static SearchablePageText fromPage(PdfPage page) {
        byte[] packed = page.extractTextCharsPacked();
        List<TextChar> chars = packed != null
                ? PdfTextExtractor.parseCharsPacked(packed)
                : PdfTextExtractor.parseCharsJson(page.extractTextJson());
        SearchablePageText result = build(chars);
        nativeBuildCount.incrementAndGet();
        return result;
    }

    static SearchablePageText build(List<TextChar> chars) {
        StringBuilder sb = new StringBuilder(Math.max(16, chars.size()));
        int[] map = new int[Math.max(16, chars.size())];
        int mapLen = 0;
        int prevIndex = -1;
        boolean first = true;
        for (TextChar c : chars) {
            if (!first && c.index() > prevIndex + 1) {
                for (int missing = prevIndex + 1; missing < c.index(); missing++) {
                    sb.append('\0');
                    map = ensureCapacity(map, mapLen + 1);
                    map[mapLen++] = missing;
                }
            }
            int startUnit = sb.length();
            sb.appendCodePoint(c.unicode());
            for (int unit = startUnit; unit < sb.length(); unit++) {
                map = ensureCapacity(map, mapLen + 1);
                map[mapLen++] = c.index();
            }
            prevIndex = c.index();
            first = false;
        }
        int[] indexes = mapLen == map.length ? map : java.util.Arrays.copyOf(map, mapLen);
        return new SearchablePageText(sb.toString(), indexes);
    }

    private static int[] ensureCapacity(int[] map, int needed) {
        if (needed <= map.length) return map;
        int[] bigger = new int[Math.max(needed, map.length * 2)];
        System.arraycopy(map, 0, bigger, 0, map.length);
        return bigger;
    }

    /**
     * Find all non-overlapping matches of a query, in PDFium text-page
     * character indexes. Matching mirrors the native find (flags zero):
     * case-insensitive substring search where a run of pattern spaces
     * collapses to one matcher that can also span a CRLF line break in the
     * text.
     *
     * @param query text to find; an embedded NUL truncates it, as the
     *              native wide-string search does
     * @return list of {@code [startIndex, length]} pairs in native indexes
     */
    List<int[]> findPositions(String query) {
        List<int[]> out = new ArrayList<>();
        int nul = query.indexOf('\0');
        if (nul >= 0) query = query.substring(0, nul);
        if (query.isEmpty() || text.isEmpty()) return out;

        boolean literalSpaces = isAllSpaces(query);
        int s = 0;
        int tlen = text.length();
        while (s < tlen) {
            int[] hit = tryMatch(s, query, literalSpaces);
            if (hit != null) {
                out.add(new int[]{hit[0], hit[1]});
                s = hit[2];
            } else {
                s += Character.charCount(text.codePointAt(s));
            }
        }
        return out;
    }

    /** Format the matches of a query exactly as the native find JSON does. */
    public String findJson(String query) {
        List<int[]> hits = findPositions(query);
        if (hits.isEmpty()) return "[]";
        StringBuilder sb = new StringBuilder(hits.size() * 24 + 2);
        sb.append('[');
        for (int i = 0; i < hits.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"start\":").append(hits.get(i)[0])
                    .append(",\"len\":").append(hits.get(i)[1]).append('}');
        }
        return sb.append(']').toString();
    }

    // Returns {nativeStart, nativeLength, nextTextUnit} or null.
    private int[] tryMatch(int start, String query, boolean literalSpaces) {
        int p = 0;
        int t = start;
        int qlen = query.length();
        int tlen = text.length();
        while (p < qlen) {
            char pc = query.charAt(p);
            if (pc == ' ' && !literalSpaces) {
                while (p < qlen && query.charAt(p) == ' ') p++;
                boolean last = p >= qlen;
                if (t >= tlen) return null;
                char tc = text.charAt(t);
                if (tc == ' ') {
                    t++;
                } else if (tc == '\r') {
                    t++;
                    if (!last && query.charAt(p) != '\n' && t < tlen && text.charAt(t) == '\n') {
                        t++;
                    }
                } else if (tc == '\n') {
                    t++;
                } else {
                    return null;
                }
            } else {
                if (t >= tlen) return null;
                if (!foldEq(pc, text.charAt(t))) return null;
                p++;
                t++;
            }
        }
        if (t == start) return null;
        int nativeStart = charIndexes[start];
        int nativeEnd = charIndexes[t - 1];
        return new int[]{nativeStart, nativeEnd - nativeStart + 1, t};
    }

    private static boolean isAllSpaces(String query) {
        for (int i = 0; i < query.length(); i++) {
            if (query.charAt(i) != ' ') return false;
        }
        return true;
    }

    private static boolean foldEq(char a, char b) {
        return a == b
                || Character.toLowerCase(a) == Character.toLowerCase(b)
                || Character.toUpperCase(a) == Character.toUpperCase(b);
    }
}
