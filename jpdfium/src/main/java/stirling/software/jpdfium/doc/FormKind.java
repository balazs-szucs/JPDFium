package stirling.software.jpdfium.doc;

/**
 * Declared document form kind, as reported by {@code EPDFForm_GetFormKind}
 * ({@code epdf_form.h}) over the model built by {@code EPDFForm_LoadModel}.
 *
 * <p>Values match the {@code EPDF_FORMKIND_*} constants:
 * <pre>
 *   EPDF_FORMKIND_NONE     = 0
 *   EPDF_FORMKIND_ACROFORM = 1
 *   EPDF_FORMKIND_XFA      = 2
 * </pre>
 *
 * <p>{@link #XFA} means the catalog {@code /AcroForm} dictionary carries an
 * {@code /XFA} entry (a stream, or an array of {@code (name, stream)} pairs).
 * Per the native contract, fields then describe the AcroForm shell only: the
 * shipped PDFium build has no XFA engine, so XFA template/dataset content is
 * neither laid out nor rendered, and fields that exist only inside the XFA
 * packet (no on-disk widget annotation) are not enumerated. Widget
 * annotations that do exist on a page are still reported by
 * {@link PdfFormReader} with {@link FormField#xfaWidget()} set.
 *
 * <p>{@link #UNKNOWN} is a Java-side sentinel for "the native probe was
 * unavailable" (older native without {@code EPDFForm_GetFormKind}, or a model
 * that could not be built); it is not a native code.
 */
public enum FormKind {
    UNKNOWN(-1),
    NONE(0),
    ACROFORM(1),
    XFA(2);

    private final int code;

    FormKind(int code) { this.code = code; }

    public int code() { return code; }

    public static FormKind fromCode(int code) {
        for (FormKind k : values()) {
            if (k.code == code) return k;
        }
        return UNKNOWN;
    }
}
