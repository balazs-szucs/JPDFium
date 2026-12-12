package stirling.software.jpdfium;

import java.io.BufferedOutputStream;
import stirling.software.jpdfium.doc.Attachment;
import stirling.software.jpdfium.doc.Bookmark;
import stirling.software.jpdfium.doc.MetadataTag;
import stirling.software.jpdfium.doc.PageBoxes;
import stirling.software.jpdfium.doc.PdfAnnotations;
import stirling.software.jpdfium.doc.PdfAttachments;
import stirling.software.jpdfium.doc.PdfBookmarks;
import stirling.software.jpdfium.doc.PdfMerger;
import stirling.software.jpdfium.doc.PdfMetadata;
import stirling.software.jpdfium.doc.PdfNamedPages;
import stirling.software.jpdfium.doc.PdfPageImporter;
import stirling.software.jpdfium.doc.PdfSignatures;
import stirling.software.jpdfium.doc.Signature;
import stirling.software.jpdfium.doc.SignatureDetails;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.model.ColorType;
import stirling.software.jpdfium.model.FlattenMode;
import stirling.software.jpdfium.model.ImageFormat;
import stirling.software.jpdfium.model.ImageToPdfOptions;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.model.SaveOptions;
import stirling.software.jpdfium.panama.DocBindings;
import stirling.software.jpdfium.panama.EmbedPdfDocumentBindings;
import stirling.software.jpdfium.panama.EmbedPdfTextBindings;
import stirling.software.jpdfium.panama.JpdfiumLib;
import stirling.software.jpdfium.panama.FfmHelper;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.panama.PageEditBindings;
import stirling.software.jpdfium.panama.PdfiumRuntime;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.WritableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.ObjIntConsumer;

/**
 * Represents an open PDF document backed by native PDFium.
 *
 * <p><strong>Thread safety:</strong> A single {@code PdfDocument} instance (and any
 * {@link PdfPage} handles obtained from it) must be confined to one thread at a time.
 *
 * <p>Independent {@code PdfDocument} instances may be used from separate threads:
 * PDFium itself is not thread-safe even across independent documents, so every
 * native call is serialised by the
 * {@link PdfiumRuntime} execution domain.
 * That makes concurrent use safe, but PDFium work does not run in parallel - the
 * throughput ceiling is roughly one thread's worth of PDFium time.
 */
public final class PdfDocument implements AutoCloseable {

    private final long handle;
    private volatile MemorySegment rawDocSegment;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicInteger structureEpoch = new AtomicInteger(0);

    /**
     * Bumped by every successful content mutation: annotation flattening, cropping,
     * attachment and named-page edits, and any reload/raster pass that replaces the
     * native handle. Zero means the live document still matches the bytes it was
     * opened with, so retained open-time source bytes stay valid.
     */
    private final AtomicInteger contentGeneration = new AtomicInteger(0);

    /** Set once on the first content edit; survives handle reloads, unlike {@link #contentGeneration}. */
    private volatile boolean contentModified;

    /**
     * Temporary file this document owns, deleted on {@link #close()}.
     *
     * <p>Set both when a document is opened from a stream (which spools to a
     * spool file) and when a file-backed merge or split produces one. PDFium keeps
     * its own handle on the file for the document's lifetime, so it cannot be
     * removed earlier. Volatile and cleared on close so the deletion happens once.
     */
    private volatile Path ownedTempFile;

    /**
     * Original file this document was opened from, or null for memory/stream
     * documents. Used by bulk operations to reuse the stable file-backed
     * source without snapshotting when the document is still at generation 0
     * (no structural mutation since open). Never deleted by this document.
     */
    private volatile Path sourcePath;
    private volatile byte[] sourceBytes;

    /**
     * Non-fatal workarounds applied while opening this document (leading bytes
     * skipped before the {@code %PDF-} header, a synthesized header, a regenerated
     * cross-reference table), surfaced via {@link #openWarnings()}. Empty when the
     * document was opened exactly as supplied.
     */
    private volatile List<String> openWarnings = List.of();

    PdfDocument(long handle) {
        this(handle, null);
    }

    PdfDocument(long handle, Path ownedTempFile) {
        this.handle = handle;
        this.rawDocSegment = JpdfiumLib.docRawHandle(handle);
        this.ownedTempFile = ownedTempFile;
    }

    /**
     * Open a temporary file as a document that deletes the file on close.
     * Used by file-backed merge and split so large results never sit on the heap.
     *
     * @param tmp existing readable PDF file
     */
    static PdfDocument openTemp(Path tmp) {
        Path abs = tmp.toAbsolutePath();
        return new PdfDocument(JpdfiumLib.docOpen(abs.toString()), abs);
    }

    /**
     * Re-queries the raw FPDF_DOCUMENT handle from the native bridge.
     *
     * <p><strong>Internal use only.</strong> Must be called after any native operation
     * (QPDF metadata, font stripping) that replaces the underlying {@code FPDF_DOCUMENT}
     * pointer, so that EmbedPDF direct bindings pick up the new address.
     * External callers must not invoke this; the invariant is maintained automatically
     * by every library operation that reloads the document.
     *
     * <p>Refreshing implies native replacement: previously opened pages become
     * stale and fail loudly instead of touching freed memory.
     */
    public void refreshRawHandle() {
        this.rawDocSegment = JpdfiumLib.docRawHandle(handle);
        structureEpoch.incrementAndGet();
        contentGeneration.incrementAndGet();
    }

    /** Returns the current structural epoch, bumped by every reload/raster operation. */
    public int structureEpoch() {
        return structureEpoch.get();
    }

    /**
     * Returns the content mutation generation, bumped by every successful edit that
     * changes the document's bytes. Zero means the live document still matches its
     * open-time source bytes and they can be reused verbatim.
     */
    public int contentGeneration() {
        return contentGeneration.get();
    }

    /** True once an edit changed the content; not bumped by handle reloads, so it flags real caller edits. */
    public boolean isContentModified() {
        return contentModified;
    }

    /** Records a content mutation so retained open-time bytes are not reused. */
    public void markContentModified() {
        contentGeneration.incrementAndGet();
        contentModified = true;
    }

    /**
     * Invalidates every previously opened page (internal use only; called
     * automatically after structural ops that free native state).
     */
    void invalidateOpenPages() {
        refreshRawHandle();
    }

    // ------------------------------------------------------------------
    // Header recovery (rp06, pdf.js bug1606566)
    //
    // Some real-world PDFs reach us with no usable %PDF- header at all: the
    // version line replaced by same-length junk (pdfinfo/mutool recover these
    // by scanning for objects), or junk prepended so the header is displaced
    // beyond the window PDFium searches. The native open then fails before
    // any xref rebuild can happen. When an open fails, retries are attempted
    // in order on recovered bytes:
    //   1. trimmed to the first %PDF- found in the first megabyte;
    //   2. the same bytes behind a fresh header (lets PDFium rebuild the
    //      xref itself, object streams included);
    //   3. a salvage rebuild: the same bytes behind a fresh header plus a
    //      classic xref table and trailer regenerated from a scan for
    //      "n g obj" headers and the last /Root (and /Encrypt, /Info) refs.
    // Stage 3 covers files where PDFium trusts the stale xref that stages
    // 1-2 leave behind. Recovery is bounded to inputs of at most 256 MiB so
    // a failure on an unbounded stream or file cannot force a
    // whole-document heap copy; inputs above the bound keep failing exactly
    // as before. A document recovered this way is bytes-backed and retains
    // the recovered bytes actually opened.
    //
    // PG07 prefix boundary: accepting leading garbage is deliberate (real-world
    // files carry it), but the amount accepted is bounded and reported.
    // Stages 2-3 require a PDF anchor (a %PDF- marker or an indirect-object
    // header) within the first megabyte, so a file whose first PDF structure
    // sits beyond the window -- a 100 MiB junk/ZIP/polyglot prefix, say --
    // fails with the original error instead of silently opening after a
    // whole-file salvage scan. Every accepted workaround (bytes skipped
    // before the header, synthesized header, regenerated xref, extra %PDF-
    // markers in the leading megabyte) is recorded for openWarnings() so
    // callers can distinguish a clean file from a polyglot one. Stage 1
    // tries at most MAX_HEADER_CANDIDATES header offsets so a prefix full of
    // fake %PDF- markers cannot force unbounded native-open attempts.
    // ------------------------------------------------------------------

    private static final int HEADER_SEARCH_BYTES = 1 << 20;
    private static final int MAX_HEADER_CANDIDATES = 4;
    private static final long HEADER_RECOVERY_MAX_BYTES = 256L << 20;
    private static final byte[] PDF_MARKER = "%PDF-".getBytes(StandardCharsets.ISO_8859_1);
    private static final byte[] FRESH_HEADER =
            "%PDF-1.5\n%\u00E2\u00E3\u00CF\u00D3\n".getBytes(StandardCharsets.ISO_8859_1);

    /** Opens {@code data} natively, retaining it as the document's source bytes. */
    private static PdfDocument openNativeBytes(byte[] data, String password) {
        PdfDocument doc = new PdfDocument(password == null
                ? JpdfiumLib.docOpenBytes(data)
                : JpdfiumLib.docOpenBytesProtected(data, password));
        doc.sourceBytes = data;
        return doc;
    }

    /** Opens {@code data} natively, or returns {@code null} when the native open rejects it. */
    private static PdfDocument tryOpenNativeBytes(byte[] data, String password) {
        try {
            return openNativeBytes(data, password);
        } catch (JPDFiumException ignored) {
            return null;
        }
    }

    /**
     * Opens {@code data} natively, retrying on header-recovered bytes when the first
     * attempt fails and recovery applies.
     */
    private static PdfDocument openBytesWithRecovery(byte[] data, String password) {
        try {
            PdfDocument doc = openNativeBytes(data, password);
            // PDFium itself tolerates a displaced header; surface that (and any
            // extra %PDF- markers in the head window) instead of opening silently.
            doc.openWarnings = leadingWarnings(data, Math.min(data.length, HEADER_SEARCH_BYTES));
            return doc;
        } catch (JPDFiumException failure) {
            if (data.length > HEADER_RECOVERY_MAX_BYTES) throw failure;
            PdfDocument doc = tryRecoveredOpens(data, password);
            if (doc != null) return doc;
            throw failure;
        }
    }

    /**
     * Opens the file at {@code abs} natively, retrying once on header-recovered
     * bytes when the first attempt fails and recovery applies within the size bound.
     */
    private static PdfDocument openPathWithRecovery(Path abs, String password) {
        try {
            PdfDocument doc = new PdfDocument(password == null
                    ? JpdfiumLib.docOpen(abs.toString())
                    : JpdfiumLib.docOpenProtected(abs.toString(), password));
            doc.sourcePath = abs;
            doc.openWarnings = leadingWarningsFromFile(abs);
            return doc;
        } catch (JPDFiumException failure) {
            byte[] data;
            try {
                if (Files.size(abs) > HEADER_RECOVERY_MAX_BYTES) throw failure;
                data = Files.readAllBytes(abs);
            } catch (IOException ignored) {
                throw failure;
            }
            PdfDocument doc = tryRecoveredOpens(data, password);
            if (doc != null) return doc;
            throw failure;
        }
    }

