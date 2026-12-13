package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.panama.ActionBindings;
import stirling.software.jpdfium.panama.DocBindings;
import stirling.software.jpdfium.panama.FfmHelper;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * List and lookup named destinations in a PDF document.
 *
 * <p>Named destinations are bookmark-like references that allow jumping to
 * a specific page/location by name.
 *
 * <p>Results are cached per document state: {@link #list} enumerates the
 * destinations once and {@link #find} resolves each distinct name through the
 * native by-name lookup once, memoising hits and misses alike, so repeat
 * resolution of the same names is a map lookup instead of a fresh
 * foreign-function call (plus arena allocation) per lookup. The cache lives
 * in the owning {@link PdfDocument} (stamped with its structure epoch,
 * content generation and raw segment, nulled by every content mutation,
 * handle refresh and close - the same pattern as the outline cache in
 * {@code PdfDocument.bookmarks()}); this class reaches it through a registry
 * from raw segment to owning document, keyed by segment identity. A segment
 * that is not a registered PdfDocument's own segment (a fresh
 * {@code JpdfiumLib.docRawHandle} result, say) is always read natively, as
 * before. Taking {@code PdfDocument.rawHandle()} /
 * {@code nativeHandle()} bumps the document generation and drops the cache,
 * so a caller that fetches a fresh raw handle per lookup re-reads natively
 * each time (correct, just uncached), while a caller that retains one
 * segment - or uses the PdfDocument typed accessors, which read without
 * bumping - gets O(1) repeats. Mutating a document through a retained raw
 * segment is invisible to the cache, as with every other raw-handle escape
 * in this library.
 *
 * <p>{@link #find} deliberately memoises the native by-name result rather
 * than answering from the enumerated list: on damaged name trees the two
 * disagree (PDFium enumeration flattens a whole leaf, so it lists names
 * whose entry sits outside lying {@code /Limits} or in an unsorted leaf,
 * where the directed by-name search reports a miss; non-ASCII keys stored
 * as UTF-16BE enumerate correctly but miss the UTF-8 by-name query). Seeding
 * finds from the list would change those answers, so the first resolution
 * of each name is always the native by-name lookup and only repeats are
 * served from the index.
 */
public final class PdfNamedDestinations {

    /**
     * Per-document-state cache: the enumerated list (built once) and the
     * per-name memo of native by-name resolutions, including misses (an
     * empty {@link Optional} value, since the memo map cannot store nulls).
     * Owned by a PdfDocument holder stamped with the document generation;
     * see {@code PdfDocument.findNamedDestination(String)}.
     */
    public static final class Index {
        private volatile List<NamedDestination> list;
        private final ConcurrentHashMap<String, Optional<NamedDestination>> byName =
                new ConcurrentHashMap<>();

        /** Creates an empty index; PdfDocument stamps and caches one per state. */
        public Index() {}

        /** The enumerated destinations, built natively on first call. */
        public List<NamedDestination> list(MemorySegment rawDoc) {
            List<NamedDestination> cached = list;
            if (cached != null) return cached;
            List<NamedDestination> built = listNative(rawDoc);
            list = built;
            return built;
        }

        /** The native by-name destination for a name, memoised incl. misses. */
        public NamedDestination find(MemorySegment rawDoc, String name) {
            // The previous implementation fed the name to Arena.allocateFrom,
            // which throws on null and was caught as a plain miss.
            if (name == null) return null;
            Optional<NamedDestination> memoised = byName.get(name);
            if (memoised != null) return memoised.orElse(null);
            NamedDestination resolved = findNative(rawDoc, name);
            Optional<NamedDestination> raced =
                    byName.putIfAbsent(name, Optional.ofNullable(resolved));
            return raced != null ? raced.orElse(null) : resolved;
        }
    }

    /**
     * Raw segment (by identity) to owning document. Identity, not equality:
     * hashing a MemorySegment allocates, which must not happen on the
     * document hot paths that pass through markContentModified(), and two
     * segment objects for one address must not be conflated after a reload.
     */
    private static final Map<MemorySegment, WeakReference<PdfDocument>> DOCUMENTS =
            new IdentityHashMap<>();

    private PdfNamedDestinations() {}

    /**
     * Associate a PdfDocument's raw segment with the document, so the
     * segment-based APIs below can serve its generation-stamped cache.
     *
     * <p><strong>Internal use only</strong> (called by PdfDocument).
     *
     * @param rawDoc raw FPDF_DOCUMENT segment owned by {@code doc}
     * @param doc    the owning document
     */
    public static void registerDocument(MemorySegment rawDoc, PdfDocument doc) {
        if (rawDoc == null || rawDoc.equals(MemorySegment.NULL) || doc == null) return;
        synchronized (DOCUMENTS) {
            // Opportunistically purge documents that died without close().
            DOCUMENTS.entrySet().removeIf(entry -> entry.getValue().get() == null);
            DOCUMENTS.put(rawDoc, new WeakReference<>(doc));
        }
    }

    /**
     * Drop the segment-to-document association (called by PdfDocument on
     * handle refresh and close).
     *
     * <p><strong>Internal use only.</strong>
     *
     * @param rawDoc raw FPDF_DOCUMENT segment
     */
    public static void unregisterDocument(MemorySegment rawDoc) {
        if (rawDoc == null || rawDoc.equals(MemorySegment.NULL)) return;
        synchronized (DOCUMENTS) {
            DOCUMENTS.remove(rawDoc);
        }
    }

    private static PdfDocument documentFor(MemorySegment rawDoc) {
        if (rawDoc == null) return null;
        synchronized (DOCUMENTS) {
            WeakReference<PdfDocument> ref = DOCUMENTS.get(rawDoc);
            if (ref == null) return null;
            PdfDocument doc = ref.get();
            if (doc == null) {
                DOCUMENTS.remove(rawDoc);
                return null;
            }
            return doc;
        }
    }

    /**
     * List all named destinations in the document.
     *
     * <p>When {@code rawDoc} is a registered PdfDocument's own segment the
     * enumeration is built once per document state and cached (see the class
     * javadoc); any other segment is read natively.
     *
     * @param rawDoc raw FPDF_DOCUMENT
     * @return all named destinations with page and location info
     */
    public static List<NamedDestination> list(MemorySegment rawDoc) {
        PdfDocument doc = documentFor(rawDoc);
        if (doc != null) return doc.namedDestinations();
        return listNative(rawDoc);
    }

    /**
     * Find a named destination by name.
     *
     * <p>When {@code rawDoc} is a registered PdfDocument's own segment, each
     * distinct name is resolved through the native by-name lookup once (hits
     * and misses are both memoised), so repeat lookups return the same
     * destination in O(1) with exactly the native lookup's semantics,
     * including for damaged name trees. Any other segment is resolved
     * natively per call, as before. See the class javadoc.
     *
     * @param rawDoc raw FPDF_DOCUMENT
     * @param name   the destination name
     * @return the named destination, or null if not found
     */
    public static NamedDestination find(MemorySegment rawDoc, String name) {
        PdfDocument doc = documentFor(rawDoc);
        if (doc != null) return doc.findNamedDestination(name);
        if (name == null) return null;
        return findNative(rawDoc, name);
    }

    private static List<NamedDestination> listNative(MemorySegment rawDoc) {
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

    private static NamedDestination findNative(MemorySegment rawDoc, String name) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment nameSeg = arena.allocateFrom(name);
            MemorySegment dest = (MemorySegment) DocBindings.FPDF_GetNamedDestByName.invokeExact(rawDoc, nameSeg);
            if (dest.equals(MemorySegment.NULL)) return null;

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
