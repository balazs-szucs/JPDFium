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

    /** Strip every leading {@code /} (PDF name prefix) from a metadata key. */
    public static String stripLeadingSlashes(String key) {
        if (key == null) return null;
        int i = 0;
        while (i < key.length() && key.charAt(i) == '/') i++;
        return key.substring(i);
    }

    /**
     * Canonical form of a standard key: a case-insensitive (and optional
     * leading {@code /}s) match against the standard tags returns the
     * canonical spelling, so {@code "title"}, {@code "/Title"} and
     * {@code "//title"} all map to {@code "Title"} instead of writing a
     * second, distinct PDF name. Non-standard keys are returned unchanged.
     */
    public static String canonicalKey(String key) {
        if (key == null) return null;
        String bare = stripLeadingSlashes(key);
        for (MetadataTag tag : values()) {
            if (tag.pdfKey.equalsIgnoreCase(bare)) return tag.pdfKey;
        }
        return key;
    }

    /** True when {@code key} names a date field, case-insensitively, leading {@code /}s ignored. */
    public static boolean isDateKey(String key) {
        String bare = key == null ? "" : stripLeadingSlashes(key);
        return CREATION_DATE.pdfKey.equalsIgnoreCase(bare) || MOD_DATE.pdfKey.equalsIgnoreCase(bare);
    }

    /** True when {@code key} names the {@code /Trapped} field, case-insensitively, leading {@code /}s ignored. */
    public static boolean isTrappedKey(String key) {
        return key != null && "Trapped".equalsIgnoreCase(stripLeadingSlashes(key));
    }

    /**
     * Normalized {@code /Trapped} value ({@code "True"}/{@code "False"}/
     * {@code "Unknown"}), accepting any case and leading {@code /}s, or
     * {@code null} when {@code value} is none of those.
     */
    public static String canonicalTrapped(String value) {
        if (value == null) return null;
        String bare = stripLeadingSlashes(value);
        for (String allowed : new String[] {"True", "False", "Unknown"}) {
            if (allowed.equalsIgnoreCase(bare)) return allowed;
        }
        return null;
    }

    /**
     * True when {@code text} holds an unpaired surrogate. Such strings are
     * not valid Unicode text: both metadata writers silently replace the
     * broken unit (with {@code '?'} or U+FFFD), so they are rejected up
     * front instead of being mangled in the output file.
     */
    public static boolean containsUnpairedSurrogate(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1))) return true;
                i++;
            } else if (Character.isLowSurrogate(c)) {
                return true;
            }
        }
        return false;
    }

    // ISO 32000-2 date grammar: D:YYYY[MM[DD[HH[mm[SS]]]]][TZ], TZ = Z | (+|-)HH'mm'
    private static final Pattern PDF_DATE = Pattern.compile(
            "D:\\d{4}"
                    + "(?:(0[1-9]|1[0-2])"
                    + "(?:(0[1-9]|[12]\\d|3[01])"
                    + "(?:([01]\\d|2[0-3])"
                    + "(?:([0-5]\\d)"
                    + "(?:([0-5]\\d))?)?)?)?)?"
                    + "(?:Z|[+-](?:[01]\\d|2[0-3])'(?:[0-5]\\d)?'?)?");

    /**
     * True when {@code value} follows the PDF date grammar
     * ({@code D:20240101120000+01'00'} and partial forms like {@code D:2024}
     * are valid; ISO strings and free text are not), including the
     * calendar check the grammar alone cannot express: a present day must
     * exist in its month ({@code D:20230229} and {@code D:20240431} are
     * rejected). The empty string is accepted: readers treat it as
     * "no date".
     */
    public static boolean isValidPdfDate(String value) {
        if (value == null || value.isEmpty()) return value != null;
        var m = PDF_DATE.matcher(value);
        if (!m.matches()) return false;
        if (m.group(1) != null && m.group(2) != null) {
            int year = Integer.parseInt(value.substring(2, 6));
            int month = Integer.parseInt(m.group(1));
            int day = Integer.parseInt(m.group(2));
            return day <= daysInMonth(year, month);
        }
        return true;
    }

    private static int daysInMonth(int year, int month) {
        return switch (month) {
            case 2 -> isLeapYear(year) ? 29 : 28;
            case 4, 6, 9, 11 -> 30;
            default -> 31;
        };
    }

    private static boolean isLeapYear(int year) {
        return year % 4 == 0 && (year % 100 != 0 || year % 400 == 0);
    }
}