    /**
     * Header-recovery retry for a failed spooled-stream open: reads the spool
     * file (within the recovery size bound) and opens header-recovered bytes.
     * Returns {@code null} when recovery does not apply.
     */
    private static PdfDocument recoverFromSpool(Path spooled, String password) {
        byte[] data;
        try {
            if (Files.size(spooled) > HEADER_RECOVERY_MAX_BYTES) return null;
            data = Files.readAllBytes(spooled);
        } catch (IOException ignored) {
            return null;
        }
        return tryRecoveredOpens(data, password);
    }

    /**
     * Tries the header-recovery stages (see the section comment above) in order.
     * Returns the opened document, or {@code null} when no stage applies or succeeds.
     */
    private static PdfDocument tryRecoveredOpens(byte[] data, String password) {
        int headLimit = Math.min(data.length, HEADER_SEARCH_BYTES);
        int at = indexOf(data, PDF_MARKER, headLimit);
        // Stage 1: trim to a displaced %PDF- header. A garbage prefix may carry
        // fake markers before the real header, so try each plausible candidate
        // (bounded attempts) instead of only the first occurrence.
        int attempts = 0;
        int from = 0;
        while (attempts < MAX_HEADER_CANDIDATES) {
            int candidate = indexOf(data, PDF_MARKER, from, headLimit);
            if (candidate <= 0) break;
            if (hasVersionSuffix(data, candidate)) {
                attempts++;
                PdfDocument doc = tryOpenNativeBytes(
                        Arrays.copyOfRange(data, candidate, data.length), password);
                if (doc != null) {
                    doc.openWarnings = trimmedPrefixWarnings(data, candidate, headLimit);
                    return doc;
                }
            }
            from = candidate + PDF_MARKER.length;
        }
        boolean validAtStart = at == 0
                && data.length >= 9
                && data[5] >= '0' && data[5] <= '9'
                && data[6] == '.'
                && data[7] >= '0' && data[7] <= '9';
        if (validAtStart) return null;
        // PG07 bound: stages 2-3 must not accept an arbitrarily large leading
        // prefix. Require a PDF anchor (%PDF- marker or an object header)
        // inside the head window; otherwise decline without the whole-file
        // salvage scan, and the original failure stands.
        int anchor = firstObjectAnchor(data, headLimit);
        if (at < 0 && anchor < 0) return null;
        if (at < 0 && anchor >= 0) {
            byte[] recovered = new byte[FRESH_HEADER.length + data.length];
            System.arraycopy(FRESH_HEADER, 0, recovered, 0, FRESH_HEADER.length);
            System.arraycopy(data, 0, recovered, FRESH_HEADER.length, data.length);
            PdfDocument doc = tryOpenNativeBytes(recovered, password);
            if (doc != null) {
                List<String> warnings = new ArrayList<>();
                warnings.add("No usable %PDF- header in the first megabyte; a synthesized %PDF- header was prepended"
                        + " and the parser rebuilt the cross-reference table (" + anchor
                        + " leading byte(s) before the first object header)");
                warnings.addAll(leadingWarnings(data, headLimit));
                doc.openWarnings = List.copyOf(warnings);
                return doc;
            }
        }
        byte[] salvaged = salvageRebuild(data);
        if (salvaged == null) return null;
        PdfDocument doc = tryOpenNativeBytes(salvaged, password);
        if (doc != null) {
            List<String> warnings = new ArrayList<>();
            warnings.add("Cross-reference table was regenerated by scanning for object headers (salvage rebuild)");
            if (at < 0) {
                warnings.add("No usable %PDF- header in the first megabyte; a synthesized %PDF- header was prepended");
            }
            warnings.addAll(leadingWarnings(data, headLimit));
            doc.openWarnings = List.copyOf(warnings);
        }
        return doc;
    }

    /** True when the bytes after a {@code %PDF-} marker look like a version ({@code d.d}). */
    private static boolean hasVersionSuffix(byte[] data, int at) {
        int v = at + PDF_MARKER.length;
        return v + 2 < data.length
                && data[v] >= '0' && data[v] <= '9'
                && data[v + 1] == '.'
                && data[v + 2] >= '0' && data[v + 2] <= '9';
    }

    /**
     * Offset of the first indirect-object header ({@code <num> <gen> obj} at a line
     * start) inside {@code data[0, limit)}, or {@code -1}. Used only to bound how
     * much leading garbage header recovery will accept (PG07); the full salvage
     * scan in {@link #salvageRebuild} remains responsible for the xref rebuild.
     */
    private static int firstObjectAnchor(byte[] data, int limit) {
        int n = Math.min(limit, data.length);
        for (int i = 0; i < n; i++) {
            if (i > 0 && data[i - 1] != '\n' && data[i - 1] != '\r') continue;
            if (data[i] < '0' || data[i] > '9') continue;
            long num = parsePdfUnsigned(data, i, 10_000_000L);
            if (num <= 0) continue;
            int j = skipPdfWhitespace(data, endOfPdfUnsigned(data, i));
            long gen = parsePdfUnsigned(data, j, 99_999L);
            if (gen < 0) continue;
            int k = skipPdfWhitespace(data, endOfPdfUnsigned(data, j));
            if (k + 2 >= data.length
                    || data[k] != 'o' || data[k + 1] != 'b' || data[k + 2] != 'j') {
                continue;
            }
            int after = k + 3;
            if (after < data.length && !isPdfWhitespace(data[after])
                    && data[after] != '<' && data[after] != '/') {
                continue;
            }
            return i;
        }
        return -1;
    }

    /**
     * Warnings for leading bytes the parser skipped to reach the first
     * {@code %PDF-} marker in {@code data[0, limit)}, plus a note when further
     * markers appear in the window (embedded/prepended second documents).
     * Empty for a clean header at offset 0 with no extra markers.
     */
    private static List<String> leadingWarnings(byte[] data, int limit) {
        List<String> warnings = new ArrayList<>();
        int first = indexOf(data, PDF_MARKER, limit);
        if (first > 0) {
            warnings.add("Skipped " + first + " leading byte(s) before the %PDF- header at offset "
                    + first + leadingKindNote(data));
        }
        if (first >= 0) {
            int extra = countMarkers(data, first + PDF_MARKER.length, limit);
            if (extra > 0) {
                warnings.add("Additional %PDF- marker(s) within the first megabyte after the opened header ("
                        + extra + " extra): the file may embed or prepend more than one document; only one was opened");
            }
        }
        return List.copyOf(warnings);
    }

    /** Warnings for a stage-1 open trimmed to the header at {@code candidate}. */
    private static List<String> trimmedPrefixWarnings(byte[] data, int candidate, int limit) {
        List<String> warnings = new ArrayList<>();
        warnings.add("Skipped " + candidate + " leading byte(s) before the %PDF- header at offset "
                + candidate + leadingKindNote(data));
        int skippedMarkers = countMarkers(data, 0, candidate);
        if (skippedMarkers > 0) {
            warnings.add(skippedMarkers + " additional %PDF- marker(s) in the skipped prefix were not used");
        }
        int extra = countMarkers(data, candidate + PDF_MARKER.length, limit);
        if (extra > 0) {
            warnings.add("Additional %PDF- marker(s) within the first megabyte after the opened header ("
                    + extra + " extra): the file may embed or prepend more than one document; only one was opened");
        }
        return List.copyOf(warnings);
    }

    /** Counts {@code %PDF-} markers fully inside {@code data[from, limit)}. */
    private static int countMarkers(byte[] data, int from, int limit) {
        int count = 0;
        int at = from;
        while (true) {
            int next = indexOf(data, PDF_MARKER, at, limit);
            if (next < 0) return count;
            count++;
            at = next + PDF_MARKER.length;
        }
    }

    /**
     * Names a recognizable non-PDF signature at offset 0 of {@code data}, so a
     * polyglot prefix (ZIP, executable, ...) is identifiable from the warning
     * instead of being silently discarded. Empty for unrecognized bytes.
     */
    private static String leadingKindNote(byte[] data) {
        if (data.length >= 4 && data[0] == 'P' && data[1] == 'K' && data[2] == 3 && data[3] == 4) {
            return "; leading bytes carry a ZIP signature (PK\\x03\\x04): non-PDF content was discarded";
        }
        if (data.length >= 4 && data[0] == 0x7F && data[1] == 'E' && data[2] == 'L' && data[3] == 'F') {
            return "; leading bytes carry an ELF signature: non-PDF content was discarded";
        }
        if (data.length >= 8 && data[0] == (byte) 0x89 && data[1] == 'P' && data[2] == 'N' && data[3] == 'G') {
            return "; leading bytes carry a PNG signature: non-PDF content was discarded";
        }
        if (data.length >= 4 && data[0] == 'G' && data[1] == 'I' && data[2] == 'F' && data[3] == '8') {
            return "; leading bytes carry a GIF signature: non-PDF content was discarded";
        }
        if (data.length >= 7 && data[0] == 'R' && data[1] == 'a' && data[2] == 'r' && data[3] == '!'
                && data[4] == 0x1A && data[5] == 7) {
            return "; leading bytes carry a RAR signature: non-PDF content was discarded";
        }
        if (data.length >= 2 && data[0] == 'M' && data[1] == 'Z') {
            return "; leading bytes carry an MZ (PE/DOS executable) signature: non-PDF content was discarded";
        }
        return "";
    }

