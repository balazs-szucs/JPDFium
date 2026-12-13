package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.model.Rect;
import java.util.ArrayList;
import java.util.List;

/**
 * A form field read from a PDF widget annotation.
 *
 * <p>JPDFium never executes JavaScript. {@code additionalActionTriggers}
 * therefore lists triggers whose scripts exist in the file but were not
 * run here, and {@code calculationOrderIndex} is the field's position in
 * the document's /AcroForm calculation order (/CO): {@code >= 0} when
 * listed, {@code -1} when the order was read and the field is not in it,
 * and {@code -2} when the order could not be read at all (the loaded
 * native lacks the EPDF calculation-order API). A field with a /C
 * calculate action holds only its stored /V here; that value may be
 * stale relative to the fields it calculates from. See
 * {@link #warnings()}.
 */
public record FormField(
        int pageIndex,
        String name,
        FormFieldType type,
        String value,
        String exportValue,
        boolean checked,
        boolean readOnly,
        boolean required,
        String tooltip,
        List<String> options,
        List<Integer> selectedOptionIndices,
        Rect rect,
        List<FormFieldActionTrigger> additionalActionTriggers,
        int calculationOrderIndex
) {
    public FormField {
        additionalActionTriggers = additionalActionTriggers == null
                ? List.of() : List.copyOf(additionalActionTriggers);
        options = options == null ? List.of() : List.copyOf(options);
        selectedOptionIndices = selectedOptionIndices == null
                ? List.of() : List.copyOf(selectedOptionIndices);
    }

    /** Compatibility constructor: no additional-action or calculation-order data. */
    public FormField(int pageIndex, String name, FormFieldType type, String value,
                     String exportValue, boolean checked, boolean readOnly, boolean required,
                     String tooltip, List<String> options,
                     List<Integer> selectedOptionIndices, Rect rect) {
        this(pageIndex, name, type, value, exportValue, checked, readOnly, required,
                tooltip, options, selectedOptionIndices, rect, List.of(), -2);
    }

    /** True when this field carries any JavaScript additional action. */
    public boolean hasAdditionalActions() { return !additionalActionTriggers.isEmpty(); }

    /** True when this field has a /C JavaScript calculate action. */
    public boolean hasCalculateAction() {
        return additionalActionTriggers.contains(FormFieldActionTrigger.CALCULATE);
    }

    /**
     * True when {@link #value()} may not reflect the current values of the
     * fields this field calculates from, because its /C script (and the
     * /CO chain) is never executed by JPDFium.
     */
    public boolean valueMayBeStale() { return hasCalculateAction(); }

    /**
     * Honesty warnings for consumers of {@link #value()}: every returned
     * warning names JavaScript that exists in the file, was not executed,
     * and may therefore make the reported value differ from a viewer's.
     */
    public List<String> warnings() {
        List<String> out = new ArrayList<>();
        if (hasCalculateAction()) {
            out.add("Field '" + name + "' has a /C JavaScript calculate action; "
                    + "JPDFium never executes JavaScript and does not run the /CO "
                    + "calculation chain, so the reported value is the stored /V "
                    + "and may be stale.");
        }
        List<String> otherKeys = new ArrayList<>();
        for (FormFieldActionTrigger t : additionalActionTriggers) {
            if (t != FormFieldActionTrigger.CALCULATE) otherKeys.add(t.pdfKey());
        }
        if (!otherKeys.isEmpty()) {
            out.add("Field '" + name + "' has JavaScript additional actions ("
                    + String.join(", ", otherKeys) + ") that JPDFium does not execute; "
                    + "the reported value bypasses them.");
        }
        return List.copyOf(out);
    }
}
