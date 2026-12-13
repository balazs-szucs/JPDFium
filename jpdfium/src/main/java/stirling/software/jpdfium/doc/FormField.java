package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.model.Rect;
import java.util.List;

/**
 * A form field read from a PDF widget annotation.
 *
 * @param xfaWidget true when the source annotation subtype was
 *                  {@code XFAWidget} (27) instead of {@code Widget} (20), i.e.
 *                  the field exists on disk as an XFA-backed widget whose
 *                  AcroForm entry is the shell mirror of an XFA field. The
 *                  XFA dataset value is not merged in: PDFium has no XFA
 *                  engine in the shipped build, so {@code value} is the
 *                  AcroForm {@code /V} (or the widget dict {@code /V} when the
 *                  form APIs cannot resolve the field), exactly as stored.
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
        boolean xfaWidget
) {
    /** Legacy constructor for fields read from plain {@code Widget} annotations. */
    public FormField(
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
            Rect rect
    ) {
        this(pageIndex, name, type, value, exportValue, checked, readOnly, required,
                tooltip, options, selectedOptionIndices, rect, false);
    }
}
