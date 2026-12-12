package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.panama.RepairLib;

import stirling.software.jpdfium.exception.JPDFiumException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * PDF repair with a builder-pattern API.
 *
 * <p>
 * Multi-stage cascade pipeline:
 * <ol>
 * <li><b>Pre-repair</b>: Brotli-Flate transcoding (PDF 2.0+ compat)</li>
 * <li><b>Core</b>: PDFium tolerant open - qpdf recovery - startxref fix</li>
 * <li><b>Fallback</b>: PDFio third-opinion XRef repair</li>
 * <li><b>Rust fallback</b> (opt-in): lopdf tolerant XRef rebuild - final cascade
 * stage when all C-based repair strategies fail. Enabled via
 * {@link Builder#useLopdfFallback(boolean)} or included in {@link Builder#all()}.</li>
 * <li><b>Post-repair</b>: ICC profile validation (lcms2), JPEG2000 validation
 * (OpenJPEG)</li>
 * </ol>
 *
 * <h2>Usage</h2>
 *
 * <pre>{@code
 * RepairResult result = PdfRepair.builder()
 *         .input(pdfBytes)
 *         .all()
 *         .build()
 *         .execute();
 *
 * if (result.isUsable()) {
 *     byte[] fixed = result.repairedPdf();
 * }
 *
 * // Inspect only (non-destructive)
 * String diagnostics = PdfRepair.inspect(pdfBytes);
 * }</pre>
 *
 * <p>
 * All underlying libraries are MIT-compatible:
 * qpdf (Apache 2.0), PDFium (BSD), Brotli (MIT), PDFio (Apache 2.0),
 * lcms2 (MIT), OpenJPEG (BSD 2-Clause), lopdf (MIT, Rust).
 */
public final class PdfRepair {

    // Core repair flags - must match jpdfium.h
    private static final int FLAG_FORCE_V14 = 0x0001;
    private static final int FLAG_NORMALIZE_XREF = 0x0002;
    private static final int FLAG_FIX_STARTXREF = 0x0004;

    private final byte[] inputBytes;
    private final int flags;
    private final boolean usePdfioFallback;
    private final boolean useLopdfFallback;
    private final boolean transcodeBrotli;
    private final boolean writeDiagnostics;
    private final boolean sanitize;

    private final boolean validateIcc;
    private final boolean validateJpx;

    private PdfRepair(byte[] inputBytes, int flags,
            boolean usePdfioFallback, boolean useLopdfFallback,
            boolean transcodeBrotli,
            boolean validateIcc, boolean validateJpx,
            boolean writeDiagnostics, boolean sanitize) {
        this.inputBytes = inputBytes;
        this.flags = flags;
        this.usePdfioFallback = usePdfioFallback;
        this.useLopdfFallback = useLopdfFallback;
        this.transcodeBrotli = transcodeBrotli;
        this.validateIcc = validateIcc;
        this.validateJpx = validateJpx;
        this.writeDiagnostics = writeDiagnostics;
        this.sanitize = sanitize;
    }

    public boolean validateIcc() { return validateIcc; }
    public boolean validateJpx() { return validateJpx; }

    /** True when the core qpdf-backed repair stage is available. */
    public static boolean isSupported() {
        return PdfOptimizer.isSupported();
    }

    /** Create a new repair builder. */
    public static Builder builder() {
        return new Builder();
    }

    /** Inspect a PDF for damage without modifying it. */
    public static String inspect(byte[] pdfBytes) {
        return RepairLib.inspect(pdfBytes);
    }

    /**
     * Inspects a PDF file for damage without modifying it; prefer {@link #repairFile(Path, Path, int)}
     * for large files.
     */
    public static String inspect(Path path) throws IOException {
        return inspect(Files.readAllBytes(path));
    }

    /**
     * Repairs a PDF straight to another file without materializing it, falling back to the
     * {@code byte[]} route on natives without the file entry point. Core stage only.
     *
     * <p>Route parity with {@link #execute()}: when the input fits the salvage
     * scan's heap bound and {@link SalvageScan#normalize} would change its
     * bytes, the normalized bytes are staged to a temporary file and the
     * native file entry point repairs those, so fake {@code N G obj} headers
     * in stream data or trailing garbage cannot poison qpdf's xref
     * reconstruction on this route either. Unchanged (valid) inputs keep the
     * flat-heap native file route untouched. Signed inputs are refused
     * ({@link RepairResult.Status#FAILED}, no output written): a full rewrite
     * would silently invalidate the signature, as on every other
     * full-rewrite route.
     */
    public static RepairResult.Status repairFile(Path input, Path output, int flags)
            throws IOException {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(output, "output");
        try {
            if (PdfSignatures.hasEmbeddedSignature(input)) {
                return RepairResult.Status.FAILED;
            }
        } catch (IOException ignored) {
            // Unreadable input: fall through and let the native route decide.
        }
        Path normalizedTemp = null;
        try {
            if (Files.size(input) <= SalvageScan.MAX_NORMALIZE_BYTES) {
                byte[] raw = Files.readAllBytes(input);
                byte[] normalized = SalvageScan.normalize(raw);
                if (normalized != raw) {
                    Path parent = output.toAbsolutePath().getParent();
                    if (parent == null) {
                        parent = input.toAbsolutePath().getParent();
                    }
                    normalizedTemp = Files.createTempFile(parent, ".jpdfium-repair-norm-", ".tmp");
                    Files.write(normalizedTemp, normalized);
                    return RepairLib.repairToFile(normalizedTemp, output, flags);
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Probe failures (racing/unreadable input) fall through to the
            // original file route, preserving its previous behaviour.
        } finally {
            if (normalizedTemp != null) {
                try {
                    Files.deleteIfExists(normalizedTemp);
                } catch (IOException ignored) {
                    // Best effort: the OS temp sweeper removes leftovers.
                }
            }
        }
        return RepairLib.repairToFile(input, output, flags);
    }

    /**
     * QDF repair with PDFium validation and the native repair cascade on
     * failure.
     *
     * @return the first usable result, or {@link RepairResult.Status#FAILED}
     */
    public static RepairResult repairQdf(byte[] input) {
        if (input == null || input.length == 0) {
            return new RepairResult(RepairResult.Status.FAILED, null,
                    "{\"error\":\"empty input\"}");
        }

        if (PdfSignatures.hasEmbeddedSignature(input)) {
            return new RepairResult(RepairResult.Status.FAILED, null,
                    "{\"error\":\"signed input refused: a full rewrite would invalidate its digital signature\"}");
        }

        // Salvage-normalize before qpdf sees the bytes: the QDF route used to
        // hand the untouched input to PdfOptimizer.repair, so qpdf's own
        // xref reconstruction scan was poisoned by fake headers in stream
        // data even when execute() (below) would have de-poisoned them.
        byte[] qdf;
        try {
            qdf = PdfOptimizer.repair(SalvageScan.normalize(input));
        } catch (JPDFiumException refused) {
            // PdfOptimizer's signed guard (its byte scan may catch tokens the
            // pre-check above raced on); this API reports failures as a
            // FAILED result rather than throwing a rewrite refusal.
            return new RepairResult(RepairResult.Status.FAILED, null,
                    "{\"error\":\"signed input refused: a full rewrite would invalidate its digital signature\"}");
        }
        if (qdf != null) {
            try (PdfDocument doc = PdfDocument.open(qdf)) {
                if (doc.pageCount() > 0) {
                    return new RepairResult(RepairResult.Status.FIXED, qdf, inspect(input));
                }
            } catch (Exception _) {
                // QDF output is not openable by PDFium; let the cascade try.
            }
        }
        return builder().input(input).all().build().execute();
    }

    /**
     * Execute the full repair pipeline with configured options.
     *
     * @return result containing the status, repaired bytes, and diagnostics
     */
    public RepairResult execute() {
        // Signed inputs are refused before any stage can rewrite them
        // (Brotli transcoding, qpdf core, or the sanitize re-save all emit
        // whole new bytes, moving the sealed /ByteRange coverage). This
        // matches the full-rewrite guards on the non-repair routes; the
        // repair API reports it as FAILED rather than throwing.
        if (PdfSignatures.hasEmbeddedSignature(inputBytes)) {
            String diag = "{\"error\":\"signed input refused: a full rewrite would invalidate its digital signature\"}";
            return new RepairResult(RepairResult.Status.FAILED, null,
                    writeDiagnostics ? diag : null);
        }

        byte[] current = inputBytes;

        // Pre-repair: Brotli-Flate transcoding
        if (transcodeBrotli) {
            byte[] transcoded = RepairLib.brotliToFlate(current);
            if (transcoded != null) {
                current = transcoded;
            }
        }

        // Salvage pre-pass: drop garbage tails/prefixes and, when the xref tail is bogus
        // or its entries disagree with a token scan of the objects actually present,
        // append a rebuilt xref - so qpdf's own reconstruction scan cannot be poisoned
        // by fake "N G obj" headers inside stream data or trailing garbage. The
        // untouched bytes remain the fallback when the salvaged core repair fails.
        RepairResult coreResult;
        byte[] salvaged = SalvageScan.normalize(current);
        if (salvaged != current) {
            RepairResult salvagedResult = RepairLib.repair(salvaged, flags);
            if (salvagedResult.isUsable()) {
                coreResult = salvagedResult;
            } else if (SalvageScan.trailerNamesEncrypt(salvaged)
                    && !SalvageScan.trailerNamesEncrypt(current)) {
                // Normalization recovered the /Encrypt reference the
                // original's trailer lost (truncated tail): qpdf now fails
                // the password check it cannot pass, correctly. Falling back
                // to the original bytes would let qpdf reconstruct the xref
                // without naming the encryption dictionary and "repair"
                // still-encrypted strings as plain garble, so keep the
                // salvaged failure and let the (password-less) fallbacks
                // below fail closed as well.
                coreResult = salvagedResult;
            } else {
                coreResult = RepairLib.repair(current, flags);
            }
        } else {
            coreResult = RepairLib.repair(current, flags);
        }

        // Fallback stages get the normalized bytes when normalization changed
        // anything: they are tolerant rebuilders, and a rebuilt xref with
        // garbage tails/prefixes removed is strictly better formed input
        // than the poisoned original the core already failed on.
        byte[] fallbackInput = salvaged != current ? salvaged : current;

        if (usePdfioFallback && !coreResult.isUsable()) {
            RepairResult pdfioResult = RepairLib.pdfioRepair(fallbackInput);
            if (pdfioResult.isUsable()) {
                coreResult = pdfioResult;
            }
        }

        // Final fallback: Rust/lopdf tolerant XRef rebuild.
        // Only attempted when all C-based strategies have failed and the option is enabled.
        if (useLopdfFallback && !coreResult.isUsable()) {
            RepairResult rustResult = RepairLib.rustRepair(fallbackInput);
            if (rustResult.isUsable()) {
                coreResult = rustResult;
            }
        }

        if (sanitize && coreResult.isUsable()) {
            byte[] repairedBytes = coreResult.repairedPdf();
            if (repairedBytes != null) {
                try (PdfDocument doc = PdfDocument.open(repairedBytes)) {
                    PdfSecurity.sanitize(doc);
                    repairedBytes = doc.saveBytes();
                    coreResult = new RepairResult(coreResult.status(), repairedBytes,
                            coreResult.diagnosticJson());
                } catch (Exception _) {
                    // Sanitization failed on damaged structure; retain core result
                }
            }
        }

        if (!writeDiagnostics) {
            return new RepairResult(coreResult.status(), coreResult.repairedPdf(), null);
        }

        return coreResult;
    }

    /**
     * Builder for configuring PDF repair pipeline options.
     */
    public static final class Builder {
        private byte[] inputBytes;
        private boolean doForceVersion14;
        private boolean doNormalizeXref;
        private boolean doFixStartxref;
        private boolean doUsePdfioFallback;
        private boolean doUseLopdfFallback;
        private boolean doTranscodeBrotli;
        private boolean doValidateIcc;
        private boolean doValidateJpx;
        private boolean doWriteDiagnostics = true;
        private boolean doSanitize;

        private Builder() {
        }

        /** Set the input PDF bytes. */
        public Builder input(byte[] pdfBytes) {
            this.inputBytes = pdfBytes;
            return this;
        }

        /**
         * Set the input PDF file; read into the heap, or use {@link PdfRepair#repairFile} for a
         * flat-heap file-to-file repair.
         */
        public Builder input(Path path) throws IOException {
            this.inputBytes = Files.readAllBytes(path);
            return this;
        }

        /** Force output PDF version to 1.4. */
        public Builder forceVersion14(boolean enable) {
            this.doForceVersion14 = enable;
            return this;
        }

        /** Normalize xref format (force classic xref table). */
        public Builder normalizeXref(boolean enable) {
            this.doNormalizeXref = enable;
            return this;
        }

        /** Enable startxref offset brute-force correction. */
        public Builder fixStartxref(boolean enable) {
            this.doFixStartxref = enable;
            return this;
        }

        /** Enable PDFio third-opinion fallback (opt-in, requires libpdfio). */
        public Builder usePdfioFallback(boolean enable) {
            this.doUsePdfioFallback = enable;
            return this;
        }

        /**
         * Enable lopdf (Rust) XRef rebuild as a final fallback (opt-in).
         *
         * <p>Tried only after both the core qpdf pipeline and the PDFio fallback have
         * failed. lopdf's tolerant parser can often recover PDFs with corrupted XRef
         * tables that qpdf and PDFio cannot parse at all.
         *
         * <p>Included automatically by {@link #all()}.  If the Rust library is not
         * compiled in, this option is silently ignored (no error is thrown).
         *
         * @param enable {@code true} to enable (default {@code false})
         */
        public Builder useLopdfFallback(boolean enable) {
            this.doUseLopdfFallback = enable;
            return this;
        }

        /** Enable Brotli-Flate pre-repair transcoding (opt-in, requires libbrotli). */
        public Builder transcodeBrotli(boolean enable) {
            this.doTranscodeBrotli = enable;
            return this;
        }

        /** Enable ICC profile validation post-pass (opt-in, requires liblcms2). */
        public Builder validateIcc(boolean enable) {
            this.doValidateIcc = enable;
            return this;
        }

        /**
         * Enable JPEG2000 stream validation post-pass (opt-in, requires libopenjp2).
         */
        public Builder validateJpx(boolean enable) {
            this.doValidateJpx = enable;
            return this;
        }

        /** Include diagnostic JSON in the result (default: true). Set to false to skip diagnostics. */
        public Builder writeDiagnostics(boolean enable) {
            this.doWriteDiagnostics = enable;
            return this;
        }

        /**
         * Enable post-repair security sanitization: removes JavaScript,
         * embedded files, and action annotations from the repaired PDF.
         */
        public Builder sanitize(boolean enable) {
            this.doSanitize = enable;
            return this;
        }

        /** Enable all core + Phase 2 repair strategies (including Rust lopdf + sanitize). */
        public Builder all() {
            this.doForceVersion14 = true;
            this.doNormalizeXref = true;
            this.doFixStartxref = true;
            this.doUsePdfioFallback = true;
            this.doUseLopdfFallback = true;
            this.doTranscodeBrotli = true;
            this.doValidateIcc = true;
            this.doValidateJpx = true;
            this.doSanitize = true;
            return this;
        }

        /**
         * Build the repair instance. Call {@link PdfRepair#execute()} to run.
         *
         * @throws IllegalStateException if no input was provided
         */
        public PdfRepair build() {
            if (inputBytes == null || inputBytes.length == 0) {
                throw new IllegalStateException("Input PDF bytes must be provided via .input()");
            }

            int flags = 0;
            if (doForceVersion14)
                flags |= FLAG_FORCE_V14;
            if (doNormalizeXref)
                flags |= FLAG_NORMALIZE_XREF;
            if (doFixStartxref)
                flags |= FLAG_FIX_STARTXREF;

            return new PdfRepair(inputBytes, flags,
                    doUsePdfioFallback, doUseLopdfFallback, doTranscodeBrotli,
                    doValidateIcc, doValidateJpx, doWriteDiagnostics, doSanitize);
        }
    }
}
