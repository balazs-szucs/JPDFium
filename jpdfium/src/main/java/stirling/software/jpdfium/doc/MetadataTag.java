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

    public static String canonicalKey(String key) {
        if (key == null) return null;
        String bare = key.startsWith("/") ? key.substring(1) : key;
        for (MetadataTag tag : values()) {
            if (tag.pdfKey.equalsIgnoreCase(bare)) return tag.pdfKey;
        }
        return key;
    }

    public static boolean isDateKey(String key) {
        String bare = key == null ? "" : (key.startsWith("/") ? key.substring(1) : key);
        return CREATION_DATE.pdfKey.equalsIgnoreCase(bare) || MOD_DATE.pdfKey.equalsIgnoreCase(bare);
    }

    private static final Pattern PDF_DATE = Pattern.compile(
            "D:\\d{4}"
                    + "(?:(0[1-9]|1[0-2])"
                    + "(?:(0[1-9]|[12]\\d|3[01])"
                    + "(?:([01]\\d|2[0-3])"
                    + "(?:([0-5]\\d)"
                    + "(?:([0-5]\\d))?)?)?)?)?"
                    + "(?:Z|[+-]\\d{2}'(?:[0-5]\\d)?'?)?");

    public static boolean isValidPdfDate(String value) {
        return value != null && (value.isEmpty() || PDF_DATE.matcher(value).matches());
    }
}
