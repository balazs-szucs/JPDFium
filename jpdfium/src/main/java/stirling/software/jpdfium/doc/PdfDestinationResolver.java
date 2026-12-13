package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.panama.ActionBindings;
import stirling.software.jpdfium.panama.EmbedPdfAnnotationBindings;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads an {@code FPDF_DEST} handle into a {@link PdfDestination}, preserving
 * the view type, its parameters and which parameters the file spells
 * {@code null}.
 */
final class PdfDestinationResolver {

    private PdfDestinationResolver() {}

    static PdfDestination read(MemorySegment doc, MemorySegment dest) {
        int pageIndex;
        try {
            pageIndex = (int) ActionBindings.FPDFDest_GetDestPageIndex.invokeExact(doc, dest);
        } catch (Throwable t) { throw new JPDFiumException(t); }

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment numParams = arena.allocate(ValueLayout.JAVA_LONG);
            MemorySegment params = arena.allocate(ValueLayout.JAVA_FLOAT, 4);
            long viewCode;
            try {
                viewCode = (long) ActionBindings.FPDFDest_GetView.invokeExact(dest, numParams, params);
            } catch (Throwable t) { throw new JPDFiumException(t); }
            long np = numParams.get(ValueLayout.JAVA_LONG, 0);
            int count = (int) Math.max(0, Math.min(np, 4));
            List<Float> plist = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                plist.add(params.getAtIndex(ValueLayout.JAVA_FLOAT, i));
            }
            applyNulls(dest, ViewType.fromCode(viewCode), plist, arena);
            return new PdfDestination(pageIndex, ViewType.fromCode(viewCode), plist);
        }
    }

    /**
     * FPDFDest_GetView reports null parameters as 0; restore them to null
     * entries. Prefer the EmbedPDF null-mask, falling back to the XYZ
     * location flags when the extension symbol is unavailable.
     */
    private static void applyNulls(MemorySegment dest, ViewType viewType, List<Float> plist, Arena arena) {
        if (plist.isEmpty()) return;
        if (EmbedPdfAnnotationBindings.EPDFDest_GetViewNullParams != null) {
            int mask;
            try {
                mask = (int) EmbedPdfAnnotationBindings.EPDFDest_GetViewNullParams.invokeExact(dest);
            } catch (Throwable t) { throw new JPDFiumException(t); }
            for (int i = 0; i < plist.size(); i++) {
                if ((mask & (1 << i)) != 0) plist.set(i, null);
            }
            return;
        }
        if (viewType != ViewType.XYZ || plist.size() < 3) return;
        MemorySegment hasX = arena.allocate(ValueLayout.JAVA_INT);
        MemorySegment hasY = arena.allocate(ValueLayout.JAVA_INT);
        MemorySegment hasZoom = arena.allocate(ValueLayout.JAVA_INT);
        MemorySegment x = arena.allocate(ValueLayout.JAVA_FLOAT);
        MemorySegment y = arena.allocate(ValueLayout.JAVA_FLOAT);
        MemorySegment zoom = arena.allocate(ValueLayout.JAVA_FLOAT);
        int ok;
        try {
            ok = (int) ActionBindings.FPDFDest_GetLocationInPage.invokeExact(dest, hasX, hasY, hasZoom, x, y, zoom);
        } catch (Throwable t) { throw new JPDFiumException(t); }
        if (ok == 0) return;
        if (hasX.get(ValueLayout.JAVA_INT, 0) == 0) plist.set(0, null);
        if (hasY.get(ValueLayout.JAVA_INT, 0) == 0) plist.set(1, null);
        if (hasZoom.get(ValueLayout.JAVA_INT, 0) == 0) plist.set(2, null);
    }
}
