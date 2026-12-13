package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.NativeRuntime;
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
                result.add(toNamedDestination(rawDoc, dest, name));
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
            MemorySegment nameSeg = arena.allocateFrom(name);
            MemorySegment dest = (MemorySegment) DocBindings.FPDF_GetNamedDestByName.invokeExact(rawDoc, nameSeg);
            if (dest.equals(MemorySegment.NULL)) return null;

            return toNamedDestination(rawDoc, dest, name);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return null;
        }
    }

    private static NamedDestination toNamedDestination(MemorySegment rawDoc, MemorySegment dest, String name) {
        PdfDestination resolved;
        try {
            resolved = PdfDestinationResolver.read(rawDoc, dest);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            resolved = new PdfDestination(-1, ViewType.UNKNOWN, List.of());
        }
        float x = resolved.x().orElse(0f);
        float y = resolved.y().orElse(0f);
        float zoom = resolved.zoom().orElse(0f);
        return new NamedDestination(name, resolved.pageIndex(), x, y, zoom, resolved.viewType(), resolved.params());
    }
}
