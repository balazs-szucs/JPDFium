package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.panama.AnnotationBindings;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Detection of 3D annotations ({@code /3D}) and honesty about how they render.
 *
 * <p>Neither PDFium nor JPDFium renders the 3D model stream itself (the
 * {@code /3DD} entry, a U3D or PRC stream with {@code /3DV} view
 * dictionaries): there is no 3D rasteriser in this pipeline. What a viewer
 * can show is the annotation's fallback appearance stream ({@code /AP} /
 * {@code N}), which PDFium draws like any other appearance stream. A 3D
 * annotation without a usable fallback appearance therefore renders as
 * nothing in the raw native output - a blank area indistinguishable from
 * empty page space - which is why {@code PdfPage.renderImage} overlays a
 * labelled placeholder box over exactly those annotations (see
 * {@link RenderBehaviour}).
 *
 * <p>Text extraction is unaffected: page text is extracted normally, the
 * model stream contributes no text, and the annotation {@code /Contents}
 * string is not leaked into the extracted page text.
 *
 * <pre>{@code
 * try (PdfDocument doc = PdfDocument.open(Path.of("model.pdf"))) {
 *     for (PdfThreeDAnnotations.ThreeDAnnotationInfo info
 *             : PdfThreeDAnnotations.list(doc)) {
 *         System.out.printf("3D annot at %s: %s%n", info.rect(), info.renderBehaviour());
 *     }
 * }
 * }</pre>
 */
public final class PdfThreeDAnnotations {

    private PdfThreeDAnnotations() {}

    /** How a 3D annotation shows up when its page is rendered. */
    public enum RenderBehaviour {
        /**
         * The annotation carries a usable fallback appearance stream
         * ({@code /AP} / {@code N}); PDFium renders that appearance in place
         * of the (never rendered) 3D model.
         */
        FALLBACK_APPEARANCE_RENDERED,

        /**
         * The annotation has no usable fallback appearance stream. Raw
         * native rendering ({@code PdfPage.renderAt}, the encoded-byte
         * render paths) leaves the annotation rectangle blank;
         * {@code PdfPage.renderImage} (and therefore {@code PdfRenderer})
         * draws a labelled placeholder box there instead of staying silent.
         */
        NO_FALLBACK_APPEARANCE_BLANK
    }

    /**
     * One 3D annotation on a page.
     *
     * @param index                 the annotation index within the page
     * @param rect                  the bounding rectangle in PDF page coordinates
     * @param flags                 annotation flags (visibility, print, etc.)
     * @param hasModelStream        true when the annotation dict carries a {@code /3DD} key
     * @param hasViewDictionaries   true when the annotation dict carries a {@code /3DV} key
     * @param hasFallbackAppearance true when a usable normal ({@code /AP} / {@code N})
     *                              appearance stream is present
     */
    public record ThreeDAnnotationInfo(
            int index,
            Rect rect,
            int flags,
            boolean hasModelStream,
            boolean hasViewDictionaries,
            boolean hasFallbackAppearance
    ) {
        /** The named rendering behaviour implied by the fallback appearance. */
        public RenderBehaviour renderBehaviour() {
            return hasFallbackAppearance
                    ? RenderBehaviour.FALLBACK_APPEARANCE_RENDERED
                    : RenderBehaviour.NO_FALLBACK_APPEARANCE_BLANK;
        }

        /**
         * True when this annotation would be shown by the on-screen view:
         * the invisible (0x01), hidden (0x02) and no-view (0x20) flags are
         * all clear. Hidden 3D annotations get no placeholder either.
         */
        public boolean isVisibleInRender() {
            return (flags & 0x23) == 0;
        }
    }

    /**
     * A 3D annotation located on a specific page of a document.
     *
     * @param pageIndex zero-based page index
     * @param info      the annotation found on that page
     */
    public record LocatedThreeDInfo(int pageIndex, ThreeDAnnotationInfo info) {}

