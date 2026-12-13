package stirling.software.jpdfium.doc;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * A resolved PDF destination: the page and view a GoTo action or link
 * {@code /Dest} entry navigates to.
 *
 * <p>Destination parameters follow ISO 32000 Table 151. The meaning of
 * {@link #params()} (and of {@link #x()}, {@link #y()} and {@link #zoom()})
 * depends on {@link #viewType()}:
 *
 * <table>
 *   <caption>View parameters per view type</caption>
 *   <tr><th>viewType</th><th>params</th><th>x / y / zoom</th></tr>
 *   <tr><td>XYZ</td><td>[left, top, zoom]</td><td>x=left, y=top, zoom=zoom</td></tr>
 *   <tr><td>FIT</td><td>[]</td><td>all empty</td></tr>
 *   <tr><td>FIT_H, FIT_BH</td><td>[top]</td><td>y=top</td></tr>
 *   <tr><td>FIT_V, FIT_BV</td><td>[left]</td><td>x=left</td></tr>
 *   <tr><td>FIT_R</td><td>[left, bottom, right, top]</td><td>x=left, y=bottom (right/top stay in params)</td></tr>
 *   <tr><td>FIT_B</td><td>[]</td><td>all empty</td></tr>
 * </table>
 *
 * <p>A {@code null} entry in {@link #params()} means the destination spells
 * that parameter {@code null} in the PDF ("keep the viewer's current
 * value"). Such entries surface as empty {@link Optional}s in
 * {@code x}/{@code y}/{@code zoom} for XYZ destinations.
 *
 * @param pageIndex 0-based index of the target page in the document this
 *                  destination belongs to, or -1 when it could not be
 *                  resolved in that document. For a remote (GoToR)
 *                  destination this is the page number in the remote file,
 *                  not in the current document.
 * @param viewType  the fit/view type of the destination
 * @param params    raw view parameters in file order (0 to 4 entries);
 *                  {@code null} entries are unspecified parameters
 * @param x         left coordinate when the view type carries one
 * @param y         top (or, for FIT_R, bottom) coordinate when the view type carries one
 * @param zoom      zoom factor for XYZ destinations, when specified
 */
public record PdfDestination(
        int pageIndex,
        ViewType viewType,
        List<Float> params,
        Optional<Float> x,
        Optional<Float> y,
        Optional<Float> zoom
) {
    public PdfDestination {
        viewType = viewType == null ? ViewType.UNKNOWN : viewType;
        params = params == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(params));
        x = x == null ? Optional.empty() : x;
        y = y == null ? Optional.empty() : y;
        zoom = zoom == null ? Optional.empty() : zoom;
    }

    /**
     * Creates a destination deriving {@code x}/{@code y}/{@code zoom} from
     * {@code params} using the semantics in the class documentation.
     */
    public PdfDestination(int pageIndex, ViewType viewType, List<Float> params) {
        this(pageIndex, viewType, params,
                paramAt(params, switch (viewType == null ? ViewType.UNKNOWN : viewType) {
                    case XYZ, FIT_V, FIT_R, FIT_BV -> 0;
                    default -> -1;
                }),
                paramAt(params, switch (viewType == null ? ViewType.UNKNOWN : viewType) {
                    case XYZ -> 1;
                    case FIT_H, FIT_BH -> 0;
                    case FIT_R -> 1;
                    default -> -1;
                }),
                paramAt(params, viewType == ViewType.XYZ ? 2 : -1));
    }

    private static Optional<Float> paramAt(List<Float> params, int index) {
        if (params == null || index < 0 || index >= params.size()) return Optional.empty();
        return Optional.ofNullable(params.get(index));
    }
}
