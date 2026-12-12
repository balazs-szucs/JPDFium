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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
     * <p>A name defined in both the name tree ({@code /Names}) and the legacy
     * {@code /Dests} dictionary is listed once: the first entry wins, matching
     * the name-tree precedence {@code FPDF_GetNamedDestByName} applies.
     *
     * @param rawDoc raw FPDF_DOCUMENT
     * @return all named destinations with page and location info
     */
    public static List<NamedDestination> list(MemorySegment rawDoc) {
        int pageCount = pageCount(rawDoc);
        long count;
        try {
            count = (long) DocBindings.FPDF_CountNamedDests.invokeExact(rawDoc);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return Collections.emptyList();
        }

        if (count <= 0 || count > Integer.MAX_VALUE) return Collections.emptyList();

        int destCount = (int) count;
        Map<String, NamedDestination> byName = new LinkedHashMap<>();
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
                byName.putIfAbsent(name, toNamedDestination(name, rawDoc, dest, arena, pageCount));
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
            }
        }
        return List.copyOf(byName.values());
    }

    /**
     * Find a named destination by name.
     *
     * <p>The native {@code FPDF_GetNamedDestByName} lookup takes a byte string in
     * PDFDocEncoding and cannot address non-Latin names (e.g. CJK keys in the name
     * tree); those are resolved by falling back to a scan of {@link #list}, which
     * reads names through the wide-string API.
     *
     * @param rawDoc raw FPDF_DOCUMENT
     * @param name   the destination name
     * @return the named destination, or null if not found
     */
    public static NamedDestination find(MemorySegment rawDoc, String name) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment nameSeg = arena.allocateFrom(name);
            MemorySegment dest = (MemorySegment) DocBindings.FPDF_GetNamedDestByName.invokeExact(rawDoc, nameSeg);
            if (!dest.equals(MemorySegment.NULL)) {
                return toNamedDestination(name, rawDoc, dest, arena, pageCount(rawDoc));
            }
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
        }
        for (NamedDestination candidate : list(rawDoc)) {
            if (candidate.name().equals(name)) return candidate;
        }
        return null;
    }

    private static int pageCount(MemorySegment rawDoc) {
        try {
            return (int) DocBindings.FPDF_GetPageCount.invokeExact(rawDoc);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return 0;
        }
    }

    private static NamedDestination toNamedDestination(
            String name, MemorySegment rawDoc, MemorySegment dest, Arena arena, int pageCount) {
        int pageIndex;
        try {
            int raw = (int) ActionBindings.FPDFDest_GetDestPageIndex.invokeExact(rawDoc, dest);
            pageIndex = raw >= 0 && raw < pageCount ? raw : -1;
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            pageIndex = -1;
        }

        List<Float> params = List.of();
        ViewType viewType = ViewType.UNKNOWN;
        try {
            MemorySegment numParams = arena.allocate(ValueLayout.JAVA_LONG);
            MemorySegment paramBuf = arena.allocate(ValueLayout.JAVA_FLOAT, 4);
            long viewCode = (long) ActionBindings.FPDFDest_GetView.invokeExact(dest, numParams, paramBuf);
            viewType = ViewType.fromCode(viewCode);
            long np = numParams.get(ValueLayout.JAVA_LONG, 0);
            List<Float> values = new ArrayList<>((int) Math.min(Math.max(np, 0), 4));
            for (int i = 0; i < np && i < 4; i++) {
                values.add(paramBuf.getAtIndex(ValueLayout.JAVA_FLOAT, i));
            }
            params = values;
        } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }

        float x = 0;
        float y = 0;
        float zoom = 0;
        switch (viewType) {
            case XYZ -> {
                if (params.size() > 0) x = params.get(0);
                if (params.size() > 1) y = params.get(1);
                if (params.size() > 2) zoom = params.get(2);
            }
            case FIT_H, FIT_BH -> {
                if (!params.isEmpty()) y = params.get(0);
            }
            case FIT_V, FIT_BV -> {
                if (!params.isEmpty()) x = params.get(0);
            }
            case FIT_R -> {
                if (params.size() > 0) x = params.get(0);
                if (params.size() > 1) y = params.get(1);
            }
            default -> {}
        }
        return new NamedDestination(name, pageIndex, x, y, zoom, viewType, params);
    }
}