    /**
     * List every 3D annotation on a page.
     *
     * @param rawPage raw FPDF_PAGE segment
     * @return the 3D annotations on the page, in annotation order
     */
    public static List<ThreeDAnnotationInfo> list(MemorySegment rawPage) {
        if (AnnotationBindings.FPDFPage_GetAnnotCount == null) {
            return Collections.emptyList();
        }
        int count;
        try {
            count = (int) AnnotationBindings.FPDFPage_GetAnnotCount.invokeExact(rawPage);
        } catch (Throwable t) {
            throw new JPDFiumException("FPDFPage_GetAnnotCount failed", t);
        }
        if (count <= 0) return Collections.emptyList();

        List<ThreeDAnnotationInfo> result = new ArrayList<>();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment modelKey = arena.allocateFrom("3DD");
            MemorySegment viewsKey = arena.allocateFrom("3DV");
            for (int i = 0; i < count; i++) {
                MemorySegment annot;
                try {
                    annot = (MemorySegment) AnnotationBindings.FPDFPage_GetAnnot.invokeExact(rawPage, i);
                } catch (Throwable t) {
                    throw new JPDFiumException(t);
                }
                if (annot.equals(MemorySegment.NULL)) continue;
                try {
                    int subtype;
                    try {
                        subtype = (int) AnnotationBindings.FPDFAnnot_GetSubtype.invokeExact(annot);
                    } catch (Throwable t) {
                        throw new JPDFiumException(t);
                    }
                    if (subtype != AnnotationType.THREE_D.code()) continue;
                    int flags;
                    try {
                        flags = (int) AnnotationBindings.FPDFAnnot_GetFlags.invokeExact(annot);
                    } catch (Throwable t) {
                        throw new JPDFiumException(t);
                    }
                    result.add(new ThreeDAnnotationInfo(
                            i,
                            PdfAnnotations.getAnnotRect(annot),
                            flags,
                            hasKey(annot, modelKey),
                            hasKey(annot, viewsKey),
                            hasFallbackAppearance(annot)));
                } finally {
                    closeAnnot(annot);
                }
            }
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * List every 3D annotation in a document, page by page.
     *
     * @param doc open PDF document
     * @return the 3D annotations in the document, in page then annotation order
     */
    public static List<LocatedThreeDInfo> list(PdfDocument doc) {
        List<LocatedThreeDInfo> result = new ArrayList<>();
        for (int p = 0; p < doc.pageCount(); p++) {
            try (PdfPage page = doc.page(p)) {
                for (ThreeDAnnotationInfo info : list(page.rawHandleForRead())) {
                    result.add(new LocatedThreeDInfo(p, info));
                }
            }
        }
        return Collections.unmodifiableList(result);
    }

    private static boolean hasKey(MemorySegment annot, MemorySegment key) {
        if (AnnotationBindings.FPDFAnnot_HasKey == null) return false;
        try {
            return (int) AnnotationBindings.FPDFAnnot_HasKey.invokeExact(annot, key) != 0;
        } catch (Throwable t) {
            throw new JPDFiumException(t);
        }
    }

    /**
     * True when the annotation has a usable normal appearance stream.
     * {@code FPDFAnnot_GetAP} with a null buffer reports the UTF-16 length
     * including the NUL terminator, so a missing appearance yields 2 (the
     * same convention {@code PdfFormFiller} relies on for widgets). When
     * {@code FPDFAnnot_GetAP} is unavailable, fall back to the presence of
     * the {@code /AP} key, and when that binding is unavailable too, assume
     * an appearance exists (mirroring {@code PdfAnnotations}' conservative
     * {@code hasAppearance}) so no placeholder is drawn over real content.
     */
    private static boolean hasFallbackAppearance(MemorySegment annot) {
        if (AnnotationBindings.FPDFAnnot_GetAP != null) {
            long len;
            try {
                len = (long) AnnotationBindings.FPDFAnnot_GetAP.invokeExact(
                        annot, 0, MemorySegment.NULL, 0L);
            } catch (Throwable t) {
                throw new JPDFiumException(t);
            }
            return len > 2;
        }
        if (AnnotationBindings.FPDFAnnot_HasKey == null) return true;
        try (Arena arena = Arena.ofConfined()) {
            return hasKey(annot, arena.allocateFrom("AP"));
        }
    }

    private static void closeAnnot(MemorySegment annot) {
        try {
            AnnotationBindings.FPDFPage_CloseAnnot.invokeExact(annot);
        } catch (Throwable t) {
            throw new JPDFiumException(t);
        }
    }
}
