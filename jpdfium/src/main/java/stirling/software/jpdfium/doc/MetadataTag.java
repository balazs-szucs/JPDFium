package stirling.software.jpdfium.doc;

import java.util.regex.Pattern;

/**
 * Standard PDF document metadata tags.
 */
public enum MetadataTag {
    TITLE("Title"),
    AUTHOR("Author"),
    SUBJECT("Subject"),
    KEYWORDS("Keywords"),
    CREATOR("Creator"),
    PRODUCER("Producer"),
    CREATION_DATE("CreationDate"),
    MOD_DATE("ModDate");

    private final String pdfKey;

    MetadataTag(String pdfKey) {
        this.pdfKey = pdfKey;
    }

    /** The PDF metadata key string (e.g. "Title", "Author"). */
    public String pdfKey() {
        return pdfKey;
    }

    /**
     * Canonical form of a standard key: a case-insensitive (and optional
     * leading {@code /}) match against the standard tags returns the
     * canonical spelling, so {@code "title"} and {@code "/Title"} both map
     * to {@code "Title"} instead of writing a second, distinct PDF name.
     * Non-standard keys are returned unchanged.
     */
    public static String canonicalKey(String key) {
        if (key == null) return null;
        String bare = key.startsWith("/") ? key.substring(1) : key;
        for (MetadataTag tag : values()) {
            if (tag.pdfKey.equalsIgnoreCase(bare)) return tag.pdfKey;
        }
        return key;
    }

    /** True when {@code key} names a date field, case-insensitively, {@code /} optional. */
    public static boolean isDateKey(String key) {
        String bare = key == null ? "" : (key.startsWith("/") ? key.substring(1) : key);
        return CREATION_DATE.pdfKey.equalsIgnoreCase(bare) || MOD_DATE.pdfKey.equalsIgnoreCase(bare);
    }

    // ISO 32000-2 date grammar: D:YYYY[MM[DD[HH[mm[SS]]]]][TZ], TZ = Z | (+|-)HH'mm'
    private static final Pattern PDF_DATE = Pattern.compile(
            "D:\\d{4}"
                    + "(?:(0[1-9]|1[0-2])"
                    + "(?:(0[1-9]|[12]\\d|3[01])"
                    + "(?:([01]\\d|2[0-3])"
                    + "(?:([0-5]\\d)"
                    + "(?:([0-5]\\d))?)?)?)?)?"
                    + "(?:Z|[+-]\\d{2}'(?:[0-5]\\d)?'?)?");

    /**
     * True when {@code value} follows the PDF date grammar
     * ({@code D:20240101120000+01'00'} and partial forms like {@code D:2024}
     * are valid; ISO strings and free text are not). The empty string is
     * accepted: readers treat it as "no date".
     */
    public static boolean isValidPdfDate(String value) {
        return value != null && (value.isEmpty() || PDF_DATE.matcher(value).matches());
    }
}
