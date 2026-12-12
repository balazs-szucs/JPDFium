package stirling.software.jpdfium.doc;

import java.util.List;
import java.util.Optional;

/**
 * A bookmark (outline item) in a PDF document.
 *
 * @param title       the bookmark text
 * @param pageIndex   the target page (0-based), or -1 if the destination is external,
 *                    unresolvable, or out of range for the document
 * @param children    child bookmarks (may be empty)
 * @param actionType  the action type (GOTO, URI, LAUNCH, etc.)
 * @param uri         the URI if action type is URI
 * @param filePath    the file path if action type is LAUNCH, REMOTE_GOTO or EMBEDDED_GOTO
 * @param viewType    destination view (XYZ, FIT_H, ...) when the bookmark resolves to an
 *                    internal destination; {@link ViewType#UNKNOWN} otherwise
 * @param destParams  raw destination view parameters as stored in the file (for XYZ:
 *                    left, top, zoom; for FIT_H/FIT_BH: top; for FIT_V/FIT_BV: left;
 *                    for FIT_R: left, bottom, right, top; empty for FIT/FIT_B).
 *                    PDFium reports absent (null) parameters as 0.
 * @param count       the item's raw outline {@code /Count}: negative means the item is
 *                    closed (children hidden), positive means open (that many visible
 *                    descendants), 0 for leaves and for items with no {@code /Count}
 */
public record Bookmark(
        String title,
        int pageIndex,
        List<Bookmark> children,
        ActionType actionType,
        Optional<String> uri,
        Optional<String> filePath,
        ViewType viewType,
        List<Float> destParams,
        int count
) {
    public Bookmark {
        viewType = viewType != null ? viewType : ViewType.UNKNOWN;
        destParams = destParams != null ? List.copyOf(destParams) : List.of();
    }

    public Bookmark(
            String title,
            int pageIndex,
            List<Bookmark> children,
            ActionType actionType,
            Optional<String> uri,
            Optional<String> filePath
    ) {
        this(title, pageIndex, children, actionType, uri, filePath, ViewType.UNKNOWN, List.of(), 0);
    }

    /** Returns true if this bookmark navigates to a page in the current document. */
    public boolean isInternal() {
        return actionType == ActionType.GOTO && pageIndex >= 0;
    }

    /** Returns true if this bookmark opens an external URI. */
    public boolean isUri() {
        return actionType == ActionType.URI;
    }

    /** Returns true if this bookmark has child bookmarks. */
    public boolean hasChildren() {
        return children != null && !children.isEmpty();
    }

    /** Whether this item is expanded (children visible) in a viewer */
    public boolean isOpen() {
        return !hasChildren() || count >= 0;
    }
}