    /** Best-effort {@link #leadingWarnings} from the head of a file; empty on any read failure. */
    private static List<String> leadingWarningsFromFile(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            byte[] head = in.readNBytes(HEADER_SEARCH_BYTES);
            return head.length == 0 ? List.of() : leadingWarnings(head, head.length);
        } catch (IOException | RuntimeException ignored) {
            // Warning analysis must never fail an otherwise successful open.
            return List.of();
        }
    }

    /** First index of {@code needle} fully inside {@code data[0, limit)}, or -1. */
    private static int indexOf(byte[] data, byte[] needle, int limit) {
        return indexOf(data, needle, 0, limit);
    }

    /** First index of {@code needle} fully inside {@code data[from, limit)}, or -1. */
    private static int indexOf(byte[] data, byte[] needle, int from, int limit) {
        outer:
        for (int i = Math.max(from, 0); i + needle.length <= limit; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (data[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private static boolean isPdfWhitespace(byte b) {
        return b == ' ' || b == '\t' || b == '\r' || b == '\n' || b == '\f' || b == 0;
    }

    private static int skipPdfWhitespace(byte[] data, int i) {
        while (i < data.length && isPdfWhitespace(data[i])) i++;
        return i;
    }

    /** Parses an unsigned decimal at {@code i}; returns {@code -1} when no digit is present. */
    private static long parsePdfUnsigned(byte[] data, int i, long max) {
        long value = 0;
        boolean any = false;
        while (i < data.length && data[i] >= '0' && data[i] <= '9') {
            value = value * 10 + (data[i] - '0');
            if (value > max) return -1;
            any = true;
            i++;
        }
        return any ? value : -1;
    }

    private static int endOfPdfUnsigned(byte[] data, int i) {
        while (i < data.length && data[i] >= '0' && data[i] <= '9') i++;
        return i;
    }

    /**
     * Finds the last parseable {@code key <num> <gen> R} reference in {@code data},
     * or {@code null}. Trailer dictionaries sit at the end of the file, so the
     * last occurrence wins; earlier occurrences are tried when the last one
     * does not parse as a reference.
     */
    private static int[] findLastPdfRef(byte[] data, String key) {
        byte[] needle = key.getBytes(StandardCharsets.ISO_8859_1);
        int from = data.length - needle.length;
        while (from >= 0) {
            int at = lastIndexOf(data, needle, from);
            if (at < 0) return null;
            int i = skipPdfWhitespace(data, at + needle.length);
            long num = parsePdfUnsigned(data, i, 10_000_000L);
            if (num > 0) {
                int j = skipPdfWhitespace(data, endOfPdfUnsigned(data, i));
                long gen = parsePdfUnsigned(data, j, 99_999L);
                if (gen >= 0) {
                    int k = skipPdfWhitespace(data, endOfPdfUnsigned(data, j));
                    if (k < data.length && data[k] == 'R') {
                        return new int[] {(int) num, (int) gen};
                    }
                }
            }
            from = at - 1;
        }
        return null;
    }

    /** Last index of {@code needle} starting at or before {@code from}, or -1. */
    private static int lastIndexOf(byte[] data, byte[] needle, int from) {
        outer:
        for (int i = Math.min(from, data.length - needle.length); i >= 0; i--) {
            for (int j = 0; j < needle.length; j++) {
                if (data[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    /**
     * Salvage-scan rebuild: scans {@code data} for indirect object headers at
     * line starts ({@code <num> <gen> obj}; the latest occurrence of each object
     * wins, as in incremental updates) and returns the same bytes behind a fresh
     * header with a regenerated classic xref table and trailer, or {@code null}
     * when no objects or no {@code /Root} reference can be found. Objects packed
     * in object streams are invisible to the scan; stage 2 (fresh header only)
     * is the recovery for those.
     *
     * <p>Package-private (not part of the public API) so tests can verify the
     * salvage output directly: end-to-end fixtures are usually rescued by an
     * earlier stage and would never exercise this path.
     */
    static byte[] salvageRebuild(byte[] data) {
        Map<Integer, long[]> objects = new HashMap<>();
        int maxNum = 0;
        int n = data.length;
        for (int i = 0; i < n; i++) {
            if (i > 0 && data[i - 1] != '\n' && data[i - 1] != '\r') continue;
            if (data[i] < '0' || data[i] > '9') continue;
            long num = parsePdfUnsigned(data, i, 10_000_000L);
            if (num <= 0) continue;
            int j = skipPdfWhitespace(data, endOfPdfUnsigned(data, i));
            long gen = parsePdfUnsigned(data, j, 99_999L);
            if (gen < 0) continue;
            int k = skipPdfWhitespace(data, endOfPdfUnsigned(data, j));
            if (k + 2 >= n
                    || data[k] != 'o' || data[k + 1] != 'b' || data[k + 2] != 'j') {
                continue;
            }
            int after = k + 3;
            if (after < n && !isPdfWhitespace(data[after])
                    && data[after] != '<' && data[after] != '/') {
                continue;
            }
            objects.put((int) num, new long[] {gen, i});
            if (num > maxNum) maxNum = (int) num;
            i = k + 2;
        }
        if (objects.isEmpty()) return null;
        int[] root = findLastPdfRef(data, "/Root");
        if (root == null) return null;
        int[] encrypt = findLastPdfRef(data, "/Encrypt");
        int[] info = findLastPdfRef(data, "/Info");

        StringBuilder xref = new StringBuilder();
        xref.append("xref\n0 ").append(maxNum + 1).append('\n');
        xref.append("0000000000 65535 f \n");
        for (int num = 1; num <= maxNum; num++) {
            long[] entry = objects.get(num);
            if (entry == null) {
                xref.append("0000000000 65535 f \n");
            } else {
                xref.append(String.format("%010d %05d n \n",
                        entry[1] + FRESH_HEADER.length, entry[0]));
            }
        }
        long xrefOffset = (long) FRESH_HEADER.length + data.length + 1;
        xref.append("trailer\n<< /Size ").append(maxNum + 1);
        xref.append(" /Root ").append(root[0]).append(' ').append(root[1]).append(" R");
        if (encrypt != null) {
            xref.append(" /Encrypt ").append(encrypt[0]).append(' ').append(encrypt[1]).append(" R");
        }
        if (info != null) {
            xref.append(" /Info ").append(info[0]).append(' ').append(info[1]).append(" R");
        }
        xref.append(" >>\nstartxref\n").append(xrefOffset).append("\n%%EOF\n");

        byte[] xrefBytes = xref.toString().getBytes(StandardCharsets.ISO_8859_1);
        byte[] recovered = new byte[FRESH_HEADER.length + data.length + 1 + xrefBytes.length];
        System.arraycopy(FRESH_HEADER, 0, recovered, 0, FRESH_HEADER.length);
        System.arraycopy(data, 0, recovered, FRESH_HEADER.length, data.length);
        recovered[FRESH_HEADER.length + data.length] = '\n';
        System.arraycopy(xrefBytes, 0, recovered,
                FRESH_HEADER.length + data.length + 1, xrefBytes.length);
        return recovered;
    }

    /**
     * Open a document from a file path.
     *
     * @param path path to a PDF file; must not be null
     * @return open document, closed by the caller
     */
    public static PdfDocument open(Path path) {
        if (path == null) throw new IllegalArgumentException("path must not be null");
        return openPathWithRecovery(path.toAbsolutePath(), null);
    }

    /**
     * Open raw PDF bytes.
     *
     * <p>The array is retained by reference for the life of the document so a
     * signed document can be returned byte-for-byte; the caller must therefore
     * not modify it until the document is closed. {@link #sourceBytes()} returns
     * a defensive copy for callers that need the open-time bytes.
     */
    public static PdfDocument open(byte[] data) {
        if (data == null) throw new IllegalArgumentException("data must not be null");
        if (data.length == 0) throw new IllegalArgumentException("data must not be empty");
        // Retained by reference (not copied) on the direct path: an eager
        // whole-document copy cost more than the open itself on hot paths and
        // regressed the byte-open benchmark, so the snapshot contract moves to
        // the caller: do not mutate the array until the document is closed.
        // sourceBytes() still clones. On header recovery the retained bytes are
        // the recovered copy actually opened.
        return openBytesWithRecovery(data, null);
    }

    /**
     * Open password-protected raw PDF bytes (see {@link #open(Path, String)} for
     * the shared null/empty password contract). Like {@link #open(byte[])}, the
     * array is retained by reference and must not be mutated while the document
     * is open.
     */
    public static PdfDocument open(byte[] data, String password) {
        if (data == null) throw new IllegalArgumentException("data must not be null");
        if (data.length == 0) throw new IllegalArgumentException("data must not be empty");
        if (password == null) throw new IllegalArgumentException("password must not be null");
        return openBytesWithRecovery(data, password.isEmpty() ? null : password);
    }

    /**
     * Opens a document from a stream.
     *
     * <p><strong>No size limit is applied.</strong> The stream is spooled to an
     * owned temporary file and PDFium opens it file-backed, so peak memory stays
     * bounded by the copy buffer regardless of document size. That is what makes
     * the absence of a default limit safe: an unbounded stream cannot exhaust the
     * heap, and is never materialised as a whole-document {@code byte[]}.
     *
     * <p>For untrusted input prefer {@link #open(InputStream, long)}, which
     * rejects an over-long stream while spooling instead of writing it all out.
     *
     * @param in source stream (fully consumed)
     */
    public static PdfDocument open(InputStream in) throws IOException {
        return openStream(in, null, null);
    }

    /**
     * Opens a document from a stream, refusing to spool more than
     * {@code maxBytes} bytes.
     *
     * <p>This is the opt-in bound for untrusted input: the stream is rejected as
     * soon as it exceeds {@code maxBytes}, so neither the heap nor the temporary
     * file can grow without limit.
     *
     * @param in       source stream (fully consumed up to the bound)
     * @param maxBytes maximum bytes to spool; non-positive values are rejected
     * @throws IllegalArgumentException if the stream exceeds {@code maxBytes}
     */
    public static PdfDocument open(InputStream in, long maxBytes) throws IOException {
        if (maxBytes <= 0) throw new IllegalArgumentException("maxBytes must be > 0");
        return openStream(in, maxBytes, null);
    }

    /**
     * Opens a password-protected document from a stream.
     *
     * <p>See {@link #open(InputStream)} for the file-backed spooling contract.
     */
    public static PdfDocument open(InputStream in, String password) throws IOException {
        if (password == null) throw new IllegalArgumentException("password must not be null");
        if (password.isEmpty()) return openStream(in, null, null);
        return openStream(in, null, password);
    }

    /**
     * Opens a password-protected document from a stream with an explicit spool bound
     * (see {@link #open(InputStream, long)} and the shared password contract on
     * {@link #open(Path, String)}).
     */
    public static PdfDocument open(InputStream in, String password, long maxBytes) throws IOException {
        if (password == null) throw new IllegalArgumentException("password must not be null");
        if (maxBytes <= 0) throw new IllegalArgumentException("maxBytes must be > 0");
        if (password.isEmpty()) return openStream(in, maxBytes, null);
        return openStream(in, maxBytes, password);
    }

    /**
     * Spool {@code in} to an owner-only temporary file and open it file-backed.
     *
     * <p>The temp file outlives this call because PDFium keeps its own handle on
     * the document, so it is deleted by {@link #close()}. Every failure path
     * deletes it immediately, so a rejected stream leaves nothing behind.
     */
    private static PdfDocument openStream(InputStream in, Long maxBytes, String password)
            throws IOException {
        if (in == null) throw new IllegalArgumentException("in must not be null");
        Path spooled = spool(in, maxBytes);
        long handle = 0;
        boolean ok = false;
        try {
            try {
                handle = password == null
                        ? JpdfiumLib.docOpen(spooled.toAbsolutePath().toString())
                        : JpdfiumLib.docOpenProtected(spooled.toAbsolutePath().toString(), password);
            } catch (JPDFiumException failure) {
                // One header-recovery attempt from the spooled bytes (see
                // tryRecoveredOpens); the recovered document is bytes-backed,
                // so the spool file is deleted below via the !ok cleanup path.
                PdfDocument recovered = recoverFromSpool(spooled, password);
                if (recovered != null) {
                    deleteQuietly(spooled);
                    ok = true;
                    return recovered;
                }
                throw failure;
            }
            PdfDocument doc = new PdfDocument(handle, spooled);
            doc.openWarnings = leadingWarningsFromFile(spooled);
            ok = true;
            return doc;
        } finally {
            if (!ok) {
                // The constructor can still throw (for example while resolving the
                // raw handle), so the native document is closed here and the spool
                // is removed instead of being orphaned.
                if (handle != 0) JpdfiumLib.docClose(handle);
                deleteQuietly(spooled);
            }
        }
    }

    /**
     * Copy a stream to an owner-only temporary file, enforcing an optional bound.
     *
     * <p>The bound is checked as bytes arrive, so an over-long or endless stream
     * is abandoned without ever being fully written.
     */
    private static Path spool(InputStream in, Long maxBytes) throws IOException {
        Path tmp;
        try {
            tmp = Files.createTempFile("jpdfium-spool-", ".pdf",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } catch (UnsupportedOperationException ignored) {
            tmp = Files.createTempFile("jpdfium-spool-", ".pdf");
        }
        try {
            try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(tmp))) {
                byte[] buf = new byte[64 * 1024];
                long total = 0;
                int n;
                while ((n = in.read(buf)) != -1) {
                    total += n;
                    if (maxBytes != null && total > maxBytes) {
                        throw new IllegalArgumentException("input stream exceeds maxBytes=" + maxBytes);
                    }
                    out.write(buf, 0, n);
                }
            }
            return tmp;
        } catch (Throwable e) {
            // Covers Error (OOM, StackOverflow) as well as IOException and
            // RuntimeException, so a partially written spool is never left behind.
            deleteQuietly(tmp);
            throw e;
        }
    }

    private static void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException ignored) {
            // Best effort: a leftover spool is removed by the OS temp sweeper.
        }
    }

    /**
     * Open a document from a file.
     *
     * @param file PDF file; must not be null
     * @return open document, closed by the caller
     */
    public static PdfDocument open(File file) {
        if (file == null) throw new IllegalArgumentException("file must not be null");
        return open(file.toPath());
    }

    /**
     * Open a password-protected document from a file (see {@link #open(Path, String)}
     * for the shared null/empty password contract).
     *
     * @param file     PDF file; must not be null
     * @param password document password; null is rejected, empty falls back to a plain open
     * @return open document, closed by the caller
     */
    public static PdfDocument open(File file, String password) {
        if (file == null) throw new IllegalArgumentException("file must not be null");
        return open(file.toPath(), password);
    }

    /**
     * Open a document from a byte buffer.
     *
     * <p>Direct buffers use a zero-copy view; the position advances to the limit,
     * matching the heap path which consumes remaining bytes via {@code get}.
     * Heap buffers copy once via {@code docOpenBytes} because the generated
     * downcalls reject heap segments.
     */
    public static PdfDocument open(ByteBuffer buffer) {
        if (buffer == null) throw new IllegalArgumentException("buffer must not be null");
        if (buffer.isDirect()) {
            // View, don't copy: the bridge copies synchronously inside the downcall,
            // so peak heap cost is zero instead of one full-document byte[] transient.
            // Heap buffers still copy once via docOpenBytes (jextract downcalls reject them).
            int remaining = buffer.remaining();
            MemorySegment seg = MemorySegment.ofBuffer(buffer.duplicate());
            try {
                long handle = JpdfiumLib.docOpenSegment(seg, seg.byteSize());
                // Bounded head copy (at most the search window) for warning analysis,
                // taken from a duplicate before the position advance below.
                byte[] head = new byte[Math.min(remaining, HEADER_SEARCH_BYTES)];
                buffer.duplicate().get(head);
                // Advance position to match the heap path (buffer.get(bytes) does the same).
                buffer.position(buffer.position() + remaining);
                PdfDocument doc = new PdfDocument(handle);
                doc.openWarnings = leadingWarnings(head, head.length);
                return doc;
            } catch (JPDFiumException failure) {
                // Header-recovery fallback (see tryRecoveredOpens): materialise
                // the remaining bytes once and retry through the recovering
                // byte open.
                byte[] bytes = new byte[remaining];
                buffer.duplicate().get(bytes);
                try {
                    PdfDocument doc = openBytesWithRecovery(bytes, null);
                    buffer.position(buffer.position() + remaining);
                    return doc;
                } catch (JPDFiumException ignored) {
                    throw failure;
                }
            }
        }
        byte[] bytes = new byte[buffer.remaining()];
        buffer.get(bytes);
        return open(bytes);
    }

    /**
     * Open a password-protected document from a byte buffer (see
     * {@link #open(Path, String)} for the shared null/empty password contract).
     * A heap buffer is copied once; the position advances to the limit.
     *
     * @param buffer   source buffer; must not be null
     * @param password document password; null is rejected, empty falls back to {@link #open(ByteBuffer)}
     * @return open document, closed by the caller
     */
    public static PdfDocument open(ByteBuffer buffer, String password) {
        if (buffer == null) throw new IllegalArgumentException("buffer must not be null");
        if (password == null) throw new IllegalArgumentException("password must not be null");
        if (password.isEmpty()) return open(buffer);
        // Password path still needs heap bytes (no segment+password ABI); single copy only.
        byte[] bytes = new byte[buffer.remaining()];
        buffer.get(bytes);
        return open(bytes, password);
    }

    /**
     * Open a password-protected document.
     *
     * <p>Password contract (consistent across all {@code open} overloads):
     * {@code null} is rejected with {@link IllegalArgumentException}, while an
     * empty password falls back to a plain open - PDFium accepts empty passwords
     * for documents that need none, so emptiness alone is not an error.
     */
    public static PdfDocument open(Path path, String password) {
        if (path == null) throw new IllegalArgumentException("path must not be null");
        if (password == null) throw new IllegalArgumentException("password must not be null");
        if (password.isEmpty()) return open(path);
        return openPathWithRecovery(path.toAbsolutePath(), password);
    }

    /** Original open path, or null when not file-backed. Never deleted here. */
    public Path sourcePath() {
        return sourcePath;
    }

    /**
     * Retained open-time bytes when the document was opened from a byte array,
     * or {@code null} otherwise (file-backed and stream documents never
     * materialise the whole document on the heap; for those, read the original
     * lazily via {@link #sourcePath()}). A defensive copy is returned so callers
     * can rely on the retained bytes being immutable; the retained array itself
     * is the one passed to {@link #open(byte[])} and remains the caller's
     * responsibility not to mutate while the document is open.
     */
    public byte[] sourceBytes() {
        byte[] s = sourceBytes;
        return s == null ? null : s.clone();
    }

    /**
     * Non-fatal workarounds applied while opening this document: leading bytes
     * skipped before the {@code %PDF-} header (with a note when those bytes carry
     * a recognizable non-PDF signature such as ZIP), additional {@code %PDF-}
     * markers in the leading megabyte, a synthesized header, or a regenerated
     * cross-reference table. Empty when the document was opened exactly as
     * supplied. Recovery never accepts a leading prefix beyond the first
     * megabyte; such files fail to open instead.
     *
     * @return immutable list of human-readable warning strings, never null
     */
    public List<String> openWarnings() {
        return openWarnings;
    }

    /**
     * Create a document with one page per image, using default
     * {@link ImageToPdfOptions} (page sized to the image).
     *
     * @param images source images, laid out one page each in list order
     * @return new in-memory document
     */
    public static PdfDocument fromImages(List<BufferedImage> images) {
        return PdfImageConverter.imagesToPdfFromImages(images, ImageToPdfOptions.builder().build());
    }

    /**
     * Create a document with one page per image and explicit page options.
     *
     * @param images  source images, laid out one page each in list order
     * @param options page sizing, margins, and compression policy
     * @return new in-memory document
     */
    public static PdfDocument fromImages(List<BufferedImage> images, ImageToPdfOptions options) {
        return PdfImageConverter.imagesToPdfFromImages(images, options);
    }

    /**
     * Create a PDF document containing a single image.
     *
     * @param imagePath path to image file
     * @return new PDF document
     * @throws IOException if reading or decoding fails
     */
    public static PdfDocument fromImage(Path imagePath) throws IOException {
        return PdfImageConverter.imageToPdf(imagePath, ImageToPdfOptions.builder().build());
    }

    /**
     * Create a PDF document containing a single image with custom options.
     */
    public static PdfDocument fromImage(Path imagePath, ImageToPdfOptions options) throws IOException {
        return PdfImageConverter.imageToPdf(imagePath, options);
    }

    /**
     * Create a PDF document containing a single image file.
     */
    public static PdfDocument fromImage(File imageFile) throws IOException {
        if (imageFile == null) throw new IllegalArgumentException("imageFile must not be null");
        return fromImage(imageFile.toPath());
    }

    /**
     * Create a PDF document containing a single image file with custom options.
     */
    public static PdfDocument fromImage(File imageFile, ImageToPdfOptions options) throws IOException {
        if (imageFile == null) throw new IllegalArgumentException("imageFile must not be null");
        return fromImage(imageFile.toPath(), options);
    }

    /**
     * Create a PDF document containing a single BufferedImage.
     */
    public static PdfDocument fromImage(BufferedImage image) {
        return fromImages(List.of(image));
    }

    /**
     * Create a PDF document containing a single BufferedImage with custom options.
     */
    public static PdfDocument fromImage(BufferedImage image, ImageToPdfOptions options) {
        return fromImages(List.of(image), options);
    }

    /**
     * Create a PDF document from multiple image paths.
     */
    public static PdfDocument fromImages(Path... imagePaths) throws IOException {
        if (imagePaths == null || imagePaths.length == 0) {
            throw new IllegalArgumentException("At least one image path is required");
        }
        return PdfImageConverter.imagesToPdf(List.of(imagePaths), ImageToPdfOptions.builder().build());
    }

    /**
     * Create a PDF document from a list of image paths.
     */
    public static PdfDocument fromImagePaths(List<Path> imagePaths) throws IOException {
        return PdfImageConverter.imagesToPdf(imagePaths, ImageToPdfOptions.builder().build());
    }

    /**
     * Create a PDF document from a list of image paths with custom options.
     */
    public static PdfDocument fromImagePaths(List<Path> imagePaths, ImageToPdfOptions options) throws IOException {
        return PdfImageConverter.imagesToPdf(imagePaths, options);
    }

    /**
     * Create a PDF document from multiple image files.
     */
    public static PdfDocument fromImages(File... imageFiles) throws IOException {
        if (imageFiles == null || imageFiles.length == 0) {
            throw new IllegalArgumentException("At least one image file is required");
        }
        return fromImageFiles(List.of(imageFiles));
    }

    /**
     * Create a PDF document from a list of image files.
     */
    public static PdfDocument fromImageFiles(List<File> imageFiles) throws IOException {
        return fromImageFiles(imageFiles, ImageToPdfOptions.builder().build());
    }

    /**
     * Create a PDF document from a list of image files with custom options.
     */
    public static PdfDocument fromImageFiles(List<File> imageFiles, ImageToPdfOptions options) throws IOException {
        if (imageFiles == null || imageFiles.isEmpty()) {
            throw new IllegalArgumentException("imageFiles must not be empty");
        }
        List<Path> paths = new ArrayList<>(imageFiles.size());
        for (File f : imageFiles) {
            paths.add(f.toPath());
        }
        return PdfImageConverter.imagesToPdf(paths, options);
    }

    /**
     * Create a PDF document from one or more raw image byte arrays.
     * Supports multi-page TIFFs and mixed image formats.
     */
    public static PdfDocument fromImageBytes(byte[]... imageBytes) throws IOException {
        if (imageBytes == null || imageBytes.length == 0) {
            throw new IllegalArgumentException("At least one image byte array is required");
        }
        return fromImageBytes(List.of(imageBytes), ImageToPdfOptions.builder().build());
    }

    /**
     * Create a PDF document from a list of raw image byte arrays.
     */
    public static PdfDocument fromImageBytes(List<byte[]> imageBytes) throws IOException {
        return fromImageBytes(imageBytes, ImageToPdfOptions.builder().build());
    }

    /**
     * Create a PDF document from a list of raw image byte arrays with custom options.
     */
    public static PdfDocument fromImageBytes(List<byte[]> imageBytes, ImageToPdfOptions options) throws IOException {
        return PdfImageConverter.imagesToPdfFromBytes(imageBytes, options);
    }

    /**
     * Create a PDF document from a single raw image byte array.
     */
    public static PdfDocument fromImage(byte[] imageBytes) throws IOException {
        return fromImage(imageBytes, ImageToPdfOptions.builder().build());
    }

    /**
     * Create a PDF document from a single raw image byte array with custom options.
     */
    public static PdfDocument fromImage(byte[] imageBytes, ImageToPdfOptions options) throws IOException {
        if (imageBytes == null) throw new IllegalArgumentException("imageBytes must not be null");
        return fromImageBytes(List.of(imageBytes), options);
    }

    /**
     * Create a PDF document from an image InputStream.
     */
    public static PdfDocument fromImage(InputStream in) throws IOException {
        return fromImage(in, ImageToPdfOptions.builder().build());
    }

    /**
     * Create a PDF document from an image InputStream with custom options.
     */
    public static PdfDocument fromImage(InputStream in, ImageToPdfOptions options) throws IOException {
        if (in == null) throw new IllegalArgumentException("in must not be null");
        return fromImage(in.readAllBytes(), options);
    }

    /**
     * Create a PDF document from multiple image InputStreams.
     */
    public static PdfDocument fromImageStreams(List<InputStream> streams) throws IOException {
        return fromImageStreams(streams, ImageToPdfOptions.builder().build());
    }

    /**
     * Create a PDF document from multiple image InputStreams with custom options.
     */
    public static PdfDocument fromImageStreams(List<InputStream> streams, ImageToPdfOptions options) throws IOException {
        return PdfImageConverter.imagesToPdfFromStreams(streams, options);
    }

    /**
     * Create a new, empty document.
     *
     * <p>This is the recommended base for page-import operations
     * ({@link PdfPageImporter}): PDFium's page exporter leaves stale object
     * references behind when importing into a document that already has
     * content, which can crash the save path for large merges.
     */
    public static PdfDocument createEmpty() {
        return new PdfDocument(JpdfiumLib.docCreate());
    }

    /**
     * Merge multiple PDF files into a single output file using the fast, lossless QPDF engine
     * with automatic fallback to safe PDFium page import if QPDF is unavailable.
     *
     * @param inputPaths  list of input PDF file paths
     * @param outputPath destination PDF file path
     * @throws IOException on I/O error
     */
    public static void merge(List<Path> inputPaths, Path outputPath) throws IOException {
        try (PdfDocument merged = PdfMerge.mergeFiles(inputPaths)) {
            merged.save(outputPath);
        }
    }

    /**
     * Merge multiple PDF byte arrays into a single merged PDF byte array.
     * Uses QPDF when available with fallback to safe PDFium page import.
     *
     * @param inputs list of PDF byte arrays
     * @return merged PDF bytes
     * @throws IllegalArgumentException if {@code inputs} is null or empty
     */
    public static byte[] mergeBytes(List<byte[]> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            throw new IllegalArgumentException("inputs must not be null or empty");
        }
        if (PdfMerger.isSupported()) {
            byte[] result = PdfMerger.mergeBytes(inputs);
            if (result != null) return result;
        }
        List<PdfDocument> docs = new ArrayList<>(inputs.size());
        try {  // NOPMD - documents are owned by the list and closed below
            for (byte[] b : inputs) docs.add(open(b));
            try (PdfDocument merged = PdfMerge.merge(docs)) {
                return merged.saveBytes();
            }
        } finally {
            for (PdfDocument d : docs) {  // NOPMD - each document is closed in this loop
                try { d.close(); } catch (Exception _) {}
            }
        }
    }

    /**
     * Merge multiple open PDF documents into a single new document.
     *
     * <p>Delegates to {@link PdfMerge#merge(List)} to ensure bookmarks are preserved,
     * objects deduplicated, and stale references avoided.
     *
     * @param documents list of documents to merge in order
     * @return merged document
     */
    public static PdfDocument mergeDocuments(List<PdfDocument> documents) {
        return PdfMerge.merge(documents);
    }

    /**
     * Merge multiple open PDF documents into a single new document.
     *
     * <p>Delegates to {@link PdfMerge#merge(List)} to ensure bookmarks are preserved,
     * objects deduplicated, and stale references avoided.
     *
     * @param documents documents to merge in order
     * @return merged document
     */
    public static PdfDocument merge(PdfDocument... documents) {
        if (documents == null || documents.length == 0) {
            throw new IllegalArgumentException("At least one document is required");
        }
        return PdfMerge.merge(List.of(documents));
    }

    /**
     * Number of pages in the document.
     *
     * @return page count
     */
    public int pageCount() {
        ensureOpen();
        return JpdfiumLib.docPageCount(handle);
    }

    /**
     * Open a page for rendering or editing. The returned handle owns native
     * state and must be closed by the caller; it is invalidated by structural
     * document operations (see {@link PdfPage}).
     *
     * @param index zero-based page index
     * @return open page handle
     */
    public PdfPage page(int index) {
        ensureOpen();
        return PdfPage.open(this, handle, index);
    }

    /**
     * Get the count of named page registrations in the given tree (/Names /Pages or /Names /Templates).
     */
    public int namedPageCount(PdfNamedPages.Tree tree) {
        ensureOpen();
        return PdfNamedPages.count(rawDocSegment, tree);
    }

    /**
     * List all entries in the given named page tree.
     */
    public List<PdfNamedPages.NamedPageEntry> namedPages(PdfNamedPages.Tree tree) {
        ensureOpen();
        return PdfNamedPages.list(rawDocSegment, tree);
    }

    /**
     * Register a name for a page's object number in {@code /Names /Pages}.
     */
    public boolean setNamedPage(String name, int pageObjectNumber) {
        ensureOpen();
        boolean set = PdfNamedPages.setNamedPage(rawDocSegment, name, pageObjectNumber);
        if (set) markContentModified();
        return set;
    }

    /**
     * Remove a named page registration by name.
     */
    public boolean removeNamedPage(String name) {
        ensureOpen();
        boolean removed = PdfNamedPages.removeNamedPage(rawDocSegment, name);
        if (removed) markContentModified();
        return removed;
    }

    /**
     * Return the indirect object number of the page at the given zero-based index.
     * Returns 0 when the native build does not support the lookup.
     */
    public int getPageObjectNumber(int pageIndex) {
        ensureOpen();
        return PdfNamedPages.getPageObjectNumber(rawDocSegment, pageIndex);
    }

    /**
     * Executes the given action on each page in the document in sequential order.
     * Each page is automatically closed after the action completes.
     *
     * @param action consumer receiving each open page
     */
    public void forEachPage(Consumer<PdfPage> action) {
        ensureOpen();
        if (action == null) throw new IllegalArgumentException("action must not be null");
        int count = pageCount();
        for (int i = 0; i < count; i++) {
            try (PdfPage page = page(i)) {
                action.accept(page);
            }
        }
    }

    /**
     * Executes the given action on each page in the document along with its 0-based page index.
     * Each page is automatically closed after the action completes.
     *
     * @param action consumer receiving each open page and its index
     */
    public void forEachPage(ObjIntConsumer<PdfPage> action) {
        ensureOpen();
        if (action == null) throw new IllegalArgumentException("action must not be null");
        int count = pageCount();
        for (int i = 0; i < count; i++) {
            try (PdfPage page = page(i)) {
                action.accept(page, i);
            }
        }
    }

    /**
     * Creates a new {@link PdfRenderer} for this document.
     */
    public PdfRenderer renderer() {
        ensureOpen();
        return new PdfRenderer(this);
    }

    /**
     * Renders all pages in sequential order at the specified DPI.
     */
    public List<BufferedImage> renderImages(float dpi) {
        return renderer().renderImages(dpi);
    }

    /**
     * Renders all pages in sequential order at the specified DPI with the given color type.
     */
    public List<BufferedImage> renderImages(float dpi, ColorType colorType) {
        return renderer().renderImages(dpi, colorType);
    }

    /**
     * Combines all pages vertically into a single image, centered horizontally.
     */
    public BufferedImage renderCombinedImage(float dpi) {
        return renderer().renderCombinedImage(dpi);
    }

    /**
     * Combines all pages vertically into a single image with the given color type.
     */
    public BufferedImage renderCombinedImage(float dpi, ColorType colorType) {
        return renderer().renderCombinedImage(dpi, colorType);
    }

    /**
     * Renders all pages into a multi-page TIFF file.
     */
    public void renderToMultiPageTiff(Path outputPath, float dpi) throws IOException {
        renderer().renderToMultiPageTiff(outputPath, dpi);
    }

    /**
     * Renders all pages into a multi-page TIFF file with the given color type.
     */
    public void renderToMultiPageTiff(Path outputPath, float dpi, ColorType colorType) throws IOException {
        renderer().renderToMultiPageTiff(outputPath, dpi, colorType);
    }

    /**
     * Renders all pages into multi-page TIFF bytes.
     */
    public byte[] renderToMultiPageTiffBytes(float dpi) throws IOException {
        return renderer().renderToMultiPageTiffBytes(dpi);
    }

    /**
     * Renders all pages into multi-page TIFF bytes with the given color type.
     */
    public byte[] renderToMultiPageTiffBytes(float dpi, ColorType colorType) throws IOException {
        return renderer().renderToMultiPageTiffBytes(dpi, colorType);
    }

    /**
     * Render the page at the given index to a {@link BufferedImage} at 72 DPI.
     */
    public BufferedImage renderImage(int pageIndex) {
        return renderer().renderImage(pageIndex);
    }

    /**
     * Render the page at the given index to a {@link BufferedImage} at the specified DPI.
     */
    public BufferedImage renderImage(int pageIndex, int dpi) {
        return renderer().renderImageWithDPI(pageIndex, dpi);
    }

    /**
     * Render the page at the given index to encoded image bytes.
     */
    public byte[] renderToBytes(int pageIndex, int dpi, ImageFormat format) throws IOException {
        return renderer().renderToBytes(pageIndex, dpi, format);
    }

    /**
     * Render the page at the given index to encoded image bytes using the format name.
     */
    public byte[] renderToBytes(int pageIndex, int dpi, String formatName) throws IOException {
        return renderer().renderToBytes(pageIndex, dpi, formatName);
    }

    /**
     * Render the page at the given index directly to an image file.
     */
    public void renderToFile(int pageIndex, Path outputPath, int dpi) throws IOException {
        renderer().renderToFile(pageIndex, outputPath, dpi);
    }

    /**
     * Render the page at the given index directly to an image file at default 150 DPI.
     */
    public void renderToFile(int pageIndex, Path outputPath) throws IOException {
        renderer().renderToFile(pageIndex, outputPath);
    }

    private static final int DEFAULT_FLATTEN_DPI = Integer.getInteger("jpdfium.flatten.dpi", 150);

    /**
     * Flatten annotations and form fields on all pages into static page content.
     * Shortcut for {@code flatten(FlattenMode.ANNOTATIONS)}.
     */
    public void flatten() {
        flatten(FlattenMode.ANNOTATIONS, DEFAULT_FLATTEN_DPI);
    }

    /**
     * Flatten all pages by rasterizing them as images at the specified resolution in DPI.
     * Shortcut for {@code flatten(FlattenMode.FULL, dpi)}.
     *
     * @param dpi render resolution in DPI
     */
    public void flatten(int dpi) {
        flatten(FlattenMode.FULL, dpi);
    }

    /**
     * Flatten annotations and form fields on a specific page.
     * Shortcut for {@code flattenPage(pageIndex, FlattenMode.ANNOTATIONS)}.
     */
    public void flattenPage(int pageIndex) {
        flattenPage(pageIndex, FlattenMode.ANNOTATIONS, DEFAULT_FLATTEN_DPI);
    }

    /**
     * Flatten a specific page by rasterizing it as an image at the specified resolution in DPI.
     * Shortcut for {@code flattenPage(pageIndex, FlattenMode.FULL, dpi)}.
     *
     * @param pageIndex zero-based page index
     * @param dpi       render resolution in DPI
     */
    public void flattenPage(int pageIndex, int dpi) {
        flattenPage(pageIndex, FlattenMode.FULL, dpi);
    }

    /**
     * Flatten a specific page using the specified mode with default DPI.
     */
    public void flattenPage(int pageIndex, FlattenMode mode) {
        flattenPage(pageIndex, mode, DEFAULT_FLATTEN_DPI);
    }

    /**
     * Flatten a specific page using the specified mode.
     */
    public void flattenPage(int pageIndex, FlattenMode mode, int dpi) {
        ensureOpen();
        if (mode == null) throw new IllegalArgumentException("mode must not be null");
        switch (mode) {
            case ANNOTATIONS -> {
                long pageHandle = JpdfiumLib.pageOpen(handle, pageIndex);
                try {
                    JpdfiumLib.pageFlatten(pageHandle);
                } finally {
                    JpdfiumLib.pageClose(pageHandle);
                }
                markContentModified();
            }
            case FULL -> convertPageToImage(pageIndex, dpi);
        }
    }

    /**
     * Flatten all pages using the specified mode with default DPI.
     *
     * @param mode what to flatten (see {@link FlattenMode})
     * @see #flatten(FlattenMode, int)
     */
    public void flatten(FlattenMode mode) {
        flatten(mode, DEFAULT_FLATTEN_DPI);
    }

    /**
     * Flatten all pages using the specified mode.
     *
     * <ul>
     *   <li>{@link FlattenMode#ANNOTATIONS}: bakes every drawable annotation, including
     *       no-view markup, and form fields into the content stream. Text remains
     *       selectable. Runs {@code jpdfium_doc_flatten_annotations}.</li>
     *   <li>{@link FlattenMode#FULL}: rasterizes each page at the given DPI,
     *       replacing all content with an image. Nothing is selectable. Follows the
     *       on-screen view: screen-only markup is baked, while no-view, hidden and
     *       invisible annotations are left out. Runs {@code
     *       jpdfium_doc_flatten_to_images}.</li>
     * </ul>
     *
     * <p>A whole-document pass holds the process-wide PDFium domain for its whole
     * duration, so other operations wait for it to finish; use
     * {@link #flattenPage(int, int)} for interactive work.
     *
     * @param mode what to flatten (see {@link FlattenMode})
     * @param dpi  render resolution for {@link FlattenMode#FULL} (ignored for other modes)
     */
    public void flatten(FlattenMode mode, int dpi) {
        flatten(mode, dpi, true);
    }

    /**
     * Flatten all pages using the specified mode, DPI, and annotation visibility behavior.
     *
     * @param mode                           what to flatten (see {@link FlattenMode})
     * @param dpi                            render resolution for {@link FlattenMode#FULL} (ignored for other modes)
     * @param includeNonPrintableAnnotations {@code true} for PDFBox behavior (render all visible
     *                                       annotations and form fields); {@code false} for PDFium
     *                                       print behavior ({@code FPDF_PRINTING}, skipping
     *                                       non-printable annotations)
     */
    public void flatten(FlattenMode mode, int dpi, boolean includeNonPrintableAnnotations) {
        ensureOpen();
        if (mode == null) throw new IllegalArgumentException("mode must not be null");
        switch (mode) {
            case ANNOTATIONS -> {
                // Flatten rewrites page content in place and keeps every open page
                // valid, so a partial pass only needs the content flag.
                try {
                    JpdfiumLib.docFlattenAnnotationsDisplay(handle);
                } finally {
                    // A failed pass can still have baked the pages before it.
                    markContentModified();
                }
            }
            case FULL -> {
                if (dpi <= 0) throw new IllegalArgumentException("dpi must be > 0");
                if (securityHandlerRevision() > 0) {
                    throw new JPDFiumException(
                            "full flatten would remove encryption; decrypt the document first");
                }
                // Flatten form widgets and annotations into page content before
                // rasterizing. FPDF_ANNOT alone does not draw widgets; they only
                // reach the bitmap after FPDFPage_Flatten bakes their appearances.
                boolean hadAnnotations = hasAnnotations();
                try {
                    JpdfiumLib.docFlattenAnnotations(handle);
                } finally {
                    if (hadAnnotations) markContentModified();
                }
                int count = pageCount();
                List<byte[]> jpegs = new ArrayList<>(count);
                float[] widths = new float[count];
                float[] heights = new float[count];
                for (int i = 0; i < count; i++) {
                    try (PdfPage p = page(i)) {
                        var sz = p.size();
                        widths[i] = sz.width();
                        heights[i] = sz.height();
                        int renderFlags = includeNonPrintableAnnotations ? 0x01 : (0x01 | 0x800);
                        BufferedImage img =
                                p.renderAtFlags(dpi, renderFlags).toBufferedImage();
                        jpegs.add(encodeJpeg(img, 0.85f));
                    }
                }
                for (int i = 0; i < count; i++) {
                    JpdfiumLib.pageReplaceWithJpeg(handle, i, jpegs.get(i), widths[i], heights[i]);
                }
                JpdfiumLib.docRebuildClean(handle);
                invalidateOpenPages();
                markContentModified();
            }
        }
    }

    void replacePageWithJpeg(int pageIndex, byte[] jpegBytes, float wPt, float hPt) {
        JpdfiumLib.pageReplaceWithJpeg(handle, pageIndex, jpegBytes, wPt, hPt);
    }

    static byte[] encodeJpeg(BufferedImage image, float quality) {
        try {
            BufferedImage rgb = new BufferedImage(
                    image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = rgb.createGraphics();
            try {
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, rgb.getWidth(), rgb.getHeight());
                g.drawImage(image, 0, 0, null);
            } finally {
                g.dispose();
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
            try (ImageOutputStream ios = ImageIO.createImageOutputStream(baos)) {
                writer.setOutput(ios);
                ImageWriteParam param = writer.getDefaultWriteParam();
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(quality);
                writer.write(null, new IIOImage(rgb, null, null), param);
            } finally {
                writer.dispose();
            }
            return baos.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to encode flattened page as JPEG", e);
        }
    }

    /** True when any page still carries an annotation for the bake pass to consume. */
    private boolean hasAnnotations() {
        int pages = pageCount();
        for (int i = 0; i < pages; i++) {
            try (PdfPage open = page(i)) {
                if (PdfAnnotations.count(open.rawHandleForRead()) > 0) return true;
            }
        }
        return false;
    }

    /**
     * Save to a file with bounded memory and transactional publish.
     *
     * <p>PDFium streams via native {@code FPDF_FILEWRITE} to a sibling staging
     * file (no document-sized buffer), then the staging file is atomically
     * moved into place. A failed save leaves the destination untouched.
     */
    public void save(Path path) {
        saveTo(path, SaveOptions.fast());
    }

    /**
     * Save to a file with an explicit output policy (byte budget, optional
     * reopen validation).
     */
    public void saveTo(Path destination) {
        saveTo(destination, SaveOptions.fast());
    }

    /**
     * Save the document to a file with an explicit output policy.
     *
     * @param destination target file, overwritten on success
     * @param options     save policy; null uses {@link SaveOptions#fast()}
     */
    public void saveTo(Path destination, SaveOptions options) {
        ensureOpen();
        if (destination == null) throw new IllegalArgumentException("destination must not be null");
        SaveOptions opts = options == null ? SaveOptions.fast() : options;
        // Staging, reopen validation, and publish all live in docSaveToFile
        // (via OutputTransaction.publish); duplicating the probe here would
        // let the two paths drift.
        JpdfiumLib.docSaveToFile(handle, destination, opts);
    }

    /**
     * Save the document to a {@link WritableByteChannel} with bounded memory.
     *
     * <p>PDFium first spools to an owned temp file (guard held only for the
     * file write), then the temp file is transferred in bounded chunks with
     * the guard released, so a slow channel never stalls unrelated PDFium
     * work. Neither a document-sized native buffer nor a Java {@code byte[]}
     * is ever materialized.
     *
     * @param channel target output channel
     * @throws IOException if an I/O error occurs
     */
    public void save(WritableByteChannel channel) throws IOException {
        saveTo(channel, SaveOptions.fast());
    }

    /**
     * Save the document to a channel with the {@link SaveOptions#fast()} policy
     * (see {@link #saveTo(WritableByteChannel, SaveOptions)}).
     *
     * @param channel target output channel
     * @throws IOException if an I/O error occurs
     */
    public void saveTo(WritableByteChannel channel) throws IOException {
        saveTo(channel, SaveOptions.fast());
    }

    /**
     * Save the document to a channel with an explicit output policy.
     *
     * @param channel target output channel
     * @param options save policy; null uses {@link SaveOptions#fast()}
     * @throws IOException if an I/O error occurs
     */
    public void saveTo(WritableByteChannel channel, SaveOptions options) throws IOException {
        ensureOpen();
        JpdfiumLib.docSaveTo(handle, channel, options == null ? SaveOptions.fast() : options);
    }

    /**
     * Save the document to an {@link OutputStream} (delegates to the bounded
     * channel-spool path).
     *
     * @param out target output stream
     * @throws IOException if an I/O error occurs
     */
    public void save(OutputStream out) throws IOException {
        saveTo(out, SaveOptions.fast());
    }

    /**
     * Save the document to a stream with the {@link SaveOptions#fast()} policy
     * (see {@link #saveTo(OutputStream, SaveOptions)}).
     *
     * @param out target output stream
     * @throws IOException if an I/O error occurs
     */
    public void saveTo(OutputStream out) throws IOException {
        saveTo(out, SaveOptions.fast());
    }

    /**
     * Save the document to a stream with an explicit output policy.
     *
     * @param out     target output stream
     * @param options save policy; null uses {@link SaveOptions#fast()}
     * @throws IOException if an I/O error occurs
     */
    public void saveTo(OutputStream out, SaveOptions options) throws IOException {
        ensureOpen();
        if (out == null) throw new IllegalArgumentException("out must not be null");
        WritableByteChannel channel = Channels.newChannel(out);
        JpdfiumLib.docSaveTo(handle, channel, options == null ? SaveOptions.fast() : options);
    }

    /**
     * Save to an owned temporary file; the caller owns deletion.
     * Useful when the caller needs a file path without choosing one.
     */
    public Path saveToTempFile() {
        ensureOpen();
        return JpdfiumLib.docSaveToTempFile(handle, SaveOptions.fast());
    }

    /**
     * Save to an owned temporary file with an explicit output policy; the caller
     * owns deletion (see {@link #saveToTempFile()}).
     *
     * @param options save policy; null uses {@link SaveOptions#fast()}
     * @return path to the temporary file
     */
    public Path saveToTempFile(SaveOptions options) {
        ensureOpen();
        return JpdfiumLib.docSaveToTempFile(handle, options == null ? SaveOptions.fast() : options);
    }

    /**
     * Serialise the document to a byte array.
     *
     * @return PDF bytes
     */
    public byte[] saveBytes() {
        ensureOpen();
        return JpdfiumLib.docSaveBytes(handle);
    }

    /**
     * Get all five page boxes for the page at the given index without requiring the page to be loaded.
     *
     * @param pageIndex zero-based page index
     * @return {@link PageBoxes} containing MediaBox, CropBox, BleedBox, TrimBox, and ArtBox
     */
    public PageBoxes getPageBoxes(int pageIndex) {
        ensureOpen();
        MethodHandle getBox = EmbedPdfDocumentBindings.EPDF_GetPageBoxByIndex;
        if (getBox != null) {
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment rectBuf = arena.allocate(EmbedPdfTextBindings.FS_RECTF_LAYOUT);
                Rect mediaBox = queryBoxByIndex(getBox, pageIndex, 0, rectBuf)
                        .orElseGet(() -> {
                            try (PdfPage p = page(pageIndex)) {
                                return new Rect(0, 0, p.size().width(), p.size().height());
                            }
                        });
                Optional<Rect> cropBox = queryBoxByIndex(getBox, pageIndex, 1, rectBuf);
                Optional<Rect> bleedBox = queryBoxByIndex(getBox, pageIndex, 2, rectBuf);
                Optional<Rect> trimBox = queryBoxByIndex(getBox, pageIndex, 3, rectBuf);
                Optional<Rect> artBox = queryBoxByIndex(getBox, pageIndex, 4, rectBuf);
                return new PageBoxes(mediaBox, cropBox, bleedBox, trimBox, artBox);
            } catch (Throwable t) {
                // Rethrow JVM-fatal errors (OOM, StackOverflow, etc.) - only native
                // MethodHandle dispatch failures are swallowed to trigger the fallback.
                NativeRuntime.rethrowFatal(t);
            }
        }
        try (PdfPage p = page(pageIndex)) {
            return p.boxes();
        }
    }

    /**
     * Alias for {@link #getPageBoxes(int)}.
     */
    public PageBoxes pageBoxes(int pageIndex) {
        return getPageBoxes(pageIndex);
    }

    private Optional<Rect> queryBoxByIndex(MethodHandle getBox, int pageIndex, int boxType, MemorySegment rectBuf) {
        try {
            int ok = (int) getBox.invokeExact(rawDocSegment, pageIndex, boxType, rectBuf);
            if (ok == 0) return Optional.empty();
            float left = rectBuf.get(ValueLayout.JAVA_FLOAT, EmbedPdfTextBindings.FS_RECTF_LAYOUT.byteOffset(MemoryLayout.PathElement.groupElement("left")));
            float bottom = rectBuf.get(ValueLayout.JAVA_FLOAT, EmbedPdfTextBindings.FS_RECTF_LAYOUT.byteOffset(MemoryLayout.PathElement.groupElement("bottom")));
            float right = rectBuf.get(ValueLayout.JAVA_FLOAT, EmbedPdfTextBindings.FS_RECTF_LAYOUT.byteOffset(MemoryLayout.PathElement.groupElement("right")));
            float top = rectBuf.get(ValueLayout.JAVA_FLOAT, EmbedPdfTextBindings.FS_RECTF_LAYOUT.byteOffset(MemoryLayout.PathElement.groupElement("top")));
            return Optional.of(new Rect(left, bottom, right - left, top - bottom));
        } catch (Throwable t) {
            return Optional.empty();
        }
    }

    /**
     * Get the rotation of the page at the given index without requiring the page to be loaded.
     *
     * @param pageIndex zero-based page index
     * @return page rotation in degrees (0, 90, 180, 270)
     */
    public int getPageRotation(int pageIndex) {
        ensureOpen();
        MethodHandle getRot = EmbedPdfDocumentBindings.EPDF_GetPageRotateByIndex;
        if (getRot != null) {
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment rotSeg = arena.allocate(ValueLayout.JAVA_INT);
                int ok = (int) getRot.invokeExact(rawDocSegment, pageIndex, rotSeg);
                if (ok != 0) {
                    // The native returns /Rotate as written: normalize it and treat
                    // non-multiples of 90 as unusable so the fallback below applies.
                    int rot = ((rotSeg.get(ValueLayout.JAVA_INT, 0) % 360) + 360) % 360;
                    if (rot % 90 == 0) return rot;
                }
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
            }
        }
        try (PdfPage p = page(pageIndex)) {
            int r = (int) PageEditBindings.FPDFPage_GetRotation.invokeExact(p.rawHandleForRead());
            return r * 90;
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return 0;
        }
    }

    /**
     * Get the user unit (/UserUnit) scale factor for the page at the given index without requiring the page to be loaded.
     * Defaults to 1.0 (72 points per inch) per PDF specification.
     *
     * @param pageIndex zero-based page index
     * @return user unit scale factor
     */
    public float getPageUserUnit(int pageIndex) {
        ensureOpen();
        MethodHandle getUnit = EmbedPdfDocumentBindings.EPDF_GetPageUserUnitByIndex;
        if (getUnit != null) {
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment buf = arena.allocate(ValueLayout.JAVA_FLOAT);
                int ok = (int) getUnit.invokeExact(rawDocSegment, pageIndex, buf);
                if (ok != 0) {
                    return buf.get(ValueLayout.JAVA_FLOAT, 0);
                }
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
            }
        }
        return 1.0f;
    }

    /**
     * Alias for {@link #getPageUserUnit(int)}.
     */
    public float pageUserUnit(int pageIndex) {
        return getPageUserUnit(pageIndex);
    }

    /**
     * Crop a specific page in this document to the given rectangle.
     *
     * @param pageIndex 0-based page index
     * @param rect      crop rectangle
     */
    public void cropPage(int pageIndex, Rect rect) {
        ensureOpen();
        if (rect == null) throw new IllegalArgumentException("rect must not be null");
        try (PdfPage p = page(pageIndex)) {
            p.crop(rect);
        }
    }

    /**
     * Crop a specific page in this document to the given dimensions.
     */
    public void cropPage(int pageIndex, float x, float y, float width, float height) {
        cropPage(pageIndex, new Rect(x, y, width, height));
    }

    /**
     * Incremental save: writes only changed objects to a new byte buffer.
     * The document handle remains valid after this call - no reload needed.
     *
     * <p>This is the recommended save mode during annotation-based redaction
     * workflows where the document stays open between mark/commit cycles.
     *
     * @return byte array containing the incrementally-saved PDF
     */
    public byte[] saveBytesIncremental() {
        ensureOpen();
        return JpdfiumLib.docSaveIncremental(handle);
    }

    /**
     * Convert a page to an image-based page, removing all extractable text and vector content.
     * This is the most secure form of redaction: after conversion, no text can be extracted
     * or searched. Equivalent to Stirling-PDF's "Convert PDF to PDF-Image" feature.
     *
     * <p><strong>Warning:</strong> Any open {@link PdfPage} handles for this page index
     * become invalid after this call. Re-open the page if needed.
     *
     * @param pageIndex zero-based page index
     * @param dpi       render resolution (150 = good quality, 300 = high quality)
     */
    public void convertPageToImage(int pageIndex, int dpi) {
        ensureOpen();
        if (dpi <= 0) throw new IllegalArgumentException("dpi must be > 0");
        // Page rasterization has no form environment; bake widget appearances
        // into the page before rasterizing so field values are not dropped.
        // The bake follows the on-screen view, so no-view markup stays out.
        try (PdfPage page = page(pageIndex)) {
            page.flattenForDisplay();
        }
        JpdfiumLib.pageToImage(handle, pageIndex, dpi);
        // The page is replaced by an image, so the document no longer matches
        // the bytes it was opened with.
        invalidateOpenPages();
        markContentModified();
    }

    /**
     * JSON report of the last sanitize stage (qpdf pass) that ran when a
     * redacted document was saved, or empty when none has run.
     *
     * <p>Sanitization is <strong>opt-in</strong> (needs
     * {@link #setSanitizeOnSave(boolean) setSanitizeOnSave(true)} plus redaction);
     * default saves leave metadata and structure untouched.
     */
    public String sanitizeReport() {
        ensureOpen();
        return JpdfiumLib.docSanitizeReport(handle);
    }

    /**
     * Enable or disable the QPDF sanitize pass when saving a redacted document (default: false).
     */
    public void setSanitizeOnSave(boolean enable) {
        ensureOpen();
        JpdfiumLib.docSetSanitizeOnSave(handle, enable);
    }

    /** Set a document information metadata value through the EmbedPDF extension. */
    public void setMetadata(String tag, String value) {
        ensureOpen();
        if (DocBindings.EPDF_SetMetaText == null) {
            throw new JPDFiumException("EPDF_SetMetaText is not available in this PDFium build");
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment tagSeg = arena.allocateFrom(tag);
            MemorySegment valueSeg = FfmHelper.toWideString(arena, value);
            int ok = (int) DocBindings.EPDF_SetMetaText.invokeExact(
                    rawHandle(), tagSeg, valueSeg);
            if (ok == 0) {
                throw new JPDFiumException("EPDF_SetMetaText failed for " + tag);
            }
            markContentModified();
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            throw t instanceof JPDFiumException jpe ? jpe
                    : new JPDFiumException("Failed to set metadata " + tag, t);
        }
    }

    /** Get /Trapped status matching {@link DocBindings} constants. */
    public int getTrapped() {
        ensureOpen();
        if (DocBindings.EPDF_GetMetaTrapped == null) return DocBindings.PDFTRAPPED_NOTSET;
        try {
            return (int) DocBindings.EPDF_GetMetaTrapped.invokeExact(rawHandleForRead());
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            throw new JPDFiumException("Failed to get /Trapped status", t);
        }
    }

    /** Set /Trapped to false. */
    public void setTrappedFalse() {
        ensureOpen();
        if (DocBindings.EPDF_SetMetaTrapped == null) {
            throw new JPDFiumException("EPDF_SetMetaTrapped is not available in this PDFium build");
        }
        try {
            int ok = (int) DocBindings.EPDF_SetMetaTrapped.invokeExact(
                    rawHandle(), DocBindings.PDFTRAPPED_FALSE);
            if (ok == 0) throw new JPDFiumException("EPDF_SetMetaTrapped failed");
            markContentModified();
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            throw t instanceof JPDFiumException jpe ? jpe
                    : new JPDFiumException("Failed to set /Trapped", t);
        }
    }

    /**
     * Returns the raw FPDF_DOCUMENT MemorySegment for direct PDFium FFM calls.
     *
     * <p><strong>Lifetime:</strong> zero-length view owned by this {@code PdfDocument}.
     * Must not outlive {@link #close()}, must stay on the owning thread, and native
     * calls using it must run inside the PdfiumRuntime execution domain
     * (via the {@code *Bindings} or {@code JpdfiumLib} helpers).
     *
     * <p><strong>Outside the execution-domain guarantee:</strong> direct use of
     * this handle bypasses the admission, batching, and lifecycle ordering that
     * {@link PdfiumRuntime} enforces for all
     * built-in operations. It keeps working, but the domain makes no promise
     * about it; prefer the typed API, which is the migration target for scoped
     * advanced access in a future major version.
     *
     * <p><strong>Edit tracking:</strong> JPDFium cannot see what is done through the
     * handle, so taking it marks the document as modified ({@link #isContentModified()}).
     * Compression then no longer returns the open-time bytes of a signed document.
     */
    public MemorySegment rawHandle() {
        ensureOpen();
        markContentModified();
        return rawDocSegment;
    }

    /**
     * {@link #rawHandle()} for library-internal reads that cannot change the document.
     * Unlike {@link #rawHandle()}, taking it does not mark the document as modified.
     *
     * <p>Do not write through the returned handle. Such writes are invisible to
     * {@link #isContentModified()}, and on an encrypted document they cannot be
     * detected by re-serialising either, because PDFium re-encrypts with a fresh key
     * on every save. An edit made that way can therefore be dropped when a signed
     * document is returned unchanged.
     */
    public MemorySegment rawHandleForRead() {
        ensureOpen();
        return rawDocSegment;
    }

    /**
     * Get all document metadata as key->value map.
     */
    public Map<String, String> metadata() {
        return PdfMetadata.of(rawHandleForRead()).all();
    }

    /**
     * Get a specific metadata value by tag (e.g., "Title", "Author", "Creator").
     */
    public Optional<String> metadata(String tag) {
        for (MetadataTag metadataTag : MetadataTag.values()) {
            if (metadataTag.pdfKey().equalsIgnoreCase(tag)) {
                return PdfMetadata.of(rawHandleForRead()).get(metadataTag);
            }
        }
        return Optional.empty();
    }

    /**
     * Get the document's permission flags.
     */
    public long permissions() {
        ensureOpen();
        try {
            if (DocBindings.FPDF_GetDocPermissions != null) {
                return (int) DocBindings.FPDF_GetDocPermissions.invokeExact(rawDocSegment);
            }
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
        }
        return 0L;
    }

    /**
     * Returns the security handler revision, or 0 if the document is not encrypted.
     */
    public int securityHandlerRevision() {
        ensureOpen();
        try {
            if (DocBindings.FPDF_GetSecurityHandlerRevision != null) {
                return (int) DocBindings.FPDF_GetSecurityHandlerRevision.invokeExact(rawDocSegment);
            }
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
        }
        return 0;
    }

    /**
     * Get the document's complete bookmark tree.
     */
    public List<Bookmark> bookmarks() {
        return PdfBookmarks.list(rawHandleForRead());
    }

    /**
     * Find a bookmark by title.
     */
    public Optional<Bookmark> findBookmark(String title) {
        return PdfBookmarks.find(rawHandleForRead(), title);
    }

    /**
     * Get all digital signatures in the document.
     */
    public List<Signature> signatures() {
        return PdfSignatures.list(rawHandleForRead());
    }

    /** Number of digital signatures PDFium finds, without reading their details. */
    public int signatureCount() {
        MemorySegment raw = rawHandleForRead();
        if (raw == null || raw.equals(MemorySegment.NULL)) {
            return 0;
        }
        return PdfSignatures.count(raw);
    }

    /**
     * Verification-oriented details for one signature field: /ByteRange coverage,
     * the revision it seals, DocMDP permission and the signing strings.
     *
     * @param index 0-based signature field index
     */
    public SignatureDetails signatureDetails(int index) {
        ensureOpen();
        return PdfSignatures.details(handle, index);
    }

    /**
     * Digest of the signature's /ByteRange over the document's own bytes.
     *
     * @param index     0-based signature field index
     * @param algorithm 0=SHA1, 1=SHA256, 2=SHA384, 3=SHA512
     */
    public byte[] signatureDigest(int index, int algorithm) {
        ensureOpen();
        return PdfSignatures.digest(handle, index, algorithm);
    }

    /** Number of byte revisions in the loaded document (-1 when indeterminate). */
    public int signatureRevisionCount() {
        ensureOpen();
        return PdfSignatures.revisionCount(handle);
    }

    /**
     * Get all embedded file attachments.
     */
    public List<Attachment> attachments() {
        return PdfAttachments.list(rawHandleForRead());
    }

    /**
     * Add an embedded file attachment.
     *
     * @param name     filename for the attachment
     * @param contents the file data
     * @return true if successful
     */
    public boolean addAttachment(String name, byte[] contents) {
        boolean added = PdfAttachments.add(rawHandleForRead(), name, contents);
        if (added) markContentModified();
        return added;
    }

    /**
     * Delete an embedded file attachment by index.
     *
     * @param index 0-based attachment index
     * @return true if successful
     */
    public boolean deleteAttachment(int index) {
        boolean deleted = PdfAttachments.delete(rawHandleForRead(), index);
        if (deleted) markContentModified();
        return deleted;
    }

    /**
     * Extract specific pages by zero-based indices into a new document.
     */
    public PdfDocument extractPages(Set<Integer> indices) {
        ensureOpen();
        return PdfSplit.extractPages(this, indices);
    }

    /**
     * Extract specific pages by zero-based indices into a new document.
     */
    public PdfDocument extractPages(int... indices) {
        ensureOpen();
        if (indices == null || indices.length == 0) {
            throw new IllegalArgumentException("indices must not be empty");
        }
        Set<Integer> set = new TreeSet<>();
        for (int idx : indices) set.add(idx);
        return PdfSplit.extractPages(this, set);
    }

    /**
     * Extract a contiguous range of pages into a new document.
     */
    public PdfDocument extractPageRange(int fromPage, int toPage) {
        ensureOpen();
        return PdfSplit.extractPageRange(this, fromPage, toPage);
    }

    /**
     * Split this document according to the given strategy.
     */
    public List<PdfDocument> split(PdfSplit.SplitStrategy strategy) {
        ensureOpen();
        return PdfSplit.split(this, strategy);
    }

    /**
     * Split this document every N pages.
     */
    public List<PdfDocument> splitEveryNPages(int pagesPerSplit) {
        ensureOpen();
        return PdfSplit.split(this, PdfSplit.SplitStrategy.everyNPages(pagesPerSplit));
    }

    /**
     * Returns the raw bridge document handle.
     *
     * <p><strong>Internal use only.</strong> This handle is an opaque token understood
     * only by {@link JpdfiumLib} and its companions.
     * External callers bypassing this method bypass all closed-document checks and
     * thread-safety contracts enforced by this class.
     *
     * <p>Like {@link #rawHandle()}, taking it marks the document as modified.
     */
    public long nativeHandle() {
        ensureOpen();
        markContentModified();
        return handle;
    }

    private void ensureOpen() {
        if (closed.get()) throw new IllegalStateException("PdfDocument is already closed");
    }

    /**
     * Close the document and release native state. Idempotent; a document backed
     * by an owned temporary spool file deletes it here.
     */
    @Override
    public void close() {
        // compareAndSet, not check-then-set: a lost race here frees the same
        // native document twice and corrupts the heap.
        if (!closed.compareAndSet(false, true)) return;
        try {
            JpdfiumLib.docClose(handle);
        } finally {
            // PDFium has released its handle on the temp file, so it can go now.
            // A still-locked file (Windows) falls back to delete-on-exit rather
            // than leaving document content behind for an unbounded time.
            Path tmp = ownedTempFile;
            if (tmp != null) {
                ownedTempFile = null;
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException | RuntimeException ignored) {
                    tmp.toFile().deleteOnExit();
                }
            }
        }
    }
}
