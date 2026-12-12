package stirling.software.jpdfium.doc;

/**
 * PDF action types associated with bookmarks and links.
 *
 * <p>Codes 0-5 are the standard PDFium {@code FPDF_ACTION_*} values returned by
 * {@code FPDFAction_GetType}. PDFium reports Named, JavaScript, and SubmitForm
 * actions as {@link #UNSUPPORTED}; codes 10, 11, and 14 are the EmbedPDF fork's
 * action-model node types for those actions (see {@link #fromEpdfType(int, String)}),
 * surfaced when the fork model is available so callers can distinguish them.
 * No action of any type is ever executed by this library: actions are reported
 * as inert data only.
 */
public enum ActionType {
    UNSUPPORTED(0),
    GOTO(1),
    REMOTE_GOTO(2),
    URI(3),
    LAUNCH(4),
    EMBEDDED_GOTO(5),
    NAMED(10),
    SUBMIT_FORM(11),
    JAVASCRIPT(14);

    private final int code;

    ActionType(int code) { this.code = code; }

    public int code() { return code; }

    public static ActionType fromCode(long code) {
        return switch ((int) code) {
            case 0 -> UNSUPPORTED;
            case 1 -> GOTO;
            case 2 -> REMOTE_GOTO;
            case 3 -> URI;
            case 4 -> LAUNCH;
            case 5 -> EMBEDDED_GOTO;
            default -> UNSUPPORTED;
        };
    }

    /** Maps an EmbedPDF action-model node */
    public static ActionType fromEpdfType(int nodeType, String subtype) {
        if (subtype != null && !subtype.isEmpty()) {
            return switch (subtype) {
                case "GoTo" -> GOTO;
                case "GoToR" -> REMOTE_GOTO;
                case "GoToE" -> EMBEDDED_GOTO;
                case "Launch" -> LAUNCH;
                case "URI" -> URI;
                case "Named" -> NAMED;
                case "JavaScript" -> JAVASCRIPT;
                case "SubmitForm" -> SUBMIT_FORM;
                default -> UNSUPPORTED;
            };
        }
        return switch (nodeType) {
            case 1 -> GOTO;
            case 2 -> REMOTE_GOTO;
            case 3 -> EMBEDDED_GOTO;
            case 4 -> LAUNCH;
            case 6 -> URI;
            case 10 -> NAMED;
            case 11 -> SUBMIT_FORM;
            case 14 -> JAVASCRIPT;
            default -> UNSUPPORTED;
        };
    }
}
