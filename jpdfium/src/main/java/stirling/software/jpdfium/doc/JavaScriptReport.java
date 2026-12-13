package stirling.software.jpdfium.doc;

import java.util.List;

/**
 * Report of all JavaScript found in a PDF document.
 *
 * <p>JPDFium only extracts script source; it never executes any of it.
 * {@code calculationOrder} lists the field names declared in the
 * /AcroForm /CO array in order ("" for a malformed/unresolved slot);
 * {@code calculationOrderKnown} is false when the loaded native could
 * not read /CO at all, which must not be read as "no /CO declared".
 * {@code focusBlurInspected} is false when the loaded native lacks the
 * EPDF annotation action model, in which case /Fo and /Bl scripts are
 * absent from {@code annotationScripts} because they were not inspected,
 * not because none exist.
 */
public record JavaScriptReport(
        List<JsAction> documentScripts,
        List<JsAction> annotationScripts,
        List<String> calculationOrder,
        boolean calculationOrderKnown,
        boolean focusBlurInspected
) {
    public JavaScriptReport {
        documentScripts = documentScripts == null ? List.of() : List.copyOf(documentScripts);
        annotationScripts = annotationScripts == null ? List.of() : List.copyOf(annotationScripts);
        calculationOrder = calculationOrder == null ? List.of() : List.copyOf(calculationOrder);
    }

    /** Compatibility constructor: calculation order and focus/blur not inspected. */
    public JavaScriptReport(List<JsAction> documentScripts, List<JsAction> annotationScripts) {
        this(documentScripts, annotationScripts, List.of(), false, false);
    }

    public int totalScripts() { return documentScripts.size() + annotationScripts.size(); }

    public long totalCodeSize() {
        long size = 0;
        for (JsAction js : documentScripts) size += js.script().length();
        for (JsAction js : annotationScripts) size += js.script().length();
        return size;
    }

    public boolean hasAnyScript() { return !documentScripts.isEmpty() || !annotationScripts.isEmpty(); }

    /** True when any field in the /CO calculation chain carries a /C action. */
    public boolean hasCalculationChain() { return calculationOrderKnown && !calculationOrder.isEmpty(); }
}
