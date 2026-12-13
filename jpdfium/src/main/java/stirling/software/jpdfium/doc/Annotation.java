package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.model.Rect;

import java.util.Optional;

/**
 * An annotation on a PDF page.
 *
 * @param index   the annotation index within the page
 * @param type    the annotation subtype
 * @param rect    the bounding rectangle in PDF page coordinates
 * @param flags   annotation flags (visibility, print, etc.)
 * @param contents the annotation text content, if any
 */
public record Annotation(
        int index,
        AnnotationType type,
        Rect rect,
        int flags,
        Optional<String> contents
) {
    /** Returns true if this annotation is visible when printing. */
    public boolean isPrintable() {
        return (flags & 0x04) != 0; // FPDF_ANNOT_FLAG_PRINT
    }

    /** Returns true if this annotation is hidden. */
    public boolean isHidden() {
        return (flags & 0x02) != 0; // FPDF_ANNOT_FLAG_HIDDEN
    }

    /** Returns true if this annotation is invisible (ISO 32000 flag bit 1). */
    public boolean isInvisible() {
        return (flags & 0x01) != 0;
    }

    /**
     * Returns true if this annotation carries the no-view flag (ISO 32000 flag bit 6): it is
     * not drawn on screen, but may still print when {@link #isPrintable()} is also set.
     */
    public boolean isNoView() {
        return (flags & 0x20) != 0; // FPDF_ANNOT_FLAG_NO_VIEW
    }

    /** Returns true if this annotation is a redaction annotation. */
    public boolean isRedaction() {
        return type == AnnotationType.REDACT;
    }
}
