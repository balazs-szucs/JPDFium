package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.model.Rect;

import java.util.List;
import java.util.Optional;

/**
 * A hyperlink extracted from a PDF page.
 *
 * <p>The primary fields ({@code rect}, {@code pageIndex}, {@code uri},
 * {@code actionType}, {@code filePath}, {@code namedAction},
 * {@code javaScript}) describe the <em>effective</em> target following MuPDF's
 * {@code pdf_load_link_annots} resolution: a {@code /Dest} entry takes
 * precedence over an {@code /A} action entry when both are present, and the
 * effective target is then that destination. (ISO 32000 states the opposite
 * precedence for {@code /A} over {@code /Dest}; MuPDF and this library follow
 * {@code /Dest} first. Both raw targets remain available via
 * {@link #destPageIndex()} and {@link #actionPageIndex()} so callers needing
 * the spec reading can recover the {@code /A} target.) Payload fields that do
 * not apply to the effective type are empty, and {@code pageIndex} is {@code -1}
 * unless the effective type is an internal {@link ActionType#GOTO}.
 * {@link #actionSubtype()} always carries the raw {@code /A} {@code /S} value
 * when an action is present, even when {@code /Dest} wins.
 *
 * <p>Actions are reported as inert data only. {@link #javaScript()} returns the
 * script text for a JavaScript action without executing it, and
 * {@link #filePath()} returns a Launch/GoToR/GoToE file target without opening
 * or launching it. This library never executes any PDF action.
 *
 * @param rect            the link's clickable area ({@code /Rect})
 * @param pageIndex       effective internal target page (0-based) for a
 *                        {@link ActionType#GOTO} link, or -1
 * @param uri             the URI for an effective {@link ActionType#URI} link
 * @param actionType      the effective action type
 * @param filePath        file target for effective Launch, GoToR, or GoToE links
 * @param namedAction     name (e.g. {@code NextPage}) for an effective Named link
 * @param javaScript      script text for an effective JavaScript link (inert, never executed)
 * @param quadRects       bounding rectangle of each {@code /QuadPoints} quad, in page
 *                        coordinates; empty when the annot has no quad points
 * @param annotFlags      the link annotation's {@code /F} flags bitmask, or 0 when unavailable
 * @param borderWidth     the link annotation's border width ({@code /Border} third value)
 * @param highlightMode   the link annotation's {@code /H} value ({@code N}, {@code I},
 *                        {@code P}, or {@code O}) when present
 * @param actionSubtype   raw {@code /S} value of the {@code /A} action, when an action is present
 * @param destPageIndex   resolved page of the raw {@code /Dest} entry, or -1 when absent/unresolved
 * @param actionPageIndex resolved page of the raw {@code /A} GoTo destination, or -1 when absent
 * @param annotIndex      index of the link annotation within the page's annots, or -1 when unavailable
 */
public record PdfLink(
        Rect rect,
        int pageIndex,
        Optional<String> uri,
        ActionType actionType,
        Optional<String> filePath,
        Optional<String> namedAction,
        Optional<String> javaScript,
        List<Rect> quadRects,
        int annotFlags,
        float borderWidth,
        Optional<String> highlightMode,
        Optional<String> actionSubtype,
        int destPageIndex,
        int actionPageIndex,
        int annotIndex
) {
    public PdfLink(Rect rect, int pageIndex, Optional<String> uri, ActionType actionType) {
        this(rect, pageIndex, uri, actionType, Optional.empty(), Optional.empty(),
                Optional.empty(), List.of(), 0, 0f, Optional.empty(), Optional.empty(), -1, -1, -1);
    }

    /** Returns true if this link navigates within the document. */
    public boolean isInternal() {
        return actionType == ActionType.GOTO && pageIndex >= 0;
    }

    /** Returns true if this link opens an external URI. */
    public boolean isExternal() {
        return actionType == ActionType.URI;
    }

    public boolean isFileTarget() {
        return actionType == ActionType.REMOTE_GOTO
                || actionType == ActionType.EMBEDDED_GOTO
                || actionType == ActionType.LAUNCH;
    }

    public boolean isNamed() {
        return actionType == ActionType.NAMED;
    }

    public boolean isJavaScript() {
        return actionType == ActionType.JAVASCRIPT;
    }
}
