package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.panama.ActionBindings;
import stirling.software.jpdfium.panama.DocBindings;
import stirling.software.jpdfium.panama.FfmHelper;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * List and lookup named destinations in a PDF document.
 *
 * <p>Named destinations are bookmark-like references that allow jumping to
 * a specific page/location by name.
 */
public final class PdfNamedDestinations {

    private PdfNamedDestinations() {}

    /**
     * List all named destinations in the document.
     *
     * @param rawDoc raw FPDF_DOCUMENT
     * @return all named destinations with page and location info
     */
    public static List<NamedDestination> list(MemorySegment rawDoc) {
        long count;
        try {
            count = (long) DocBindings.FPDF_CountNamedDests.invokeExact(rawDoc);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return Collections.emptyList();
        }

        if (count <= 0 || count > Integer.MAX_VALUE) return Collections.emptyList();

        int destCount = (int) count;
        List<NamedDestination> result = new ArrayList<>(destCount);
        for (int i = 0; i < destCount; i++) {
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment bufLenSeg = arena.allocate(ValueLayout.JAVA_LONG);
                bufLenSeg.set(ValueLayout.JAVA_LONG, 0, 0L);

                MemorySegment dest = (MemorySegment) DocBindings.FPDF_GetNamedDest.invokeExact(
                        rawDoc, i, MemorySegment.NULL, bufLenSeg);
                long bufLen = bufLenSeg.get(ValueLayout.JAVA_LONG, 0);
                if (bufLen <= 2 || dest.equals(MemorySegment.NULL)) continue;

                MemorySegment nameBuf = arena.allocate(bufLen);
                bufLenSeg.set(ValueLayout.JAVA_LONG, 0, bufLen);
                dest = (MemorySegment) DocBindings.FPDF_GetNamedDest.invokeExact(
                        rawDoc, i, nameBuf, bufLenSeg);
                if (dest.equals(MemorySegment.NULL)) continue;

                String name = FfmHelper.fromWideString(nameBuf, bufLen);

                int pageIndex;
                try {
                    pageIndex = (int) ActionBindings.FPDFDest_GetDestPageIndex.invokeExact(rawDoc, dest);
                } catch (Throwable t) {
                    NativeRuntime.rethrowFatal(t);
                    pageIndex = -1;
                }

                float x = 0;
                float y = 0;
                float zoom = 0;
                ViewType viewType = ViewType.UNKNOWN;

                try {
                    MemorySegment numParams = arena.allocate(ValueLayout.JAVA_LONG);
                    MemorySegment params = arena.allocate(ValueLayout.JAVA_FLOAT, 4);
                    long viewCode = (long) ActionBindings.FPDFDest_GetView.invokeExact(dest, numParams, params);
                    viewType = ViewType.fromCode(viewCode);
                    long np = numParams.get(ValueLayout.JAVA_LONG, 0);
                    if (np >= 1) x = params.getAtIndex(ValueLayout.JAVA_FLOAT, 0);
                    if (np >= 2) y = params.getAtIndex(ValueLayout.JAVA_FLOAT, 1);
                    if (np >= 3) zoom = params.getAtIndex(ValueLayout.JAVA_FLOAT, 2);
                } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }

                result.add(new NamedDestination(name, pageIndex, x, y, zoom, viewType));
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
            }
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * Find a named destination by name.
     *
     * @param rawDoc raw FPDF_DOCUMENT
     * @param name   the destination name
     * @return the named destination, or null if not found
     */
    public static NamedDestination find(MemorySegment rawDoc, String name) {
        try (Arena arena = Arena.ofConfined()) {
            // FPDF_GetNamedDestByName takes a PDF byte string: PDFDocEncoding
            // bytes for the name, not UTF-8. allocateFrom(name) encoded UTF-8,
            // so any non-ASCII name that list() returns (decoded from the
            // PDFDocEncoding or UTF-16BE key) missed here ("café" -> "cafÃ©").
            // ISO-8859-1 matches PDFDocEncoding across the Latin ranges where
            // named destinations usually live and is identical for ASCII.
            byte[] nameBytes = name.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
            MemorySegment nameSeg = arena.allocate(nameBytes.length + 1L);
            nameSeg.copyFrom(MemorySegment.ofArray(nameBytes));
            MemorySegment dest = (MemorySegment) DocBindings.FPDF_GetNamedDestByName.invokeExact(rawDoc, nameSeg);
            if (dest.equals(MemorySegment.NULL)) {
                // Names stored as UTF-16BE keys, or PDFDocEncoding characters
                // outside Latin-1, cannot be queried byte-for-byte; fall back
                // to the decoded enumeration so find() agrees with list().
                for (NamedDestination candidate : list(rawDoc)) {
                    if (candidate.name().equals(name)) return candidate;
                }
                return null;
            }

            int pageIndex;
            try {
                pageIndex = (int) ActionBindings.FPDFDest_GetDestPageIndex.invokeExact(rawDoc, dest);
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                pageIndex = -1;
            }

            float x = 0;
            float y = 0;
            float zoom = 0;
            ViewType viewType = ViewType.UNKNOWN;
            try {
                MemorySegment numParams = arena.allocate(ValueLayout.JAVA_LONG);
                MemorySegment params = arena.allocate(ValueLayout.JAVA_FLOAT, 4);
                long viewCode = (long) ActionBindings.FPDFDest_GetView.invokeExact(dest, numParams, params);
                viewType = ViewType.fromCode(viewCode);
                long np = numParams.get(ValueLayout.JAVA_LONG, 0);
                if (np >= 1) x = params.getAtIndex(ValueLayout.JAVA_FLOAT, 0);
                if (np >= 2) y = params.getAtIndex(ValueLayout.JAVA_FLOAT, 1);
                if (np >= 3) zoom = params.getAtIndex(ValueLayout.JAVA_FLOAT, 2);
            } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }

            return new NamedDestination(name, pageIndex, x, y, zoom, viewType);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return null;
        }
    }
}
