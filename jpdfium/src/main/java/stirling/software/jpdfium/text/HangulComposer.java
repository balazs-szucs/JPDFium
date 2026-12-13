package stirling.software.jpdfium.text;

/**
 * Composes conjoining Hangul jamo sequences into precomposed syllables.
 *
 * <p>PDF text producers disagree on Korean encoding: some emit precomposed
 * Hangul syllables (U+AC00..U+D7A3), others emit the canonically equivalent
 * decomposed sequence of leading (L, U+1100..U+1112), vowel (V,
 * U+1161..U+1175) and trailing (T, U+11A8..U+11C2) jamo. The two forms are
 * canonically equivalent, so extraction, search and text-object creation
 * compose valid clusters following the Unicode hangul composition algorithm:
 * L+V composes, and the resulting LV syllable composes with a following T.
 * Orphan jamo (a V or T with no leading jamo, a lone L, a second T after a
 * completed syllable) and extended jamo (U+A960..U+A97C, U+D7B0..U+D7FB),
 * which have no canonical syllable composition, pass through unchanged.
 *
 * <p>Only Hangul composition is applied; general NFC normalization is not
 * performed, so other combining sequences are left exactly as found.
 */
public final class HangulComposer {

    private static final int S_BASE = 0xAC00;
    private static final int L_BASE = 0x1100;
    private static final int V_BASE = 0x1161;
    // Trailing jamo U+11A8 encodes T index 1; index 0 is the absent trailing.
    private static final int T_BASE = 0x11A7;
    private static final int L_COUNT = 19;
    private static final int V_COUNT = 21;
    private static final int T_COUNT = 28;
    private static final int SYLLABLE_COUNT = L_COUNT * V_COUNT * T_COUNT;

    private HangulComposer() {}

    /**
     * Return {@code text} with every composable conjoining-jamo cluster
     * replaced by its syllable. Returns the same instance when nothing
     * composes. {@code null} and empty input pass through unchanged.
     */
    public static String composeHangul(String text) {
        if (text == null || text.isEmpty()) return text;
        StringBuilder out = null;
        int length = text.length();
        int i = 0;
        while (i < length) {
            int cp = text.codePointAt(i);
            int cpLen = Character.charCount(cp);
            int syllable = composedAt(text, i, cp);
            if (syllable >= 0) {
                int consumed = clusterLength(text, i, cp);
                if (out == null) {
                    out = new StringBuilder(length);
                    out.append(text, 0, i);
                }
                out.appendCodePoint(syllable);
                i += consumed;
                continue;
            }
            if (out != null) out.appendCodePoint(cp);
            i += cpLen;
        }
        return out == null ? text : out.toString();
    }

    /** Syllable starting at {@code index} for codepoint {@code cp}, or -1 if none composes. */
    private static int composedAt(String text, int index, int cp) {
        int length = text.length();
        if (isLeading(cp)) {
            int vIndex = index + Character.charCount(cp);
            if (vIndex >= length) return -1;
            int vowel = text.codePointAt(vIndex);
            if (!isVowel(vowel)) return -1;
            int syllable = S_BASE + ((cp - L_BASE) * V_COUNT + (vowel - V_BASE)) * T_COUNT;
            int tIndex = vIndex + Character.charCount(vowel);
            if (tIndex < length) {
                int trailing = text.codePointAt(tIndex);
                if (isTrailing(trailing)) syllable += trailing - T_BASE;
            }
            return syllable;
        }
        if (isLvSyllable(cp)) {
            int tIndex = index + Character.charCount(cp);
            if (tIndex >= length) return -1;
            int trailing = text.codePointAt(tIndex);
            return isTrailing(trailing) ? cp + (trailing - T_BASE) : -1;
        }
        return -1;
    }

    /** UTF-16 length of the composable cluster at {@code index} (all its codepoints are BMP). */
    private static int clusterLength(String text, int index, int cp) {
        int length = index + Character.charCount(cp);
        if (isLeading(cp)) {
            length += Character.charCount(text.codePointAt(length)); // vowel
        }
        if (length < text.length() && isTrailing(text.codePointAt(length))) {
            length += Character.charCount(text.codePointAt(length));
        }
        return length - index;
    }

    private static boolean isLeading(int cp) {
        return cp >= L_BASE && cp < L_BASE + L_COUNT;
    }

    private static boolean isVowel(int cp) {
        return cp >= V_BASE && cp < V_BASE + V_COUNT;
    }

    private static boolean isTrailing(int cp) {
        return cp > T_BASE && cp < T_BASE + T_COUNT;
    }

    /** Precomposed syllable with no trailing jamo (T index 0). */
    private static boolean isLvSyllable(int cp) {
        return cp >= S_BASE && cp < S_BASE + SYLLABLE_COUNT && (cp - S_BASE) % T_COUNT == 0;
    }
}
