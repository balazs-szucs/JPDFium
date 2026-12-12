package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.model.Rect;

import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;

/**
 * An annotation on a PDF page.
 *
 * @param index   the annotation index within the page
 * @param type    the annotation subtype
 * @param rect    the bounding rectangle in PDF page coordinates
 * @param flags   annotation flags (visibility, print, etc.)
 * @param contents the annotation text content, if any
 * @param title   the annotation title/author ({@code /T}), if any
 * @param modDate the last-modification date string ({@code /M}, PDF date syntax), if any
 * @param subject the annotation subject ({@code /Subj}), if any
 * @param name    the annotation unique name ({@code /NM}), if any
 * @param color   the {@code /C} colour as {@code {r, g, b}} in 0-255, if set and readable
 * @param border  the {@code /Border} corner radii and width as
 *                {@code {horizontalCorner, verticalCorner, width}} (points), if readable
 * @param opacity the {@code /CA} opacity in 0..1, if set
 * @param hasAppearance true when the annotation carries an {@code /AP} entry
 */
public record Annotation(
        int index,
        AnnotationType type,
        Rect rect,
        int flags,
        Optional<String> contents,
        Optional<String> title,
        Optional<String> modDate,
        Optional<String> subject,
        Optional<String> name,
        Optional<int[]> color,
        Optional<float[]> border,
        Optional<Float> opacity,
        boolean hasAppearance
) {
    public Annotation {
        Objects.requireNonNull(contents, "contents");
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(modDate, "modDate");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(color, "color");
        Objects.requireNonNull(border, "border");
        Objects.requireNonNull(opacity, "opacity");
        color = color.map(int[]::clone);
        border = border.map(float[]::clone);
    }

    public Annotation(
            int index,
            AnnotationType type,
            Rect rect,
            int flags,
            Optional<String> contents) {
        this(index, type, rect, flags, contents,
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.empty(), Optional.empty(), false);
    }

    @Override
    public Optional<int[]> color() {
        return color.map(int[]::clone);
    }

    @Override
    public Optional<float[]> border() {
        return border.map(float[]::clone);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof Annotation that)) return false;
        return index == that.index
                && flags == that.flags
                && hasAppearance == that.hasAppearance
                && type == that.type
                && Objects.equals(rect, that.rect)
                && contents.equals(that.contents)
                && title.equals(that.title)
                && modDate.equals(that.modDate)
                && subject.equals(that.subject)
                && name.equals(that.name)
                && Arrays.equals(color.orElse(null), that.color.orElse(null))
                && Arrays.equals(border.orElse(null), that.border.orElse(null))
                && opacity.equals(that.opacity);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(
                index, type, rect, flags, contents, title, modDate, subject, name, opacity, hasAppearance);
        result = 31 * result + Arrays.hashCode(color.orElse(null));
        result = 31 * result + Arrays.hashCode(border.orElse(null));
        return result;
    }

    /** Returns true if this annotation is visible when printing. */
    public boolean isPrintable() {
        return (flags & 0x04) != 0; // FPDF_ANNOT_FLAG_PRINT
    }

    /** Returns true if this annotation is hidden. */
    public boolean isHidden() {
        return (flags & 0x02) != 0; // FPDF_ANNOT_FLAG_HIDDEN
    }

    /** Returns true if this annotation is a redaction annotation. */
    public boolean isRedaction() {
        return type == AnnotationType.REDACT;
    }
}
