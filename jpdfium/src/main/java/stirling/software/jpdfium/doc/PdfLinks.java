package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.panama.ActionBindings;
import stirling.software.jpdfium.panama.AnnotationBindings;
import stirling.software.jpdfium.panama.EmbedPdfAnnotationBindings;
import stirling.software.jpdfium.panama.FfmHelper;
import stirling.software.jpdfium.panama.LinkBindings;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import stirling.software.jpdfium.exception.JPDFiumException;

/**
 * Extract hyperlinks from PDF pages.
 *
 * <p>Effective-target resolution follows MuPDF's {@code pdf_load_link_annots}:
 * a {@code /Dest} entry takes precedence over an {@code /A} action when both
 * are present. Both raw targets are still reported
 * ({@link PdfLink#destPageIndex()}, {@link PdfLink#actionPageIndex()}).
 * Action payloads (URI, file path, named action, JavaScript text) are read as
 * inert data; no action is ever executed by this class.
 *
 * <p>Named, JavaScript, and SubmitForm actions are indistinguishable through
 * standard PDFium ({@code FPDFAction_GetType} returns UNSUPPORTED for them), so
 * when the matched link annotation is available the EmbedPDF fork action model
 * supplies the raw {@code /S} subtype and the Named/JavaScript payloads. When
 * that model is unavailable these actions degrade to UNSUPPORTED with payloads
 * empty. Launch/GoToR/GoToE file targets come from
 * {@code FPDFAction_GetFilePath}.
 *
 * <pre>{@code
 * try (var doc = PdfDocument.open(Path.of("links.pdf"));
 *      var page = doc.page(0)) {
 *     List<PdfLink> links = page.links();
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

    record EpdfAction(String subtype, int nodeType, String name, String filePath, String javaScript) {}

    private record MatchedAnnot(int index, MemorySegment annot, Rect rect) {}

    /**
     * Enumerate all links on a page.
     *
     * @param doc  raw FPDF_DOCUMENT segment
     * @param page raw FPDF_PAGE segment
     * @return all links found on the page
     */
    public static List<PdfLink> list(MemorySegment doc, MemorySegment page) {
        List<PdfLink> result = new ArrayList<>();
        List<MatchedAnnot> annots = collectLinkAnnots(page);
        try {
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment startPos = arena.allocate(ValueLayout.JAVA_INT);
                MemorySegment linkSeg = arena.allocate(ValueLayout.ADDRESS);
                startPos.set(ValueLayout.JAVA_INT, 0, 0);

                int annotCursor = 0;
                while (true) {
                    int ok;
                    try {
                        ok = (int) LinkBindings.FPDFLink_Enumerate.invokeExact(page, startPos, linkSeg);
                    } catch (Throwable t) { throw new JPDFiumException("FPDFLink_Enumerate failed", t); }

                    if (ok == 0) break;

                    MemorySegment link = linkSeg.get(ValueLayout.ADDRESS, 0);
                    if (link.equals(MemorySegment.NULL)) break;

                    MatchedAnnot matched = null;
                    if (annotCursor < annots.size()) {
                        MatchedAnnot candidate = annots.get(annotCursor++);
                        if (candidate.rect().equals(getLinkRect(link))) {
                            matched = candidate;
                        }
                    }
                    result.add(toLinkRecord(doc, link, matched));
                }
            }
        } finally {
            for (MatchedAnnot m : annots) {
                closeAnnotQuietly(m.annot());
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
        Rect rect = getLinkRect(link);
        MatchedAnnot matched = findLinkAnnot(page, rect);
        try {
            return Optional.of(toLinkRecord(doc, link, matched));
        } finally {
            if (matched != null) closeAnnotQuietly(matched.annot());
        }
    }

    private static PdfLink toLinkRecord(MemorySegment doc, MemorySegment link, MatchedAnnot matched) {
        Rect rect = getLinkRect(link);
        List<Rect> quadRects = getQuadRects(link);

        int destPageIndex = -1;
        boolean hasDest = false;
        MemorySegment dest;
        try {
            dest = (MemorySegment) LinkBindings.FPDFLink_GetDest.invokeExact(doc, link);
        } catch (Throwable t) { throw new JPDFiumException(t); }
        boolean destSegPresent = !dest.equals(MemorySegment.NULL);
        if (destSegPresent) {
            try {
                destPageIndex = (int) ActionBindings.FPDFDest_GetDestPageIndex.invokeExact(doc, dest);
            } catch (Throwable t) { throw new JPDFiumException(t); }
        }
        Boolean annotHasDest = matched != null ? annotHasKey(matched.annot(), "Dest") : null;

        ActionType stdType = ActionType.UNSUPPORTED;
        boolean hasAction = false;
        int actionPageIndex = -1;
        Optional<String> uri = Optional.empty();
        Optional<String> filePath = Optional.empty();

        MemorySegment action;
        try {
            action = (MemorySegment) LinkBindings.FPDFLink_GetAction.invokeExact(link);
        } catch (Throwable t) { throw new JPDFiumException(t); }

        if (!action.equals(MemorySegment.NULL)) {
            hasAction = true;
            long type;
            try {
                type = (long) ActionBindings.FPDFAction_GetType.invokeExact(action);
            } catch (Throwable t) { throw new JPDFiumException(t); }
            stdType = ActionType.fromCode(type);

            if (stdType == ActionType.URI) {
                uri = Optional.ofNullable(getUri(doc, action));
            } else if (stdType == ActionType.GOTO) {
                MemorySegment actionDest;
                try {
                    actionDest = (MemorySegment) ActionBindings.FPDFAction_GetDest.invokeExact(doc, action);
                } catch (Throwable t) { throw new JPDFiumException(t); }
                if (!actionDest.equals(MemorySegment.NULL)) {
                    try {
                        actionPageIndex = (int) ActionBindings.FPDFDest_GetDestPageIndex.invokeExact(doc, actionDest);
                    } catch (Throwable t) { throw new JPDFiumException(t); }
                }
            } else if (stdType == ActionType.REMOTE_GOTO
                    || stdType == ActionType.LAUNCH
                    || stdType == ActionType.EMBEDDED_GOTO) {
                filePath = Optional.ofNullable(getFilePath(action));
            }
        }

        EpdfAction epdf = matched != null ? readEpdfAction(matched.annot()) : null;
        Optional<String> actionSubtype = epdf != null && !epdf.subtype().isEmpty()
                ? Optional.of(epdf.subtype()) : Optional.empty();
        if (epdf != null && filePath.isEmpty() && !epdf.filePath().isEmpty()) {
            filePath = Optional.of(epdf.filePath());
        }
        Optional<String> namedAction = epdf != null && !epdf.name().isEmpty()
                ? Optional.of(epdf.name()) : Optional.empty();
        Optional<String> javaScript = epdf != null && !epdf.javaScript().isEmpty()
                ? Optional.of(epdf.javaScript()) : Optional.empty();

        ActionType actionType = stdType;
        if (epdf != null && hasAction) {
            ActionType refined = ActionType.fromEpdfType(epdf.nodeType(), epdf.subtype());
            if (refined != ActionType.UNSUPPORTED || !epdf.subtype().isEmpty()) {
                actionType = refined;
            }
        }

        hasDest = Boolean.TRUE.equals(annotHasDest)
                || (annotHasDest == null && destSegPresent && !hasAction);
        if (!hasDest) {
            destPageIndex = -1;
        }
        int pageIndex = -1;
        if (hasDest) {
            actionType = ActionType.GOTO;
            pageIndex = destPageIndex;
            uri = Optional.empty();
            filePath = Optional.empty();
            namedAction = Optional.empty();
            javaScript = Optional.empty();
        } else if (hasAction) {
            if (actionType == ActionType.GOTO) {
                pageIndex = actionPageIndex;
            }
            if (actionType != ActionType.URI) {
                uri = Optional.empty();
            }
            if (actionType != ActionType.REMOTE_GOTO
                    && actionType != ActionType.EMBEDDED_GOTO
                    && actionType != ActionType.LAUNCH) {
                filePath = Optional.empty();
            }
            if (actionType != ActionType.NAMED) {
                namedAction = Optional.empty();
            }
            if (actionType != ActionType.JAVASCRIPT) {
                javaScript = Optional.empty();
            }
        }

        int annotFlags = 0;
        float borderWidth = 0f;
        Optional<String> highlightMode = Optional.empty();
        int annotIndex = -1;
        if (matched != null) {
            annotIndex = matched.index();
            annotFlags = getAnnotFlags(matched.annot());
            borderWidth = getBorderWidth(matched.annot());
            highlightMode = PdfAnnotations.getAnnotStringValue(matched.annot(), "H");
        }

        return new PdfLink(rect, pageIndex, uri, actionType, filePath, namedAction, javaScript,
                quadRects, annotFlags, borderWidth, highlightMode, actionSubtype,
                destPageIndex, actionPageIndex, annotIndex);
    }

    static EpdfAction readEpdfAction(MemorySegment annot) {
        if (EmbedPdfAnnotationBindings.EPDFAnnot_GetActionModel == null
                || EmbedPdfAnnotationBindings.EPDFAction_GetNodeCount == null
                || EmbedPdfAnnotationBindings.EPDFAction_GetNodeType == null
                || EmbedPdfAnnotationBindings.EPDFAction_CloseModel == null) {
            return null;
        }
        MemorySegment model = MemorySegment.NULL;
        try {
            model = (MemorySegment) EmbedPdfAnnotationBindings.EPDFAnnot_GetActionModel
                    .invokeExact(annot, 0);
            if (model.equals(MemorySegment.NULL)) return null;
            long count = (long) EmbedPdfAnnotationBindings.EPDFAction_GetNodeCount
                    .invokeExact(model);
            if (count < 1) return null;
            int nodeType = (int) EmbedPdfAnnotationBindings.EPDFAction_GetNodeType
                    .invokeExact(model, 0);
            String subtype = epdfByteString(EmbedPdfAnnotationBindings.EPDFAction_GetNodeSubtype, model, 0);
            String name = epdfByteString(EmbedPdfAnnotationBindings.EPDFAction_GetNodeName, model, 0);
            String file = epdfByteString(EmbedPdfAnnotationBindings.EPDFAction_GetNodeFilePath, model, 0);
            String js = epdfWideString(EmbedPdfAnnotationBindings.EPDFAction_GetNodeJavaScript, model, 0);
            return new EpdfAction(subtype, nodeType, name, file, js);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return null;
        } finally {
            if (!model.equals(MemorySegment.NULL)) {
                try {
                    EmbedPdfAnnotationBindings.EPDFAction_CloseModel.invokeExact(model);
                } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            }
        }
    }

    private static String epdfByteString(MethodHandle getter, MemorySegment model, int index) {
        if (getter == null) return "";
        try (Arena arena = Arena.ofConfined()) {
            long needed = (long) getter.invokeExact(model, index, MemorySegment.NULL, 0L);
            if (needed <= 1) return "";
            MemorySegment buf = arena.allocate(needed);
            long written = (long) getter.invokeExact(model, index, buf, needed);
            return FfmHelper.fromByteString(buf, written);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return "";
        }
    }

    private static String epdfWideString(MethodHandle getter, MemorySegment model, int index) {
        if (getter == null) return "";
        try (Arena arena = Arena.ofConfined()) {
            long neededBytes = (long) getter.invokeExact(model, index, MemorySegment.NULL, 0L);
            if (neededBytes <= 2) return "";
            MemorySegment buf = arena.allocate(neededBytes);
            long writtenBytes = (long) getter.invokeExact(model, index, buf, neededBytes);
            return FfmHelper.fromWideString(buf, writtenBytes);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return "";
        }
    }

    private static Boolean annotHasKey(MemorySegment annot, String key) {
        if (AnnotationBindings.FPDFAnnot_HasKey == null) return null;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment keySeg = arena.allocateFrom(key);
            int ok = (int) AnnotationBindings.FPDFAnnot_HasKey.invokeExact(annot, keySeg);
            return ok != 0;
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return null;
        }
    }

    private static List<MatchedAnnot> collectLinkAnnots(MemorySegment page) {
        List<MatchedAnnot> out = new ArrayList<>();
        int count;
        try {
            count = (int) AnnotationBindings.FPDFPage_GetAnnotCount.invokeExact(page);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return out;
        }
        for (int i = 0; i < count; i++) {
            MemorySegment annot;
            try {
                annot = (MemorySegment) AnnotationBindings.FPDFPage_GetAnnot.invokeExact(page, i);
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                continue;
            }
            if (annot.equals(MemorySegment.NULL)) continue;
            boolean keep = false;
            try {
                int subtype = (int) AnnotationBindings.FPDFAnnot_GetSubtype.invokeExact(annot);
                if (subtype == AnnotationType.LINK.code()) {
                    out.add(new MatchedAnnot(i, annot, getAnnotRect(annot)));
                    keep = true;
                }
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
            }
            if (!keep) closeAnnotQuietly(annot);
        }
        return out;
    }

    private static MatchedAnnot findLinkAnnot(MemorySegment page, Rect rect) {
        MatchedAnnot found = null;
        for (MatchedAnnot m : collectLinkAnnots(page)) {
            if (found == null && m.rect().equals(rect)) {
                found = m;
            } else {
                closeAnnotQuietly(m.annot());
            }
        }
        return found;
    }

    private static void closeAnnotQuietly(MemorySegment annot) {
        try {
            AnnotationBindings.FPDFPage_CloseAnnot.invokeExact(annot);
        } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
    }

    private static Rect getAnnotRect(MemorySegment annot) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment rectSeg = arena.allocate(AnnotationBindings.FS_RECTF_LAYOUT);
            int ok;
            try {
                ok = (int) AnnotationBindings.FPDFAnnot_GetRect.invokeExact(annot, rectSeg);
            } catch (Throwable t) { throw new JPDFiumException(t); }
            if (ok == 0) return new Rect(0, 0, 0, 0);
            float left = rectSeg.get(ValueLayout.JAVA_FLOAT, 0);
            float top = rectSeg.get(ValueLayout.JAVA_FLOAT, 4);
            float right = rectSeg.get(ValueLayout.JAVA_FLOAT, 8);
            float bottom = rectSeg.get(ValueLayout.JAVA_FLOAT, 12);
            return new Rect(left, bottom, right - left, top - bottom);
        }
    }

    private static int getAnnotFlags(MemorySegment annot) {
        try {
            return (int) AnnotationBindings.FPDFAnnot_GetFlags.invokeExact(annot);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return 0;
        }
    }

    private static float getBorderWidth(MemorySegment annot) {
        if (AnnotationBindings.FPDFAnnot_GetBorder == null) return 0f;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment h = arena.allocate(ValueLayout.JAVA_FLOAT);
            MemorySegment v = arena.allocate(ValueLayout.JAVA_FLOAT);
            MemorySegment w = arena.allocate(ValueLayout.JAVA_FLOAT);
            int ok = (int) AnnotationBindings.FPDFAnnot_GetBorder.invokeExact(annot, h, v, w);
            return ok != 0 ? w.get(ValueLayout.JAVA_FLOAT, 0) : 0f;
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return 0f;
        }
    }

    private static List<Rect> getQuadRects(MemorySegment link) {
        if (LinkBindings.FPDFLink_CountQuadPoints == null
                || LinkBindings.FPDFLink_GetQuadPoints == null) {
            return List.of();
        }
        try {
            int count = (int) LinkBindings.FPDFLink_CountQuadPoints.invokeExact(link);
            if (count <= 0) return List.of();
            List<Rect> rects = new ArrayList<>(count);
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment quad = arena.allocate(AnnotationBindings.FS_QUADPOINTSF_LAYOUT);
                for (int i = 0; i < count; i++) {
                    int ok = (int) LinkBindings.FPDFLink_GetQuadPoints.invokeExact(link, i, quad);
                    if (ok == 0) continue;
                    float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY;
                    float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
                    for (int c = 0; c < 4; c++) {
                        float x = quad.get(ValueLayout.JAVA_FLOAT, c * 8L);
                        float y = quad.get(ValueLayout.JAVA_FLOAT, c * 8L + 4);
                        minX = Math.min(minX, x); maxX = Math.max(maxX, x);
                        minY = Math.min(minY, y); maxY = Math.max(maxY, y);
                    }
                    rects.add(new Rect(minX, minY, maxX - minX, maxY - minY));
                }
            }
            return Collections.unmodifiableList(rects);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return List.of();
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
                long written = (long) ActionBindings.FPDFAction_GetURIPath.invokeExact(doc, action, buf, needed);
                return FfmHelper.fromByteString(buf, written);
            } catch (Throwable t) { throw new JPDFiumException(t); }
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
                long written = (long) ActionBindings.FPDFAction_GetFilePath.invokeExact(action, buf, needed);
                String path = FfmHelper.fromByteString(buf, written);
                return path.isEmpty() ? null : path;
            } catch (Throwable t) { throw new JPDFiumException(t); }
        }
    }
}
