package stirling.software.jpdfium.fonts;

import java.util.List;

/**
 * Represents font information extracted from a PDF.
 *
 * @param name     font name (e.g., "Helvetica", "TimesNewRoman-Bold")
 * @param type     font type (e.g., "Type1", "TrueType", "CIDFontType2")
 * @param embedded whether the font data is embedded in the PDF
 */
public record FontInfo(String name, String type, boolean embedded) {

    /**
     * Check if this is a standard 14 PDF font (always available, never needs embedding).
     *
     * <p>The name must match a standard name exactly (case-insensitively) once an
     * {@code ABCDEF+} subset prefix is stripped: lookalikes such as
     * {@code HelveticaNeue-Bold}, {@code Symbola} or {@code MyCourierNew} are not
     * standard fonts even though they contain a standard name as a substring.
     */
    public boolean isStandard14() {
        if (name == null) return false;
        String base = name;
        if (base.length() > 7 && base.charAt(6) == '+') {
            boolean subset = true;
            for (int i = 0; i < 6; i++) {
                if (base.charAt(i) < 'A' || base.charAt(i) > 'Z') { subset = false; break; }
            }
            if (subset) base = base.substring(7);
        }
        for (String s : STANDARD_14) {
            if (s.equalsIgnoreCase(base)) return true;
        }
        return false;
    }

    /** The 14 standard PDF fonts guaranteed to be available in all PDF viewers. */
    public static final List<String> STANDARD_14 = List.of(
            "Courier", "Courier-Bold", "Courier-Oblique", "Courier-BoldOblique",
            "Helvetica", "Helvetica-Bold", "Helvetica-Oblique", "Helvetica-BoldOblique",
            "Times-Roman", "Times-Bold", "Times-Italic", "Times-BoldItalic",
            "Symbol", "ZapfDingbats"
    );
}
