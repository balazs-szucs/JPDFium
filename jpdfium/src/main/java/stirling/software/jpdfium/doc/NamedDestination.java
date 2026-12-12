package stirling.software.jpdfium.doc;

import java.util.List;

/**
 * A named destination in a PDF document.
 *
 * <p>{@code x}/{@code y}/{@code zoom} are interpreted according to {@code viewType}
 * (mirroring PDF destination semantics, all coordinates in PDF user space):
 * <ul>
 *   <li>XYZ: {@code x}=left, {@code y}=top, {@code zoom}=zoom factor</li>
 *   <li>FIT_H / FIT_BH: {@code y}=top ({@code x} unused, 0)</li>
 *   <li>FIT_V / FIT_BV: {@code x}=left ({@code y} unused, 0)</li>
 *   <li>FIT_R: {@code x}=left, {@code y}=bottom ({@code zoom} unused, 0;
 *       right/top are only in {@code viewParams})</li>
 *   <li>FIT / FIT_B / UNKNOWN: all zero</li>
 * </ul>
 * Absent (null) destination parameters are reported as 0 by PDFium.
 *
 * @param name       the destination name
 * @param pageIndex  target page (0-based), or -1 if unresolvable/out of range
 * @param x          see above
 * @param y          see above
 * @param zoom       see above
 * @param viewType   destination view type
 * @param viewParams raw destination view parameters exactly as returned by the
 *                   reader (XYZ: left, top, zoom; FIT_H/FIT_BH: top;
 *                   FIT_V/FIT_BV: left; FIT_R: left, bottom, right, top;
 *                   empty for FIT/FIT_B)
 */
public record NamedDestination(
        String name,
        int pageIndex,
        float x,
        float y,
        float zoom,
        ViewType viewType,
        List<Float> viewParams
) {
    public NamedDestination {
        viewType = viewType != null ? viewType : ViewType.UNKNOWN;
        viewParams = viewParams != null ? List.copyOf(viewParams) : List.of();
    }

    /** Backwards-compatible constructor without raw view parameters */
    public NamedDestination(
            String name,
            int pageIndex,
            float x,
            float y,
            float zoom,
            ViewType viewType
    ) {
        this(name, pageIndex, x, y, zoom, viewType, List.of());
    }
}
