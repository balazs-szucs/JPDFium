package stirling.software.jpdfium.doc;

import java.nio.charset.StandardCharsets;

/**
 * Java-side detection of XFA form content.
 *
 * <p>This build of PDFium is compiled without the XFA engine
 * ({@code pdf_enable_xfa=false}), so XFA templates are never laid out here:
 * widgets that only exist inside the XFA stream, and {@code /XFAWidget}
 * annotations without a static appearance, render blank and their values are
 * neither readable through the AcroForm field APIs nor writable. Static
 * widget appearances ({@code /AP}) still render (see {@code PdfFormRenderer}
 * and annotation flattening). Detection therefore has to be surfaced to
 * callers instead of letting those fields silently vanish.
 *
 * <p>There is no catalog-dictionary binding in this native build, so a
 * present {@code /XFA} entry (the {@code /AcroForm/XFA} stream or packet
 * array) is detected by scanning serialized PDF bytes for the {@code /XFA}
 * name token in a document that also carries an {@code /AcroForm}. This is a
 * heuristic: callers should scan bytes produced by saving the opened
 * document (which writes classic cross-reference tables) rather than
 * arbitrary source bytes, because an {@code /AcroForm} dictionary packed in
 * a compressed object stream hides the token in the original file.
 * {@code /XFAWidget} annotations are detected natively by subtype and do not
 * depend on this scan.
 */
public final class PdfXfa {

    private PdfXfa() {}

    /** Warning surfaced when an {@code /XFA} stream is present but no XFA widgets were seen. */
    public static final String WARNING_XFA_STREAM =
            "XFA form content detected (/AcroForm/XFA): this build has no XFA engine, "
                    + "so XFA-driven fields may be missing from field lists and render blank; "
                    + "only static widget appearances (/AP) render";

    /** Warning surfaced when {@code /XFAWidget} annotations are present. */
    public static String warningXfaWidgets(int count) {
        return count + " XFA widget(s) detected: XFA widgets have no readable/writable value "
                + "without an XFA engine and render blank unless they carry a static "
                + "appearance (/AP)";
    }

    /**
     * True when {@code pdfBytes} contains an {@code /XFA} name token (bounded by a
     * PDF delimiter, so {@code /XFAWidget} alone does not match) in a document that
     * also contains an {@code /AcroForm} token.
     */
    public static boolean hasXfaStream(byte[] pdfBytes) {
        if (pdfBytes == null || pdfBytes.length == 0) return false;
        String text = new String(pdfBytes, StandardCharsets.ISO_8859_1);
        if (!text.contains("/AcroForm")) return false;
        int idx = 0;
        while ((idx = text.indexOf("/XFA", idx)) >= 0) {
            int after = idx + 4;
            if (after >= text.length() || isDelimiter(text.charAt(after))) return true;
            idx = after;
        }
        return false;
    }

    private static boolean isDelimiter(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\f' || c == '\0'
                || c == '[' || c == ']' || c == '<' || c == '>' || c == '(' || c == ')'
                || c == '/' || c == '%' || c == '{' || c == '}';
    }
}
