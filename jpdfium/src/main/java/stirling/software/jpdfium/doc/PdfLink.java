package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.model.Rect;

import java.util.Optional;

/**
 * A hyperlink extracted from a PDF page.
 *
 * @param rect       the link's clickable area
 * @param pageIndex  the target page (0-based) for internal links, or -1. For
 *                   remote (GoToR) links this stays -1: the target page lives
 *                   in another file (see {@link #destination()} and
 *                   {@link #filePath()}).
 * @param uri        the URI for external links
 * @param actionType the link's action type
 * @param filePath   the target file for Launch, GoToR and EmbeddedGoTo links
 * @param destination the resolved destination for GoTo links (from the link's
 *                   {@code /Dest} entry when present, otherwise from the GoTo
 *                   action), and for GoToR links with an explicit numeric
 *                   destination. Empty for URI/Launch links and for GoTo
 *                   links whose destination does not resolve (for example a
 *                   named destination that is not defined).
 * @param namedDestination the named destination this link references through
 *                   its {@code /Dest} entry (name object or string), when it
 *                   has one. Links that reference a named destination through
 *                   a GoTo action's {@code /D} entry report the resolved
 *                   {@link #destination()} but no name: PDFium exposes no API
 *                   to read that name back.
 */
public record PdfLink(
        Rect rect,
        int pageIndex,
        Optional<String> uri,
        ActionType actionType,
        Optional<String> filePath,
        Optional<PdfDestination> destination,
        Optional<String> namedDestination
) {
    public PdfLink {
        uri = uri == null ? Optional.empty() : uri;
        actionType = actionType == null ? ActionType.UNSUPPORTED : actionType;
        filePath = filePath == null ? Optional.empty() : filePath;
        destination = destination == null ? Optional.empty() : destination;
        namedDestination = namedDestination == null ? Optional.empty() : namedDestination;
    }

    /** Creates a link without destination details; see the documentation of the components. */
    public PdfLink(Rect rect, int pageIndex, Optional<String> uri, ActionType actionType) {
        this(rect, pageIndex, uri, actionType, Optional.empty(), Optional.empty(), Optional.empty());
    }

    /** Returns true if this link navigates within the document. */
    public boolean isInternal() {
        return actionType == ActionType.GOTO && pageIndex >= 0;
    }

    /** Returns true if this link opens an external URI. */
    public boolean isExternal() {
        return actionType == ActionType.URI;
    }

    /** Returns true if this link navigates to a destination in another file. */
    public boolean isRemote() {
        return actionType == ActionType.REMOTE_GOTO;
    }
}
