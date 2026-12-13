package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.panama.ActionBindings;
import stirling.software.jpdfium.panama.AnnotationBindings;
import stirling.software.jpdfium.panama.FfmHelper;
import stirling.software.jpdfium.panama.LinkBindings;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import stirling.software.jpdfium.exception.JPDFiumException;

/**
 * Extract hyperlinks from PDF pages.
 *
 * <pre>{@code
 * try (var doc = PdfDocument.open(Path.of("links.pdf"));
 *      var page = doc.page(0)) {
 *     MemorySegment rawDoc = JpdfiumLib.docRawHandle(doc.nativeHandle());
 *     MemorySegment rawPage = JpdfiumLib.pageRawHandle(page.nativeHandle());
 *     List<PdfLink> links = PdfLinks.list(rawDoc, rawPage);
 *     for (PdfLink link : links) {
 *         if (link.isExternal()) {
 *             System.out.printf("  External: %s at %s%n", link.uri().orElse(""), link.rect());
 *         } else {
 *             System.out.printf("  Internal: page %d at %s%n", link.pageIndex(), link.rect());
 *         }
 *     }
 * }
 * }</pre>
 */
public final class PdfLinks {

    private PdfLinks() {}

    /**
     * Enumerate all links on a page.
     *
     * @param doc  raw FPDF_DOCUMENT segment
     * @param page raw FPDF_PAGE segment
     * @return all links found on the page
     */
    public static List<PdfLink> list(MemorySegment doc, MemorySegment page) {
        List<PdfLink> result = new ArrayList<>();

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment startPos = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment linkSeg = arena.allocate(ValueLayout.ADDRESS);
            startPos.set(ValueLayout.JAVA_INT, 0, 0);

            while (true) {
                int ok;
                try {
                    ok = (int) LinkBindings.FPDFLink_Enumerate.invokeExact(page, startPos, linkSeg);
                } catch (Throwable t) { throw new JPDFiumException("FPDFLink_Enumerate failed", t); }

                if (ok == 0) break;

                MemorySegment link = linkSeg.get(ValueLayout.ADDRESS, 0);
                if (link.equals(MemorySegment.NULL)) break;

                result.add(toLinkRecord(doc, page, link));
            }
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * Find a link at a specific point on the page.
     *
     * @param doc  raw FPDF_DOCUMENT segment
     * @param page raw FPDF_PAGE segment
     * @param x    x coordinate in page space
     * @param y    y coordinate in page space
     * @return the link at that point, or empty if none
     */
    public static Optional<PdfLink> atPoint(MemorySegment doc, MemorySegment page, double x, double y) {
        MemorySegment link;
        try {
            link = (MemorySegment) LinkBindings.FPDFLink_GetLinkAtPoint.invokeExact(page, x, y);
        } catch (Throwable t) { throw new JPDFiumException("FPDFLink_GetLinkAtPoint failed", t); }

        if (link.equals(MemorySegment.NULL)) return Optional.empty();
        return Optional.of(toLinkRecord(doc, page, link));
    }

    private static PdfLink toLinkRecord(MemorySegment doc, MemorySegment page, MemorySegment link) {
        Rect rect = getLinkRect(link);
        ActionType actionType = ActionType.UNSUPPORTED;
        int pageIndex = -1;
        Optional<String> uri = Optional.empty();
        Optional<String> filePath = Optional.empty();
        Optional<PdfDestination> destination = Optional.empty();
        Optional<String> namedDestination = Optional.empty();

        MemorySegment dest = getLinkDest(doc, link);
        MemorySegment action = getLinkAction(link);

        if (!action.equals(MemorySegment.NULL)) {
            long type;
            try {
                type = (long) ActionBindings.FPDFAction_GetType.invokeExact(action);
            } catch (Throwable t) { throw new JPDFiumException(t); }
            actionType = ActionType.fromCode(type);

            switch (actionType) {
                case URI -> uri = Optional.ofNullable(getUri(doc, action));
                case LAUNCH, EMBEDDED_GOTO -> filePath = Optional.ofNullable(getFilePath(action));
                case REMOTE_GOTO -> {
                    // The remote target file; pageIndex stays -1 because the
                    // destination page is not in this document. An explicit
                    // numeric remote destination still resolves through
                    // PDFium (its pageIndex is the remote page number).
                    filePath = Optional.ofNullable(getFilePath(action));
                    MemorySegment actionDest = getActionDest(doc, action);
                    MemorySegment remoteDest = !actionDest.equals(MemorySegment.NULL) ? actionDest : dest;
                    if (!remoteDest.equals(MemorySegment.NULL)) {
                        destination = Optional.of(PdfDestinationResolver.read(doc, remoteDest));
                    }
                }
                case GOTO -> {
                    // /Dest takes precedence over the action's /D when both
                    // are present on the annotation.
                    MemorySegment gotoDest = !dest.equals(MemorySegment.NULL) ? dest : getActionDest(doc, action);
                    if (!gotoDest.equals(MemorySegment.NULL)) {
                        destination = Optional.of(PdfDestinationResolver.read(doc, gotoDest));
                        pageIndex = destination.get().pageIndex();
                    }
                }
                default -> {
                    if (!dest.equals(MemorySegment.NULL)) {
                        destination = Optional.of(PdfDestinationResolver.read(doc, dest));
                        pageIndex = destination.get().pageIndex();
                    }
                }
            }
        } else if (!dest.equals(MemorySegment.NULL)) {
            actionType = ActionType.GOTO;
            destination = Optional.of(PdfDestinationResolver.read(doc, dest));
            pageIndex = destination.get().pageIndex();
        }

        if (actionType == ActionType.GOTO) {
            namedDestination = namedDestOf(page, link);
        }

        return new PdfLink(rect, pageIndex, uri, actionType, filePath, destination, namedDestination);
    }

    private static MemorySegment getLinkDest(MemorySegment doc, MemorySegment link) {
        try {
            return (MemorySegment) LinkBindings.FPDFLink_GetDest.invokeExact(doc, link);
        } catch (Throwable t) { throw new JPDFiumException(t); }
    }

    private static MemorySegment getLinkAction(MemorySegment link) {
        try {
            return (MemorySegment) LinkBindings.FPDFLink_GetAction.invokeExact(link);
        } catch (Throwable t) { throw new JPDFiumException(t); }
    }

    private static MemorySegment getActionDest(MemorySegment doc, MemorySegment action) {
        try {
            return (MemorySegment) ActionBindings.FPDFAction_GetDest.invokeExact(doc, action);
        } catch (Throwable t) { throw new JPDFiumException(t); }
    }

    /**
     * The name/string of the annotation's {@code /Dest} entry, when it is a
     * named destination. PDFium returns the string value for both string and
     * name-object entries; explicit array destinations return empty here.
     */
    private static Optional<String> namedDestOf(MemorySegment page, MemorySegment link) {
        if (page == null || page.equals(MemorySegment.NULL)
                || LinkBindings.FPDFLink_GetAnnot == null
                || AnnotationBindings.FPDFPage_CloseAnnot == null) {
            return Optional.empty();
        }
        MemorySegment annot;
        try {
            annot = (MemorySegment) LinkBindings.FPDFLink_GetAnnot.invokeExact(page, link);
        } catch (Throwable t) { throw new JPDFiumException(t); }
        if (annot.equals(MemorySegment.NULL)) return Optional.empty();
        try {
            return PdfAnnotations.getAnnotStringValue(annot, "Dest");
        } finally {
            try {
                AnnotationBindings.FPDFPage_CloseAnnot.invokeExact(annot);
            } catch (Throwable t) { throw new JPDFiumException(t); }
        }
    }

    private static Rect getLinkRect(MemorySegment link) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment rectSeg = arena.allocate(AnnotationBindings.FS_RECTF_LAYOUT);
            int ok;
            try {
                ok = (int) LinkBindings.FPDFLink_GetAnnotRect.invokeExact(link, rectSeg);
            } catch (Throwable t) { throw new JPDFiumException(t); }
            if (ok == 0) return new Rect(0, 0, 0, 0);

            float left = rectSeg.get(ValueLayout.JAVA_FLOAT, 0);
            float top = rectSeg.get(ValueLayout.JAVA_FLOAT, 4);
            float right = rectSeg.get(ValueLayout.JAVA_FLOAT, 8);
            float bottom = rectSeg.get(ValueLayout.JAVA_FLOAT, 12);
            return new Rect(left, bottom, right - left, top - bottom);
        }
    }

    private static String getUri(MemorySegment doc, MemorySegment action) {
        try (Arena arena = Arena.ofConfined()) {
            long needed;
            try {
                needed = (long) ActionBindings.FPDFAction_GetURIPath.invokeExact(doc, action,
                        MemorySegment.NULL, 0L);
            } catch (Throwable t) { throw new JPDFiumException(t); }
            if (needed <= 1) return null;

            MemorySegment buf = arena.allocate(needed);
            try {
                long _ = (long) ActionBindings.FPDFAction_GetURIPath.invokeExact(doc, action, buf, needed);
            } catch (Throwable t) { throw new JPDFiumException(t); }
            return FfmHelper.fromByteString(buf, needed);
        }
    }

    private static String getFilePath(MemorySegment action) {
        try (Arena arena = Arena.ofConfined()) {
            long needed;
            try {
                needed = (long) ActionBindings.FPDFAction_GetFilePath.invokeExact(action,
                        MemorySegment.NULL, 0L);
            } catch (Throwable t) { throw new JPDFiumException(t); }
            if (needed <= 1) return null;

            MemorySegment buf = arena.allocate(needed);
            try {
                long _ = (long) ActionBindings.FPDFAction_GetFilePath.invokeExact(action, buf, needed);
            } catch (Throwable t) { throw new JPDFiumException(t); }
            return FfmHelper.fromByteString(buf, needed);
        }
    }
}
