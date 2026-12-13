package stirling.software.jpdfium.doc;

/**
 * A field additional-action (/AA) trigger whose JavaScript JPDFium can
 * <em>inspect</em> but never executes.
 *
 * <p>Keys are the PDF names inside a field's (or merged widget's) {@code /AA}
 * dictionary: {@code K} keystroke, {@code F} format, {@code V} validate,
 * {@code C} calculate, {@code Fo} focus, {@code Bl} blur. JPDFium has no
 * JavaScript engine: programmatic filling bypasses {@code K}/{@code F}/
 * {@code V} scripts and the {@code /C} calculation chain ({@code /CO}) is
 * not run, so values produced here can differ from what a viewer would
 * compute. Presence in this enum therefore means "a non-empty JavaScript
 * action exists for this trigger", not "this action ran".
 */
public enum FormFieldActionTrigger {
    KEYSTROKE("K", "KeyStroke"),
    FORMAT("F", "Format"),
    VALIDATE("V", "Validate"),
    CALCULATE("C", "Calculate"),
    FOCUS("Fo", "Focus"),
    BLUR("Bl", "Blur");

    private final String pdfKey;
    private final String legacyLabel;

    FormFieldActionTrigger(String pdfKey, String legacyLabel) {
        this.pdfKey = pdfKey;
        this.legacyLabel = legacyLabel;
    }

    /** The /AA dictionary key, e.g. {@code "K"} or {@code "Fo"}. */
    public String pdfKey() { return pdfKey; }

    /** Human-readable label used by {@link JsAction#trigger()} reports. */
    public String label() { return legacyLabel; }
}
