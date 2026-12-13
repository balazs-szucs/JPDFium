package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.DocBindings;
import stirling.software.jpdfium.panama.FfmHelper;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.panama.PdfiumRuntime;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.exception.JPDFiumException;

/**
 * Read and query PDF document metadata: title, author, subject, keywords,
 * creator, producer, creation date, and modification date.
 *
 * <p>All metadata values are extracted via PDFium's {@code FPDF_GetMetaText}
 * using the double-call buffer pattern.
 *
 * <pre>{@code
 * try (var doc = PdfDocument.open(Path.of("input.pdf"))) {
 *     PdfMetadata meta = PdfMetadata.of(doc);
 *     System.out.println("Title: " + meta.title().orElse("(none)"));
 *     System.out.println("Author: " + meta.author().orElse("(none)"));
 *     meta.all().forEach((k, v) -> System.out.println(k + " = " + v));
 * }
 * }</pre>
 */
public final class PdfMetadata {

    private final MemorySegment rawDocSegment;

    /**
     * Owning document when created via {@link #of(PdfDocument)}, else null.
     * Only used to serve {@link #pageLabel(int)} from the document's cached
     * parsed label-range table; every other query reads through
     * {@link #rawDocSegment} as before.
     */
    private final PdfDocument document;

    private PdfMetadata(MemorySegment rawDocSegment) {
        this(rawDocSegment, null);
    }

    private PdfMetadata(MemorySegment rawDocSegment, PdfDocument document) {
        this.rawDocSegment = rawDocSegment;
        this.document = document;
    }

    /**
     * Create a PdfMetadata reader for the given document.
     *
     * @param rawDocSegment raw FPDF_DOCUMENT segment (from {@code JpdfiumLib.docRawHandle})
     */
    public static PdfMetadata of(MemorySegment rawDocSegment) {
        return new PdfMetadata(rawDocSegment);
    }

    /**
     * Create a PdfMetadata reader bound to an open document. {@link #pageLabel(int)}
     * then derives labels from the document's generation-stamped parsed
     * label-range table (built once, shared with {@link PdfPageLabels})
     * instead of a per-call native query, and stays identical to it.
     *
     * @param document open PDF document; must not be null
     */
    public static PdfMetadata of(PdfDocument document) {
        if (document == null) throw new IllegalArgumentException("document must not be null");
        return new PdfMetadata(document.rawHandleForRead(), document);
    }

    public Optional<String> title()        { return get(MetadataTag.TITLE); }
    public Optional<String> author()       { return get(MetadataTag.AUTHOR); }
    public Optional<String> subject()      { return get(MetadataTag.SUBJECT); }
    public Optional<String> keywords()     { return get(MetadataTag.KEYWORDS); }
    public Optional<String> creator()      { return get(MetadataTag.CREATOR); }
    public Optional<String> producer()     { return get(MetadataTag.PRODUCER); }
    public Optional<String> creationDate() { return get(MetadataTag.CREATION_DATE); }
    public Optional<String> modDate()      { return get(MetadataTag.MOD_DATE); }

    /**
     * Get a metadata value by tag.
     *
     * @param tag the metadata tag
     * @return the value, or empty if not present
     */
    public Optional<String> get(MetadataTag tag) {
        if (rawDocSegment == null || rawDocSegment.equals(MemorySegment.NULL) || rawDocSegment.address() == 0) {
            return Optional.empty();
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment tagSegment = arena.allocateFrom(tag.pdfKey());

            long needed = PdfiumRuntime.executeLong(() -> {
                try {
                    if (DocBindings.FPDF_GetMetaText == null) return -1L;
                    return (long) DocBindings.FPDF_GetMetaText.invokeExact(rawDocSegment, tagSegment,
                            MemorySegment.NULL, 0L);
                } catch (Throwable t) {
                    NativeRuntime.rethrowFatal(t);
                    return -1L;
                }
            });

            if (needed <= 2) return Optional.empty();

            MemorySegment bufferSegment = arena.allocate(needed);
            boolean fillOk = PdfiumRuntime.execute(() -> {
                try {
                    long written = (long) DocBindings.FPDF_GetMetaText.invokeExact(rawDocSegment, tagSegment, bufferSegment, needed);
                    // -1 means the fill failed and the buffer was never written.
                    return written >= 0;
                } catch (Throwable t) {
                    NativeRuntime.rethrowFatal(t);
                    return false;
                }
            });
            if (!fillOk) return Optional.empty();

            String value = FfmHelper.fromWideString(bufferSegment, needed);
            return value.isEmpty() ? Optional.empty() : Optional.of(value);
        }
    }

    /**
     * Returns all standard metadata tags as a map. Only non-empty values are included.
     */
    public Map<String, String> all() {
        Map<String, String> map = new LinkedHashMap<>();
        for (MetadataTag tag : MetadataTag.values()) {
            get(tag).ifPresent(v -> map.put(tag.pdfKey(), v));
        }
        return map;
    }

    /**
     * Returns the document permissions as a bitmask.
     * See PDF Reference Table 3.20 for bit definitions.
     */
    public int permissions() {
        return PdfiumRuntime.execute(() -> {
            try {
                if (DocBindings.FPDF_GetDocPermissions == null) return -1;
                return (int) DocBindings.FPDF_GetDocPermissions.invokeExact(rawDocSegment);
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                return -1;
            }
        });
    }

    /**
     * Returns the security handler revision, or 0 if the document is not encrypted.
     */
    public int securityHandlerRevision() {
        return PdfiumRuntime.execute(() -> {
            try {
                if (DocBindings.FPDF_GetSecurityHandlerRevision == null) return 0;
                return (int) DocBindings.FPDF_GetSecurityHandlerRevision.invokeExact(rawDocSegment);
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                return 0;
            }
        });
    }

    /**
     * Get the page label for a given page index (e.g., "i", "ii", "1", "2").
     *
     * @param pageIndex 0-based page index
     * @return the page label, or empty if not defined
     */
    public Optional<String> pageLabel(int pageIndex) {
        if (document != null) {
            // Served from the document's parsed label-range table; identical
            // to the direct native query below, which the segment-based
            // factory still uses.
            return PdfPageLabels.get(document, pageIndex);
        }
        try (Arena arena = Arena.ofConfined()) {
            long needed = PdfiumRuntime.executeLong(() -> {
                try {
                    if (DocBindings.FPDF_GetPageLabel == null) return -1L;
                    return (long) DocBindings.FPDF_GetPageLabel.invokeExact(rawDocSegment, pageIndex,
                            MemorySegment.NULL, 0L);
                } catch (Throwable t) {
                    NativeRuntime.rethrowFatal(t);
                    throw new JPDFiumException("FPDF_GetPageLabel size call", t);
                }
            });

            if (needed <= 2) return Optional.empty();

            MemorySegment bufferSegment = arena.allocate(needed);
            boolean fillOk = PdfiumRuntime.execute(() -> {
                try {
                    // FPDF_GetPageLabel returns the length it stored, or -1 on
                    // failure. A negative result means the buffer was never
                    // written, so decoding it would read uninitialized memory.
                    long written = (long) DocBindings.FPDF_GetPageLabel.invokeExact(rawDocSegment, pageIndex, bufferSegment, needed);
                    return written >= 0;
                } catch (Throwable t) {
                    NativeRuntime.rethrowFatal(t);
                    return false;
                }
            });
            if (!fillOk) return Optional.empty();

            String label = FfmHelper.fromWideString(bufferSegment, needed);
            return label.isEmpty() ? Optional.empty() : Optional.of(label);
        }
    }
}
