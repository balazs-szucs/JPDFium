package stirling.software.jpdfium.model;

/**
 * Standard PDF base fonts.
 *
 * <p>These 14 fonts are guaranteed to be available in all PDF viewers
 * per the PDF specification.
 */
public enum FontName {

    /** Helvetica - standard sans-serif font */
    HELVETICA("Helvetica"),

    /** Helvetica Bold */
    HELVETICA_BOLD("Helvetica-Bold"),

    /** Helvetica Oblique (Italic) */
    HELVETICA_OBLIQUE("Helvetica-Oblique"),

    /** Helvetica Bold Oblique */
    HELVETICA_BOLD_OBLIQUE("Helvetica-BoldOblique"),

    /** Times Roman - standard serif font */
    TIMES_ROMAN("Times-Roman"),

    /** Times Bold */
    TIMES_BOLD("Times-Bold"),

    /** Times Italic */
    TIMES_ITALIC("Times-Italic"),

    /** Times Bold Italic */
    TIMES_BOLD_ITALIC("Times-BoldItalic"),

    /** Courier - standard monospace font */
    COURIER("Courier"),

    /** Courier Bold */
    COURIER_BOLD("Courier-Bold"),

    /** Courier Oblique */
    COURIER_OBLIQUE("Courier-Oblique"),

    /** Courier Bold Oblique */
    COURIER_BOLD_OBLIQUE("Courier-BoldOblique"),

    /** Symbol - symbolic characters */
    SYMBOL("Symbol"),

    /** Zapf Dingbats - decorative symbols */
    ZAPF_DINGBATS("ZapfDingbats");

    private final String name;

    FontName(String name) {
        this.name = name;
    }

    /**
     * Returns the PDF font name.
     *
     * @return the font name as used in PDF content streams
     */
    public String fontName() {
        return name;
    }

    /**
     * Parse a font name string to enum.
     *
     * <p>Exact standard names match first. Any other name is classified by the generic class its
     * family name implies (the same name knowledge used for missing-font fallbacks elsewhere:
     * serif families to a Times variant, monospace families to a Courier variant, symbol families
     * to {@link #SYMBOL}/{@link #ZAPF_DINGBATS}), keeping any bold/italic style the name carries,
     * instead of collapsing every unknown face to {@link #HELVETICA}. Names with no recognizable
     * class still return {@link #HELVETICA} (with the detected style applied). This API sees only
     * the name; a descriptor's serif/fixed-pitch flags cannot refine it.
     *
     * @param name font name string
     * @return the matching enum, or {@link #HELVETICA} if not found
     */
    public static FontName fromName(String name) {
        if (name == null) {
            return HELVETICA;
        }
        for (FontName font : values()) {
            if (font.name.equals(name)) {
                return font;
            }
        }
        String key = classifyKey(name);
        if (key.isEmpty()) {
            return HELVETICA;
        }
        boolean bold = key.contains("bold") || key.contains("heavy")
                || key.endsWith("black")
                || key.contains("demi") && !key.contains("demilight");
        boolean italic = key.contains("italic") || key.contains("oblique") || key.endsWith("ital");
        if (key.contains("dingbats")) {
            return ZAPF_DINGBATS;
        }
        if (key.contains("wingdings") || key.contains("webdings")) {
            return SYMBOL;
        }
        if (looksMono(key)) {
            return bold
                    ? italic ? COURIER_BOLD_OBLIQUE : COURIER_BOLD
                    : italic ? COURIER_OBLIQUE : COURIER;
        }
        if (looksSerif(key)) {
            return bold
                    ? italic ? TIMES_BOLD_ITALIC : TIMES_BOLD
                    : italic ? TIMES_ITALIC : TIMES_ROMAN;
        }
        return bold
                ? italic ? HELVETICA_BOLD_OBLIQUE : HELVETICA_BOLD
                : italic ? HELVETICA_OBLIQUE : HELVETICA;
    }

    /** Lower-cased alphanumeric key with any subset prefix and leading slash removed. */
    private static String classifyKey(String name) {
        String value = name.startsWith("/") ? name.substring(1) : name;
        if (value.length() > 7 && value.charAt(6) == '+') {
            boolean subset = true;
            for (int i = 0; i < 6; i++) {
                if (value.charAt(i) < 'A' || value.charAt(i) > 'Z') {
                    subset = false;
                    break;
                }
            }
            if (subset) {
                value = value.substring(7);
            }
        }
        StringBuilder key = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                key.append(Character.toLowerCase(c));
            }
        }
        return key.toString();
    }

    private static boolean looksMono(String key) {
        return key.contains("mono") || key.contains("courier") || key.contains("consol")
                || key.contains("code") || key.contains("typewriter")
                || key.contains("menlo") || key.contains("monaco") || key.startsWith("hack");
    }

    private static boolean looksSerif(String key) {
        return key.contains("times") || key.contains("roman")
                || key.contains("serif") && !key.contains("sans")
                || key.contains("georgia") || key.contains("cambria") || key.contains("garamond")
                || key.startsWith("book") || key.contains("palatino") || key.contains("century")
                || key.contains("minion") || key.contains("baskerville") || key.contains("caslon")
                || key.contains("mincho") || key.contains("song") || key.contains("constantia")
                || key.contains("playfair") || key.contains("merriweather") || key.contains("lora")
                || key.contains("crimson") || key.contains("alegreya") || key.contains("spectral")
                || key.contains("bitter") || key.contains("vollkorn") || key.contains("simsun")
                || key.contains("slab");
    }
}
