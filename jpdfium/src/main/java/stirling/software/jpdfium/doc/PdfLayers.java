package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.model.RenderResult;

import java.awt.image.BufferedImage;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Annotation-backed layer groups.
 *
 * <p>PDFium does not expose Optional Content Group (OCG) creation. JPDFium
 * therefore represents a layer as marker annotations and stores visibility in
 * their hidden flag. These groups do not appear in a PDF's {@code /OCProperties}
 * dictionary and are not interchangeable with OCG layers created by other
 * tools. The class provides read, toggle, render, flatten, and delete operations
 * for groups managed through this API.
 *
 * <pre>{@code
 * try (PdfDocument doc = PdfDocument.open(path)) {
 *     List<PdfLayers.Layer> layers = PdfLayers.list(doc);
 *     for (PdfLayers.Layer l : layers) {
 *         System.out.printf("  Layer: %s (visible=%s, objects=%d)%n",
 *             l.name(), l.visible(), l.objectCount());
 *     }
 *
 *     // Toggle visibility
 *     PdfLayers.setVisible(doc, "Annotations", false);
 *
 *     // Flatten: merge layer into main content
 *     PdfLayers.flattenAllLayers(doc);
 * }
 * }</pre>
 */
public final class PdfLayers {

    /**
     * Per-document layer snapshots keyed by document identity (weak keys, so a
     * snapshot dies with its document). Each entry is stamped with the
     * document's content generation, structure epoch and raw segment; any bump
     * of those counters therefore misses the cache, and every mutator in this
     * class also removes the entry explicitly, so cached visibility can never
     * go stale through these APIs.
     */
    private static final Map<PdfDocument, CachedLayers> CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());

    private record CachedLayers(int generation, int epoch, MemorySegment rawSegment,
                                  List<Layer> layers) {}

    private PdfLayers() {}

    private static void invalidate(PdfDocument doc) {
        synchronized (CACHE) {
            CACHE.remove(doc);
        }
    }

    /**
     * Layer record describing a JPDFium-managed layer.
     *
     * @param name         layer name
     * @param visible      current visibility state
     * @param locked       whether the layer is locked (cannot be toggled by users)
     * @param objectCount  number of marker annotations associated with the layer
     */
    public record Layer(String name, boolean visible, boolean locked, int objectCount) {}

    /**
     * List all JPDFium-managed layers in the document.
     *
     * <p>Scans every page for layer marker annotations and returns deduplicated
     * names with their hidden state and marker count.
     *
     * <p>The scan result is cached per document, stamped with the document's
     * content generation, structure epoch and raw segment. Repeat calls at the
     * same stamp return the same unmodifiable list without re-opening every
     * page and re-reading every annotation. Invalidation follows the stamp: any
     * content edit or handle reload (which bumps the generation/epoch, including
     * the {@code rawHandle()} escapes) and every mutator in this class drop the
     * entry, and a closed document rejects the call, so cached visibility is
     * never served after a visibility setter ran. Writing through
     * {@code rawHandleForRead()} remains the documented misuse whose effects
     * JPDFium cannot see.
     *
     * @param doc open PDF document
     * @return list of layers (empty if the document has no JPDFium markers)
     */
    public static List<Layer> list(PdfDocument doc) {
        int generation = doc.contentGeneration();
        int epoch = doc.structureEpoch();
        MemorySegment raw;
        try {
            // Also the closed-document check, matching the pageCount() call the
            // scan itself starts with.
            raw = doc.rawHandleForRead();
        } catch (IllegalStateException closed) {
            invalidate(doc);
            throw closed;
        }
        synchronized (CACHE) {
            CachedLayers cached = CACHE.get(doc);
            if (cached != null && cached.generation() == generation
                    && cached.epoch() == epoch && cached.rawSegment() == raw) {
                return cached.layers();
            }
        }
        List<Layer> result = scan(doc);
        // Publish only if no mutation or reload raced the scan; a lost race
        // still returns the list just built, it is simply not cached.
        try {
            if (doc.contentGeneration() == generation && doc.structureEpoch() == epoch
                    && doc.rawHandleForRead() == raw) {
                synchronized (CACHE) {
                    CACHE.put(doc, new CachedLayers(generation, epoch, raw, result));
                }
            }
        } catch (IllegalStateException closed) {
            invalidate(doc);
        }
        return result;
    }

    /** The uncached page-by-page marker scan behind {@link #list(PdfDocument)}. */
    private static List<Layer> scan(PdfDocument doc) {
        Map<String, Boolean> visibility = new LinkedHashMap<>();
        Map<String, Integer> objectCounts = new LinkedHashMap<>();

        for (int p = 0; p < doc.pageCount(); p++) {
            try (PdfPage page = doc.page(p)) {
                for (Annotation a : page.annotations()) {
                    if (a.contents().isEmpty()) continue;
                    String contents = a.contents().get();
                    if (!contents.startsWith("[OCG:") || !contents.contains("]")) continue;
                    String name = contents.substring(5, contents.indexOf(']'));
                    boolean visible = (a.flags() & 0x02) == 0;
                    visibility.merge(name, visible, Boolean::logicalAnd);
                    objectCounts.merge(name, 1, Integer::sum);
                }
            }
        }

        List<Layer> result = new ArrayList<>(visibility.size());
        for (Map.Entry<String, Boolean> entry : visibility.entrySet()) {
            result.add(new Layer(entry.getKey(), entry.getValue(), false,
                    objectCounts.getOrDefault(entry.getKey(), 0)));
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * Find a specific layer by name.
     *
     * @param doc  open PDF document
     * @param name layer name to find
     * @return the layer, or empty if not found
     */
    public static Optional<Layer> find(PdfDocument doc, String name) {
        return list(doc).stream()
                .filter(l -> l.name().equals(name))
                .findFirst();
    }

    /**
     * Set visibility of a named layer.
     *
     * <p>This marks annotations associated with the layer as hidden or visible.
     * The change affects subsequent rendering and saving.
     *
     * @param doc       open PDF document
     * @param layerName name of the layer to toggle
     * @param visible   whether the layer should be visible
     */
    public static void setVisible(PdfDocument doc, String layerName, boolean visible) {
        try {
            for (int p = 0; p < doc.pageCount(); p++) {
                try (PdfPage page = doc.page(p)) {
                    List<Annotation> annots = page.annotations();
                    for (int i = annots.size() - 1; i >= 0; i--) {
                        Annotation a = annots.get(i);
                        if (a.contents().isPresent()
                                && a.contents().get().contains("[OCG:" + layerName + "]")) {
                            int flags = visible ? (a.flags() & ~0x02) : (a.flags() | 0x02);
                            PdfAnnotations.setFlags(page.rawHandle(), a.index(), flags);
                        }
                    }
                }
            }
        } finally {
            invalidate(doc);
        }
    }

    /**
     * Set visibility of all layers at once.
     *
     * @param doc     open PDF document
     * @param visible whether all layers should be visible
     */
    public static void setAllVisible(PdfDocument doc, boolean visible) {
        try {
            for (Layer layer : list(doc)) {
                setVisible(doc, layer.name(), visible);
            }
        } finally {
            invalidate(doc);
        }
    }

    /**
     * Render a page with only the specified layers visible.
     *
     * <p>This temporarily hides all layers not in the visible set, renders,
     * then restores original visibility.
     *
     * @param doc           open PDF document
     * @param pageIndex     page to render
     * @param dpi           render resolution
     * @param visibleLayers names of layers that should be visible
     * @return rendered image
     */
    public static BufferedImage renderWithLayers(PdfDocument doc, int pageIndex, int dpi,
                                                  Set<String> visibleLayers) {
        try {
            List<Layer> allLayers = list(doc);

            // Save original visibility and set desired state
            for (Layer l : allLayers) {
                setVisible(doc, l.name(), visibleLayers.contains(l.name()));
            }

            try (PdfPage page = doc.page(pageIndex)) {
                RenderResult result = page.renderAt(dpi);
                return result.toBufferedImage();
            } finally {
                // Restore original visibility
                for (Layer l : allLayers) {
                    setVisible(doc, l.name(), l.visible());
                }
            }
        } finally {
            invalidate(doc);
        }
    }

    /**
     * Flatten a specific layer: merge its content into the main content stream
     * and remove OCG references.
     *
     * @param doc       open PDF document
     * @param layerName name of the layer to flatten
     * @return number of objects flattened
     */
    public static int flattenLayer(PdfDocument doc, String layerName) {
        try {
            int flattened = 0;
            for (int p = 0; p < doc.pageCount(); p++) {
                try (PdfPage page = doc.page(p)) {
                    List<Annotation> annots = page.annotations();
                    for (int i = annots.size() - 1; i >= 0; i--) {
                        Annotation a = annots.get(i);
                        if (a.contents().isPresent()
                                && a.contents().get().contains("[OCG:" + layerName + "]")) {
                            // Remove OCG marker from contents, making it part of base content
                            String cleaned = a.contents().get()
                                    .replace("[OCG:" + layerName + "]", "")
                                    .trim();
                            if (!cleaned.isEmpty()) {
                                PdfAnnotations.setContents(page.rawHandle(), a.index(), cleaned);
                            }
                            flattened++;
                        }
                    }
                    page.flatten();
                }
            }
            return flattened;
        } finally {
            invalidate(doc);
        }
    }

    /**
     * Flatten all layers in the document.
     *
     * @param doc open PDF document
     * @return total number of objects flattened
     */
    public static int flattenAllLayers(PdfDocument doc) {
        try {
            int total = 0;
            for (Layer l : list(doc)) {
                total += flattenLayer(doc, l.name());
            }
            // Final flatten of all pages
            for (int p = 0; p < doc.pageCount(); p++) {
                try (PdfPage page = doc.page(p)) {
                    page.flatten();
                }
            }
            return total;
        } finally {
            invalidate(doc);
        }
    }

    /**
     * Delete a layer and all its content.
     *
     * @param doc       open PDF document
     * @param layerName name of the layer to delete
     * @return number of objects deleted
     */
    public static int deleteLayer(PdfDocument doc, String layerName) {
        try {
            int deleted = 0;
            for (int p = 0; p < doc.pageCount(); p++) {
                try (PdfPage page = doc.page(p)) {
                    List<Annotation> annots = page.annotations();
                    for (int i = annots.size() - 1; i >= 0; i--) {
                        Annotation a = annots.get(i);
                        if (a.contents().isPresent()
                                && a.contents().get().contains("[OCG:" + layerName + "]")) {
                            PdfAnnotations.remove(page.rawHandle(), i);
                            deleted++;
                        }
                    }
                }
            }
            return deleted;
        } finally {
            invalidate(doc);
        }
    }

    /**
     * Create a new layer by adding a marker annotation.
     *
     * <p>Creates an invisible annotation on the first page that registers
     * the layer name. Actual content can be associated with the layer using
     * {@link #addObjectToLayer}.
     *
     * @param doc            open PDF document
     * @param name           layer name
     * @param defaultVisible whether the layer is visible by default
     */
    public static void createLayer(PdfDocument doc, String name, boolean defaultVisible) {
        if (doc.pageCount() == 0) return;
        try (PdfPage page = doc.page(0)) {
            int before = PdfAnnotations.count(page.rawHandle());
            int index = PdfAnnotationBuilder.on(page.rawHandle())
                    .type(AnnotationType.FREETEXT)
                    .rect(0, 0, 0.01f, 0.01f)  // minimal invisible marker
                    .color(0, 0, 0, 0)
                    .contents("[OCG:" + name + "] Layer definition")
                    .build();
            // build() reports 0 or -1 without creating anything; never touch another annotation.
            if (!defaultVisible && index >= 0 && PdfAnnotations.count(page.rawHandle()) > before) {
                int flags = PdfAnnotations.get(page.rawHandle(), index).map(Annotation::flags).orElse(0);
                PdfAnnotations.setFlags(page.rawHandle(), index, flags | 0x02);
            }
        } finally {
            invalidate(doc);
        }
    }

    /**
     * Associate a page object (identified by index) with a layer.
     *
     * <p>Creates a hidden reference annotation that links the object to the layer.
     *
     * @param doc         open PDF document
     * @param layerName   name of the layer
     * @param pageIndex   page containing the object
     * @param objectIndex index of the page object
     */
    public static void addObjectToLayer(PdfDocument doc, String layerName,
                                         int pageIndex, int objectIndex) {
        if (pageIndex < 0 || pageIndex >= doc.pageCount()) return;
        try (PdfPage page = doc.page(pageIndex)) {
            PdfAnnotationBuilder.on(page.rawHandle())
                    .type(AnnotationType.FREETEXT)
                    .rect(0, 0, 0.01f, 0.01f)
                    .color(0, 0, 0, 0)
                    .contents("[OCG:" + layerName + "] Object " + objectIndex)
                    .build();
        } finally {
            invalidate(doc);
        }
    }
}
