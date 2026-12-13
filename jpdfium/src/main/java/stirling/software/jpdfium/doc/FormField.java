package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.model.Rect;
import java.util.List;

/**
 * A form field read from a PDF widget annotation.
 *
 * @param xfaWidget true when the annotation subtype is {@code /XFAWidget} (27).
 *     This build has no XFA engine, so such fields usually carry no usable
 *     name/value and render blank unless {@link #hasAppearance()} is true;
 *     they are reported (instead of silently skipped) so callers can tell why.
 * @param hasAppearance true when the widget carries a stored static appearance
 *     stream ({@code /AP}), which renders even without an XFA/form engine pass.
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
        boolean xfaWidget,
        boolean hasAppearance
) {
    /** Compatibility constructor: a plain (non-XFA) widget with no stored appearance. */
    public FormField(int pageIndex, String name, FormFieldType type, String value,
                     String exportValue, boolean checked, boolean readOnly, boolean required,
                     String tooltip, List<String> options,
                     List<Integer> selectedOptionIndices, Rect rect) {
        this(pageIndex, name, type, value, exportValue, checked, readOnly, required,
                tooltip, options, selectedOptionIndices, rect, false, false);
    }
}
