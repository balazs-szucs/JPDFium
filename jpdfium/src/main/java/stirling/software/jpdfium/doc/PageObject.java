package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.model.Rect;
import java.lang.foreign.MemorySegment;
import java.util.List;

/**
 * A page object (text, image, path, shading, or form XObject).
 *
 * <p>The {@code matrix} array and {@code markTags} list are defensively copied
 * on construction, and {@link #matrix()} returns a fresh copy on every access,
 * so retained instances (such as the per-page enumeration snapshot served by
 * {@code PdfPage.pageObjects()}) cannot be modified through them.
 */
public record PageObject(
        int index,
        PageObjectType type,
        Rect bounds,
        float[] matrix,
        boolean hasTransparency,
        int fillR, int fillG, int fillB, int fillA,
        int strokeR, int strokeG, int strokeB, int strokeA,
        float strokeWidth,
        List<String> markTags,
        MemorySegment rawHandle
) {
    public PageObject {
        matrix = matrix == null ? new float[0] : matrix.clone();
        markTags = markTags == null ? List.of() : List.copyOf(markTags);
    }

    /** Returns a defensive copy of the object transform matrix. */
    @Override
    public float[] matrix() {
        return matrix.clone();
    }
}
