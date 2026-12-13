package stirling.software.jpdfium.text;

import java.text.Normalizer;

/**
 * Composes decomposed Hangul jamo sequences in extracted text strings into
 * precomposed syllables.
 *
 * <p>Some PDFs encode Korean text as conjoining jamo glyphs
 * (U+1100 to U+11FF, Hangul Jamo Extended-A/B) whose {@code /ToUnicode} mapping
 * yields a leading-jamo, vowel-jamo and optional trailing-jamo sequence
 * instead of a single syllable codepoint (U+AC00 to U+D7A3). The native text
 * layer returns those codepoints verbatim, so extracted text compares and
 * renders as decomposed jamo rather than the syllables a reader sees.
 *
 * <p>This helper applies Unicode NFC normalization, but only when the string
 * actually contains a Hangul jamo codepoint. Strings without jamo are
 * returned unchanged (the same instance), so extraction of every other
 * script, including canonical combining sequences in Latin, Greek or
 * Cyrillic text, stays byte-identical to the native output. Lone or
 * incomplete jamo (a leading or vowel jamo with nothing to compose with)
 * have no composition mapping and pass through unchanged. Hangul
 * Compatibility Jamo (U+3130 to U+318F) are not transformed: NFC defines no
 * composition for them, and compatibility normalization would rewrite
 * unrelated characters as a side effect.
 *
 * <p>Composition is a text-level operation only. Glyph-level records such
 * as {@link TextChar} keep their original per-glyph codepoints and
 * positions; callers that need offsets faithful to the native text page
 * (for example redaction internals) must not compose.
 */
public final class HangulJamoComposer {

    private HangulJamoComposer() {}

    /**
     * Returns {@code text} with decomposed Hangul jamo sequences composed
     * into syllables, or {@code text} itself when it contains no Hangul
     * jamo codepoint.
     *
     * @param text the extracted text, may be {@code null}
     * @return composed text, the original string, or {@code null}
     */
    public static String compose(String text) {
        if (text == null || !containsJamo(text)) return text;
        return Normalizer.normalize(text, Normalizer.Form.NFC);
    }

    /**
     * Returns {@code text} decomposed into Hangul jamo sequences (NFD),
     * or {@code text} itself when it contains no Hangul syllable or jamo.
     * Used to search native text pages that store decomposed jamo with a
     * query written as precomposed syllables.
     *
     * @param text the query text, may be {@code null}
     * @return decomposed text, the original string, or {@code null}
     */
    public static String decompose(String text) {
        if (text == null || !containsHangul(text)) return text;
        return Normalizer.normalize(text, Normalizer.Form.NFD);
    }

    private static boolean containsJamo(String text) {
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (isJamo(cp)) return true;
            i += Character.charCount(cp);
        }
        return false;
    }

    private static boolean containsHangul(String text) {
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (isJamo(cp) || (cp >= 0xAC00 && cp <= 0xD7A3)) return true;
            i += Character.charCount(cp);
        }
        return false;
    }

    private static boolean isJamo(int cp) {
        return (cp >= 0x1100 && cp <= 0x11FF)          // Hangul Jamo
                || (cp >= 0xA960 && cp <= 0xA97F)      // Hangul Jamo Extended-A
                || (cp >= 0xD7B0 && cp <= 0xD7FF);     // Hangul Jamo Extended-B
    }
}
