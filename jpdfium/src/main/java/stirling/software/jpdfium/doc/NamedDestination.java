package stirling.software.jpdfium.doc;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A named destination in a PDF document.
 *
 * <p>{@code x}/{@code y}/{@code zoom} carry the destination's semantic
 * coordinates for its {@link #viewType()} (see {@link PdfDestination} for the
 * per-view-type meaning); parameters the file spells {@code null} read as
 * {@code 0} here. {@link #params()} preserves the raw parameters, including
 * {@code null} entries and FIT_R's right/top, which have no dedicated fields.
 *
 * @param name      the destination name
 * @param pageIndex 0-based target page index
 * @param x         left coordinate when the view type carries one, else 0
 * @param y         top (FIT_R: bottom) coordinate when the view type carries one, else 0
 * @param zoom      zoom factor for XYZ destinations, else 0
 * @param viewType  the fit/view type of the destination
 * @param params    raw view parameters in file order; {@code null} entries are
 *                  parameters the file spells {@code null}
 */
public record NamedDestination(
        String name,
        int pageIndex,
        float x,
        float y,
        float zoom,
        ViewType viewType,
        List<Float> params
) {
    public NamedDestination {
        name = name == null ? "" : name;
        viewType = viewType == null ? ViewType.UNKNOWN : viewType;
        params = params == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(params));
    }

    /**
     * Creates a named destination without raw parameters; {@link #params()}
     * is derived from {@code x}/{@code y}/{@code zoom} where the view type
     * allows it (FIT_R right/top are not recoverable through this constructor).
     */
    public NamedDestination(String name, int pageIndex, float x, float y, float zoom, ViewType viewType) {
        this(name, pageIndex, x, y, zoom, viewType, deriveParams(viewType, x, y, zoom));
    }

    /** The resolved destination this name points to, with raw parameters. */
    public PdfDestination destination() {
        return new PdfDestination(pageIndex, viewType, params);
    }

    private static List<Float> deriveParams(ViewType viewType, float x, float y, float zoom) {
        if (viewType == null) return List.of();
        return switch (viewType) {
            case XYZ -> List.of(x, y, zoom);
            case FIT_H, FIT_BH -> List.of(y);
            case FIT_V, FIT_BV -> List.of(x);
            case FIT_R -> List.of(x, y);
            default -> List.of();
        };
    }
}
