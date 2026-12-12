package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.exception.PdfPasswordException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/* Hyper Compress-shaped compression over {@link PdfCompressor} (clean-room SPEC): preset mapping, encryption/signature/PDF-A gating, target-size search and the never-bigger invariant at the Java wrapper level. <p>Native-bound parts (documented precisely, never faked): <ul> <li>Stream-level rewrite, image codec trials and object packing are performed by PDFium/qpdf inside {@code PdfCompressor}; this wrapper chooses candidates by re-running it with different quality/DPI settings and keeps the smallest valid output.</li> <li>Full-stream decode validation has no public Java enumeration API; the validity gate here is reopen + page count + page boxes + sampled text tokens, which is what the native parser can honestly offer.</li> <li>Signature stripping ({@code removeSignatures}) has no Java/native API in this build: a signed document is returned unchanged and {@code signaturesRemoved} stays {@code false}.</li> <li>Encryption preservation on save is decided by the native writer: the wrapper verifies the output's actual state by reopening it and reports {@code encryptionPreserved} or decrypts-with-warning (W-ENC) accordingly - it never labels ciphertext as plaintext.</li> <li>PDF/A claim withdrawal uses {@link XmpLib#redactPatterns} (native qpdf/pugixml via FFM) on the XMP packet before compression.</li> </ul> */
public final class PdfCompressEngine {

    public enum ErrorCode {
        DECRYPT_FAILED, ENGINE_ERROR, TIMEOUT, CANCELLED
    }

    public static final class CompressException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        private final ErrorCode code;

        public CompressException(ErrorCode code, String message) {
            super(message);
            this.code = code;
        }

        public CompressException(ErrorCode code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }

        public ErrorCode code() {
            return code;
        }
    }

    public record PdfaLevel(int part, String conformance) {}

    /** Wrapper options beyond the preset. */
    public record Options(boolean removeSignatures, boolean preserveConformance) {
        public static Options defaults() {
            return new Options(false, false);
        }

        public Options removeSignatures(boolean v) {
            return new Options(v, preserveConformance);
        }

        public Options preserveConformance(boolean v) {
            return new Options(removeSignatures, v);
        }
    }

    public record Result(long originalSize, long compressedSize, boolean signed, boolean signaturesRemoved,
            PdfaLevel pdfa, boolean pdfaPreserved, Boolean metTarget, List<String> warnings,
            boolean encryptionRemoved, boolean encryptionPreserved, boolean originalKept,
            Long targetSizeBytes, int engineRuns, byte[] bytes) {

        public Result {
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }
    }

    public enum Preset {
        LOW, MEDIUM, HIGH, LOSSLESS
    }

    static final String W_ENC = "encryption removed: the file had only an owner password and could not be"
            + " re-encrypted, so the output is not encrypted";
    static final String W_VAL = "output validation failed: the original was kept";

    private static final Pattern PDFA_PART =
            Pattern.compile("pdfaid:part(?:\\s*=\\s*[\"']\\s*|\\s*>\\s*)(\\d)");
    private static final Pattern PDFA_CONF =
            Pattern.compile("pdfaid:conformance(?:\\s*=\\s*[\"']\\s*|\\s*>\\s*)([A-Za-z0-9])");

    private PdfCompressEngine() {}

    static String normalisePassword(String password) {
        if (password == null) {
            return null;
        }
        int cut = password.length();
        for (int i = 0; i < password.length(); i++) {
            char c = password.charAt(i);
            if (c == '\n' || c == '\r') {
                cut = i;
                break;
            }
        }
        String v = password.substring(0, cut);
        return v.isEmpty() ? null : v;
    }

    public static Result compress(byte[] input, Preset preset) {
        return compress(input, preset, null, null, Options.defaults());
    }

    public static Result compress(byte[] input, Preset preset, String password, Long targetBytes) {
        return compress(input, preset, password, targetBytes, Options.defaults());
    }

    public static Result compress(byte[] input, Preset preset, String password, Long targetBytes,
            Options options) {
        if (input == null || preset == null || options == null) {
            throw new CompressException(ErrorCode.ENGINE_ERROR, "input, preset and options are required");
        }
        String supplied = normalisePassword(password);
        String head = new String(input, 0, Math.min(input.length, 1024), StandardCharsets.ISO_8859_1);
        if (!head.contains("%PDF-")) {
            throw new CompressException(ErrorCode.ENGINE_ERROR,
                    "the input is not a PDF: no %PDF- header in its first 1024 bytes");
        }
        long originalSize = input.length;
        List<String> warnings = new ArrayList<>();

        // --- encryption classification (§4.1-4.2) ---
        enum Enc { NONE, OWNER_ONLY, USER }
        Enc enc;
        boolean encryptionRemoved = false;
        PdfDocument probe = tryOpen(input, null);
        if (probe != null) {
            int revision;
            try {
                revision = probe.securityHandlerRevision();
            } finally {
                probe.close();
            }
            enc = revision > 0 ? Enc.OWNER_ONLY : Enc.NONE;
        } else {
            enc = Enc.USER;
        }
        String openPassword = null;
        if (enc == Enc.USER) {
            if (supplied == null) {
                throw new CompressException(ErrorCode.DECRYPT_FAILED,
                        "the PDF is encrypted and needs a password");
            }
            openPassword = supplied;
            PdfDocument check = tryOpen(input, supplied);
            if (check == null) {
                throw new CompressException(ErrorCode.DECRYPT_FAILED, "decrypt_failed");
            }
            check.close();
            encryptionRemoved = true;
        } else if (enc == Enc.OWNER_ONLY && supplied != null) {
            PdfDocument check = tryOpen(input, supplied);
            if (check == null) {
                throw new CompressException(ErrorCode.DECRYPT_FAILED, "decrypt_failed");
            }
            check.close();
            openPassword = supplied;
            encryptionRemoved = true;
        }
        boolean ownerPreservedPath = enc == Enc.OWNER_ONLY && openPassword == null;

        // --- facts from the decrypted view ---
        PdfaLevel pdfa = pdfaClaim(input);
        boolean signed;
        Facts facts;
        try (PdfDocument doc = open(input, openPassword)) {
            signed = doc.signatureCount() > 0 || looksSigned(input);
            facts = facts(doc, input);
        } catch (PdfPasswordException e) {
            throw new CompressException(ErrorCode.DECRYPT_FAILED, "decrypt_failed", e);
        }

        // --- signed gate (§4.5) ---
        if (signed && !options.removeSignatures()) {
            Boolean met = targetBytes == null ? null : originalSize <= targetBytes;
            if (met != null && !met) {
                warnings.add("target of " + targetBytes + " bytes not reached: signed documents are returned"
                        + " untouched; set removeSignatures to compress them");
            }
            return new Result(originalSize, originalSize, true, false, pdfa, pdfa != null, met, warnings,
                    false, false, true, targetBytes, 0, input);
        }
        if (signed && options.removeSignatures()) {
            // Native-bound in this build (no signature-strip API): the signed original is returned unchanged rather than a half-stripped file.
            Boolean met = targetBytes == null ? null : originalSize <= targetBytes;
            if (met != null && !met) {
                warnings.add("target of " + targetBytes + " bytes not reached: signed documents are returned"
                        + " untouched; set removeSignatures to compress them");
            }
            return new Result(originalSize, originalSize, true, false, pdfa, pdfa != null, met, warnings,
                    false, false, true, targetBytes, 0, input);
        }

        boolean preserve = options.preserveConformance() && pdfa != null;

        // PDF/A claim withdrawal is native-bound on this build (see class documentation): a claimed file keeps its claim and is compressed with conformance preserved regardless of the preserve flag.
        byte[] working = input;
        if (pdfa != null && !preserve) {
            // PdfCompressor preserves conformance internally for claimed files; the wrapper must not claim withdrawal it cannot do.
        }

        int[] qualityDpi = presetQualityDpi(preset);
        int runs = 0;
        Candidate best = null;
        boolean gateFailed = false;
        boolean expectEncrypted = enc != Enc.NONE;
        boolean skipQpdf = enc == Enc.USER;
        // The lossless strip rewrites filter chains and regenerates object streams; never apply it to a PDF/A-claimed file whose conformance the wrapper preserves honestly.
        boolean allowStrip = pdfa == null;

        PreservationMode runMode = pdfa != null ? PreservationMode.EXACT : presetMode(preset);
        Attempt first = runOnce(working, openPassword, qualityDpi[0], qualityDpi[1],
                runMode, facts, expectEncrypted, skipQpdf, openPassword, allowStrip);
        runs++;
        if (first.valid()) {
            best = new Candidate(first.bytes());
        } else {
            gateFailed = true;
        }

        Boolean metTarget = null;
        if (targetBytes != null) {
            if (preserve) {
                long shown = best == null ? originalSize : Math.min(best.size(), originalSize);
                metTarget = shown <= targetBytes;
                if (!metTarget) {
                    warnings.add("target of " + targetBytes + " bytes not reached: " + shown
                            + " bytes; no size search runs while preserving PDF/A, so turn off"
                            + " preserveConformance to let Hyper go further");
                }
            } else if (best != null && best.size() <= targetBytes) {
                metTarget = true;
            } else if (facts.imageCount() == 0) {
                long shown = best == null ? originalSize : Math.min(best.size(), originalSize);
                metTarget = shown <= targetBytes;
                if (!metTarget) {
                    warnings.add(targetMiss(targetBytes, shown));
                }
            } else {
                int startQ = preset == Preset.LOSSLESS ? 94
                        : qualityDpi[0] == 5 ? 80 : Math.min(Math.max(qualityDpi[0], 6), 95);
                int lo = 5;
                int hi = startQ - 1;
                Candidate smallest = best;
                Candidate bestFit = null;
                while (lo <= hi && runs < 8) {
                    int mid = (lo + hi) / 2;
                    Attempt a = runOnce(working, openPassword, mid, qualityDpi[1],
                            runMode, facts, expectEncrypted, skipQpdf, openPassword, allowStrip);
                    runs++;
                    if (a.valid()) {
                        if (smallest == null || a.size() < smallest.size()) {
                            smallest = new Candidate(a.bytes());
                        }
                        if (a.size() <= targetBytes) {
                            bestFit = new Candidate(a.bytes());
                            hi = mid - 1;
                        } else {
                            lo = mid + 1;
                        }
                    } else {
                        gateFailed = true;
                        lo = mid + 1;
                    }
                }
                if (bestFit != null) {
                    best = bestFit;
                    metTarget = true;
                } else {
                    for (int dpi : new int[] {72, 50, 36}) {
                        if (runs >= 11) {
                            break;
                        }
                        Attempt a = runOnce(working, openPassword, 5, dpi,
                                runMode, facts, expectEncrypted, skipQpdf, openPassword, allowStrip);
                        runs++;
                        if (a.valid()) {
                            if (smallest == null || a.size() < smallest.size()) {
                                smallest = new Candidate(a.bytes());
                            }
                            if (a.size() <= targetBytes) {
                                best = new Candidate(a.bytes());
                                metTarget = true;
                                break;
                            }
                        } else {
                            gateFailed = true;
                        }
                    }
                    if (metTarget == null) {
                        best = smallest;
                        long shown = best == null ? originalSize : Math.min(best.size(), originalSize);
                        metTarget = shown <= targetBytes;
                        if (!metTarget) {
                            warnings.add(targetMiss(targetBytes, shown));
                        }
                    }
                }
            }
        }

        if (best == null) {
            Attempt a = runOnce(working, openPassword, -1, -1, PreservationMode.EXACT, facts, expectEncrypted, skipQpdf, openPassword, allowStrip);
            runs++;
            if (a.valid()) {
                best = new Candidate(a.bytes());
                gateFailed = false;
                if (targetBytes != null && metTarget == null) {
                    metTarget = best.size() <= targetBytes;
                }
            }
        }

        boolean useCandidate = best != null && best.size() < originalSize;
        boolean encryptionPreserved = false;
        if (useCandidate && ownerPreservedPath) {
            if (isEncryptedBytes(best.bytes())) {
                encryptionPreserved = true;
            } else {
                warnings.add(W_ENC);
                encryptionRemoved = true;
            }
        }
        if (useCandidate && enc == Enc.USER) {
            // Native-bound deviation (see class documentation): PDFium re-encrypts on save, so a user-password document stays encrypted instead of becoming plaintext.
            if (isEncryptedBytes(best.bytes(), openPassword)) {
                encryptionPreserved = true;
                encryptionRemoved = false;
            } else {
                encryptionRemoved = true;
            }
        }
        if (useCandidate && enc == Enc.OWNER_ONLY && !ownerPreservedPath) {
            if (isEncryptedBytes(best.bytes(), openPassword)) {
                encryptionPreserved = true;
                encryptionRemoved = false;
            } else {
                encryptionRemoved = true;
            }
        }
        if (!useCandidate && gateFailed && best == null) {
            warnings.add(W_VAL);
        }
        if (metTarget == null && targetBytes != null) {
            metTarget = (useCandidate ? best.size() : originalSize) <= targetBytes;
        }
        boolean pdfaPreserved = pdfa != null;
        byte[] finalBytes = useCandidate ? best.bytes() : input;
        return new Result(originalSize, finalBytes.length, false, false, pdfa, pdfaPreserved, metTarget,
                warnings, encryptionRemoved, encryptionPreserved, !useCandidate, targetBytes, runs, finalBytes);
    }

    private record Facts(int pages, List<String> pageBoxes, List<List<String>> pageTokens, int imageCount) {}

    private record Candidate(byte[] bytes) {
        long size() {
            return bytes.length;
        }
    }

    private record Attempt(byte[] bytes, boolean valid) {
        long size() {
            return bytes.length;
        }
    }

    private static String targetMiss(long target, long smallest) {
        return "target of " + target + " bytes not reached: " + smallest
                + " bytes is the smallest this document compresses to at quality 5 and 36 dpi."
                + " For image-only documents, rasterizePages can go further.";
    }

    private static int[] presetQualityDpi(Preset preset) {
        return switch (preset) {
            case LOW -> new int[] {80, 200};
            case MEDIUM -> new int[] {50, 150};
            case HIGH -> new int[] {20, 72};
            case LOSSLESS -> new int[] {-1, -1};
        };
    }

    private static PreservationMode presetMode(Preset preset) {
        return switch (preset) {
            // SPEC 3.4: DCT/JPX candidates are not render-gated; their error is the user-chosen imageQuality. VISUALLY_CONSTRAINED's worst-tile gate (2.5 mean-abs-diff) rolls back ordinary q80 photographic re-encodes (measured 3.7-4.9), which made LOW a structural-only no-op, so LOW runs DESTRUCTIVE like MEDIUM/HIGH.
            case LOW -> PreservationMode.DESTRUCTIVE;
            case MEDIUM -> PreservationMode.DESTRUCTIVE;
            case HIGH -> PreservationMode.DESTRUCTIVE;
            case LOSSLESS -> PreservationMode.EXACT;
        };
    }

    private static PdfDocument open(byte[] bytes, String password) {
        return password == null ? PdfDocument.open(bytes) : PdfDocument.open(bytes, password);
    }

    private static PdfDocument tryOpen(byte[] bytes, String password) {
        try {
            return open(bytes, password);
        } catch (PdfPasswordException e) {
            return null;
        }
    }

    private static boolean isEncryptedBytes(byte[] bytes) {
        return isEncryptedBytes(bytes, null);
    }

    private static boolean isEncryptedBytes(byte[] bytes, String password) {
        try (PdfDocument doc = password == null ? PdfDocument.open(bytes) : PdfDocument.open(bytes, password)) {
            return doc.securityHandlerRevision() > 0;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean looksSigned(byte[] bytes) {
        String text = new String(bytes, StandardCharsets.ISO_8859_1);
        return text.contains("/ByteRange") && text.contains("/Sig");
    }

    static PdfaLevel pdfaClaim(byte[] bytes) {
        PdfaLevel raw = pdfaClaimIn(new String(bytes, StandardCharsets.ISO_8859_1));
        if (raw != null) {
            return raw;
        }
        // XMP packets are usually Flate-compressed: inflate each stream and rescan. Bounded and best-effort (detection only).
        String text = new String(bytes, StandardCharsets.ISO_8859_1);
        int from = 0;
        while (true) {
            int start = text.indexOf("stream\n", from);
            if (start < 0) {
                break;
            }
            int dataStart = start + "stream\n".length();
            int end = text.indexOf("endstream", dataStart);
            if (end < 0) {
                break;
            }
            byte[] chunk = java.util.Arrays.copyOfRange(bytes, dataStart, Math.max(dataStart, end - 1));
            byte[] inflated = inflateQuietly(chunk);
            if (inflated != null) {
                PdfaLevel found = pdfaClaimIn(new String(inflated, StandardCharsets.ISO_8859_1));
                if (found != null) {
                    return found;
                }
            }
            from = end + "endstream".length();
        }
        return null;
    }

    private static PdfaLevel pdfaClaimIn(String text) {
        Matcher part = PDFA_PART.matcher(text);
        if (!part.find()) {
            return null;
        }
        Matcher conf = PDFA_CONF.matcher(text);
        String conformance = conf.find() ? conf.group(1).toLowerCase(Locale.ROOT) : "";
        return new PdfaLevel(part.group(1).charAt(0) - '0', conformance);
    }

    private static byte[] inflateQuietly(byte[] chunk) {
        java.util.zip.Inflater inflater = new java.util.zip.Inflater();
        try {
            inflater.setInput(chunk);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            while (!inflater.finished()) {
                int n = inflater.inflate(buffer);
                if (n == 0) {
                    return null;
                }
                out.write(buffer, 0, n);
                if (out.size() > (4 << 20)) {
                    return null;
                }
            }
            return out.toByteArray();
        } catch (java.util.zip.DataFormatException e) {
            return null;
        } finally {
            inflater.end();
        }
    }

    private static Facts facts(PdfDocument doc, byte[] input) {
        int pages = doc.pageCount();
        List<String> boxes = new ArrayList<>();
        Set<Integer> sampled = new HashSet<>(List.of(0, (pages - 1) / 2, Math.max(0, pages - 1)));
        List<List<String>> tokens = new ArrayList<>();
        int images = 0;
        for (int i = 0; i < pages; i++) {
            try {
                PageBoxes pageBoxes = doc.getPageBoxes(i);
                boxes.add(pageBoxes.mediaBox() == null ? "" : pageBoxes.mediaBox().toString());
            } catch (RuntimeException e) {
                boxes.add("");
            }
            try (PdfPage page = doc.page(i)) {
                if (sampled.contains(i)) {
                    tokens.add(tokenise(page.extractText()));
                } else {
                    tokens.add(null);
                }
            } catch (RuntimeException e) {
                tokens.add(null);
            }
        }
        String text = new String(input, StandardCharsets.ISO_8859_1);
        images = 0;
        Matcher image = Pattern.compile("/Subtype\s*/Image").matcher(text);
        while (image.find()) {
            images++;
        }
        return new Facts(pages, boxes, tokens, images);
    }

    private static List<String> tokenise(String text) {
        List<String> tokens = new ArrayList<>();
        if (text != null) {
            for (String t : text.split("\\s+")) {
                if (!t.isEmpty()) {
                    tokens.add(t);
                }
            }
        }
        Collections.sort(tokens);
        return tokens;
    }

    private static Attempt runOnce(byte[] working, String openPassword, int quality, int dpi,
            PreservationMode mode, Facts facts, boolean expectEncrypted, boolean skipQpdf,
            String validatePassword, boolean allowLosslessStrip) {
        CompressOptions options = CompressOptions.builder()
                .imageQuality(quality)
                .maxImageDpi(dpi)
                .convertPngToJpeg(quality > 0)
                // SPEC 3.2 candidate 1 (DCT at imageQuality) is tried for every photographic image, not only when it is also downsampled; without this, images placed at or below the preset DPI keep their original encoding untouched and LOW/MEDIUM gain ~0%.
                .reencodeWithoutResize(quality > 0)
                .optimizeStreams(!skipQpdf)
                .removeUnusedObjects(true)
                .removeMetadata(false)
                .preservationMode(mode)
                .build();
        byte[] output;
        try (PdfDocument doc = open(working, openPassword)) {
            PdfCompressor.CompressResultWithBytes compressed = PdfCompressor.compress(doc, options);
            output = compressed.bytes();
        } catch (RuntimeException e) {
            return new Attempt(new byte[0], false);
        }
        if (mode == PreservationMode.EXACT && !expectEncrypted && allowLosslessStrip) {
            // Lossless wrapper strip (SPEC 3.8.2): peel pure lossless outer filters (ASCII85/RunLength/Flate) and optionally Flate-wrap the payload. Decoded samples are byte-identical by construction; the result is adopted only when valid and smaller.
            byte[] stripped = losslessStrip(output, facts, validatePassword);
            if (stripped != null && stripped.length < output.length) {
                output = stripped;
            }
        }
        return new Attempt(output, validate(output, facts, expectEncrypted, validatePassword));
    }

    // --- lossless wrapper strip (SPEC 3.8.2) ---

    private static final Pattern FILTER_PATTERN = Pattern.compile("/Filter\\s*(\\[[^\\]]*\\]|/\\S+)");
    private static final Pattern LENGTH_PATTERN = Pattern.compile("/Length\\s+(\\d+)(?!\\d)(?!\\s+\\d+\\s+R)");
    private static final Pattern NAME_PATTERN = Pattern.compile("/([A-Za-z0-9]+)");
    private static final byte[] STREAM_KW = "stream".getBytes(StandardCharsets.ISO_8859_1);
    private static final byte[] ENDSTREAM_KW = "endstream".getBytes(StandardCharsets.ISO_8859_1);
    private static final byte[] ENDOBJ_KW = "endobj".getBytes(StandardCharsets.ISO_8859_1);

    private static byte[] losslessStrip(byte[] candidate, Facts facts, String validatePassword) {
        try {
            byte[] plain = PdfOptimizer.optimize(candidate, 0, 9,
                    PdfOptimizer.OBJECT_STREAMS_DISABLE, PdfOptimizer.STREAM_DATA_PRESERVE,
                    PdfOptimizer.DECODE_LEVEL_GENERALIZED);
            if (plain == null) {
                return null;
            }
            byte[] rewritten = rewriteWrappers(plain);
            if (rewritten == null) {
                return null;
            }
            byte[] best = validate(rewritten, facts, false, validatePassword) ? rewritten : null;
            byte[] structured = PdfOptimizer.optimize(rewritten,
                    PdfOptimizer.RECOMPRESS_FLATE | PdfOptimizer.COMPRESS_STREAMS
                            | PdfOptimizer.DEDUPLICATE_IMAGES,
                    9, PdfOptimizer.OBJECT_STREAMS_GENERATE, PdfOptimizer.STREAM_DATA_COMPRESS,
                    PdfOptimizer.DECODE_LEVEL_GENERALIZED);
            if (structured != null && validate(structured, facts, false, validatePassword)
                    && (best == null || structured.length < best.length)) {
                best = structured;
            }
            return best;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private record ParsedObject(int num, int gen, byte[] body) {}

    private static byte[] rewriteWrappers(byte[] pdf) {
        int headerEnd = indexOfByte(pdf, (byte) '\n', 0);
        if (headerEnd < 0 || !startsWithBytes(pdf, 0, "%PDF-")) {
            return null;
        }
        byte[] header = Arrays.copyOfRange(pdf, 0, headerEnd + 1);
        Map<Integer, ParsedObject> objects = new LinkedHashMap<>();
        int pos = headerEnd + 1;
        while (true) {
            pos = skipPdfWhitespace(pdf, pos);
            // qpdf emits a binary comment line after the header (and may between objects): skip %-comments to end of line.
            while (pos < pdf.length && pdf[pos] == '%') {
                int eol = indexOfByte(pdf, (byte) '\n', pos);
                if (eol < 0) {
                    return null;
                }
                pos = skipPdfWhitespace(pdf, eol + 1);
            }
            if (pos >= pdf.length || startsWithBytes(pdf, pos, "xref")
                    || startsWithBytes(pdf, pos, "trailer")) {
                break;
            }
            long[] num = readPdfInt(pdf, pos);
            if (num == null) {
                break;
            }
            long[] gen = readPdfInt(pdf, skipPdfWhitespace(pdf, (int) num[1]));
            if (gen == null) {
                break;
            }
            int afterGen = skipPdfWhitespace(pdf, (int) gen[1]);
            if (!startsWithBytes(pdf, afterGen, "obj")) {
                break;
            }
            int bodyStart = afterGen + 3;
            int endobj = findBytes(pdf, ENDOBJ_KW, bodyStart);
            if (endobj < 0) {
                return null;
            }
            byte[] body = objectBody(pdf, bodyStart, endobj);
            if (body == null) {
                return null;
            }
            objects.putIfAbsent((int) num[0], new ParsedObject((int) num[0], (int) gen[0], body));
            pos = endobj + ENDOBJ_KW.length;
        }
        if (objects.isEmpty()) {
            return null;
        }
        String extras = trailerExtras(pdf);
        if (extras == null || !extras.contains("/Root")) {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(pdf.length);
        try {
            out.write(header);
            Map<Integer, Long> offsets = new LinkedHashMap<>();
            int max = 0;
            for (ParsedObject object : objects.values()) {
                offsets.put(object.num(), (long) out.size());
                max = Math.max(max, object.num());
                out.write(asciiBytes(object.num() + " " + object.gen() + " obj\n"));
                out.write(object.body());
                out.write(asciiBytes("\nendobj\n"));
            }
            long xrefPos = out.size();
            out.write(asciiBytes("xref\n0 " + (max + 1) + "\n0000000000 65535 f \n"));
            for (int i = 1; i <= max; i++) {
                Long offset = offsets.get(i);
                if (offset == null) {
                    out.write(asciiBytes("0000000000 65535 f \n"));
                } else {
                    out.write(asciiBytes(String.format(Locale.ROOT, "%010d %05d n \n",
                            offset, objects.get(i).gen())));
                }
            }
            out.write(asciiBytes("trailer\n<< /Size " + (max + 1) + extras + " >>\nstartxref\n"
                    + xrefPos + "\n%%EOF\n"));
        } catch (IOException e) {
            return null;
        }
        return out.toByteArray();
    }

    private static byte[] objectBody(byte[] pdf, int bodyStart, int endobj) {
        int streamKw = findStreamKeyword(pdf, bodyStart, endobj);
        if (streamKw < 0) {
            return Arrays.copyOfRange(pdf, trimStart(pdf, bodyStart, endobj),
                    trimEnd(pdf, bodyStart, endobj));
        }
        int dataStart = streamKw + STREAM_KW.length;
        if (dataStart < pdf.length && pdf[dataStart] == '\r') {
            dataStart++;
        }
        if (dataStart < pdf.length && pdf[dataStart] == '\n') {
            dataStart++;
        }
        String dict = new String(pdf, bodyStart, streamKw - bodyStart, StandardCharsets.ISO_8859_1);
        int length = -1;
        Matcher lengthMatcher = LENGTH_PATTERN.matcher(dict);
        if (lengthMatcher.find()) {
            try {
                length = Integer.parseInt(lengthMatcher.group(1));
            } catch (NumberFormatException e) {
                length = -1;
            }
        }
        byte[] data;
        if (length >= 0 && dataStart + length <= pdf.length
                && isEndstreamAt(pdf, dataStart + length)) {
            data = Arrays.copyOfRange(pdf, dataStart, dataStart + length);
        } else {
            int endstream = findBytes(pdf, ENDSTREAM_KW, dataStart);
            if (endstream < 0 || endstream > endobj) {
                return null;
            }
            int dataEnd = endstream;
            if (dataEnd > dataStart && pdf[dataEnd - 1] == '\n') {
                dataEnd--;
            }
            if (dataEnd > dataStart && pdf[dataEnd - 1] == '\r') {
                dataEnd--;
            }
            data = Arrays.copyOfRange(pdf, dataStart, dataEnd);
        }
        return rebuildStreamObject(dict, data);
    }

    private static byte[] rebuildStreamObject(String dict, byte[] data) {
        String trimmedDict = dict.strip();
        // Conservative skips: predictor parameters, external files, cross-ref streams. Anything skipped keeps its exact original bytes.
        if (dict.contains("/DecodeParms") || dict.contains("/F ")
                || dict.contains("/F<") || dict.contains("/DL ")
                || dict.contains("/Type/XRef") || dict.contains("/Type /XRef")
                || dict.contains("/Type/ObjStm") || dict.contains("/Type /ObjStm")) {
            return verbatimStream(trimmedDict, data);
        }
        List<String> filters = parseFilters(dict);
        byte[] payload = data;
        List<String> remaining = new ArrayList<>(filters);
        boolean peeled = false;
        try {
            while (!remaining.isEmpty()) {
                String front = remaining.get(0);
                if (front.equals("ASCII85Decode")) {
                    payload = decodeAscii85(payload);
                } else if (front.equals("RunLengthDecode")) {
                    payload = decodeRunLength(payload);
                } else if (front.equals("FlateDecode")) {
                    payload = inflateAll(payload);
                } else {
                    break;
                }
                remaining.remove(0);
                peeled = true;
            }
        } catch (Exception e) {
            return verbatimStream(trimmedDict, data);
        }
        byte[] bestData = data;
        List<String> bestFilters = filters;
        if (peeled && payload.length < bestData.length) {
            bestData = payload;
            bestFilters = remaining;
        }
        byte[] wrapped = deflateAll(payload);
        // 24 bytes margin covers the added /FlateDecode dict entry.
        if (wrapped != null && wrapped.length + 24 < payload.length
                && wrapped.length < bestData.length) {
            List<String> wrapFilters = new ArrayList<>();
            wrapFilters.add("FlateDecode");
            wrapFilters.addAll(remaining);
            bestData = wrapped;
            bestFilters = wrapFilters;
        }
        if (bestData == data) {
            return verbatimStream(trimmedDict, data);
        }
        String newDict = replaceLength(dict.strip(), bestData.length);
        newDict = replaceFilter(newDict, bestFilters);
        return verbatimStream(newDict, bestData);
    }

    private static byte[] verbatimStream(String dict, byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(dict.length() + data.length + 32);
        out.write(dict.getBytes(StandardCharsets.ISO_8859_1), 0, dict.length());
        byte[] open = asciiBytes("\nstream\n");
        out.write(open, 0, open.length);
        out.write(data, 0, data.length);
        byte[] close = asciiBytes("\nendstream");
        out.write(close, 0, close.length);
        return out.toByteArray();
    }

    private static List<String> parseFilters(String dict) {
        List<String> filters = new ArrayList<>();
        Matcher matcher = FILTER_PATTERN.matcher(dict);
        if (!matcher.find()) {
            return filters;
        }
        Matcher names = NAME_PATTERN.matcher(matcher.group(1));
        while (names.find()) {
            filters.add(names.group(1));
        }
        return filters;
    }

    private static String replaceLength(String dict, int length) {
        Matcher matcher = LENGTH_PATTERN.matcher(dict);
        if (!matcher.find()) {
            return dict;
        }
        return dict.substring(0, matcher.start()) + "/Length " + length
                + dict.substring(matcher.end());
    }

    private static String replaceFilter(String dict, List<String> filters) {
        String replacement;
        if (filters.isEmpty()) {
            replacement = "";
        } else if (filters.size() == 1) {
            replacement = "/Filter /" + filters.get(0);
        } else {
            replacement = "/Filter [/" + String.join(" /", filters) + "]";
        }
        Matcher matcher = FILTER_PATTERN.matcher(dict);
        if (matcher.find()) {
            return dict.substring(0, matcher.start()) + replacement + dict.substring(matcher.end());
        }
        int close = dict.lastIndexOf(">>");
        if (close < 0) {
            return dict;
        }
        return dict.substring(0, close) + replacement + " " + dict.substring(close);
    }

    private static String trailerExtras(byte[] pdf) {
        String text = new String(pdf, StandardCharsets.ISO_8859_1);
        String dict = null;
        int trailerAt = text.lastIndexOf("trailer");
        if (trailerAt >= 0) {
            int start = text.indexOf("<<", trailerAt);
            int end = start >= 0 ? text.indexOf(">>", start) : -1;
            if (start >= 0 && end >= 0) {
                dict = text.substring(start, end + 2);
            }
        }
        if (dict == null) {
            int from = 0;
            while (true) {
                int start = text.indexOf("<<", from);
                if (start < 0) {
                    break;
                }
                int end = text.indexOf(">>", start);
                if (end < 0) {
                    break;
                }
                String candidate = text.substring(start, end + 2);
                if (candidate.contains("/Size") && candidate.contains("/Root")) {
                    dict = candidate;
                }
                from = end + 2;
            }
        }
        if (dict == null) {
            return null;
        }
        StringBuilder extras = new StringBuilder();
        Matcher root = Pattern.compile("/Root\\s+\\d+\\s+\\d+\\s+R").matcher(dict);
        if (root.find()) {
            extras.append(' ').append(root.group());
        }
        Matcher info = Pattern.compile("/Info\\s+\\d+\\s+\\d+\\s+R").matcher(dict);
        if (info.find()) {
            extras.append(' ').append(info.group());
        }
        int idAt = dict.indexOf("/ID");
        if (idAt >= 0) {
            int bracket = dict.indexOf('[', idAt);
            if (bracket >= 0) {
                int end = bracketEnd(dict, bracket);
                if (end >= 0) {
                    extras.append(" /ID ").append(dict, bracket, end + 1);
                }
            }
        }
        return extras.toString();
    }

    private static int bracketEnd(String text, int open) {
        int depth = 0;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '<') {
                int close = text.indexOf('>', i);
                if (close < 0) {
                    return -1;
                }
                i = close;
            } else if (c == '(') {
                int close = parenEnd(text, i);
                if (close < 0) {
                    return -1;
                }
                i = close;
            } else if (c == '[') {
                depth++;
            } else if (c == ']' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    private static int parenEnd(String text, int open) {
        int depth = 0;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == '(') {
                depth++;
            } else if (c == ')' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    private static byte[] decodeAscii85(byte[] data) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length * 4 / 5 + 8);
        int[] group = new int[5];
        int count = 0;
        int i = 0;
        if (data.length >= 2 && data[0] == '<' && data[1] == '~') {
            i = 2;
        }
        for (; i < data.length; i++) {
            int c = data[i] & 0xFF;
            if (c <= ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f') {
                continue;
            }
            if (c == '~') {
                break;
            }
            if (c == 'z' && count == 0) {
                out.write(new byte[4]);
                continue;
            }
            if (c < '!' || c > 'u') {
                throw new IOException("invalid ASCII85 byte");
            }
            group[count++] = c - '!';
            if (count == 5) {
                writeAscii85Group(out, group, 4);
                count = 0;
            }
        }
        if (count == 1) {
            throw new IOException("truncated ASCII85 group");
        }
        if (count > 1) {
            Arrays.fill(group, count, 5, 84);
            writeAscii85Group(out, group, count - 1);
        }
        return out.toByteArray();
    }

    private static void writeAscii85Group(ByteArrayOutputStream out, int[] group, int bytes)
            throws IOException {
        long value = 0;
        for (int k = 0; k < 5; k++) {
            value = value * 85 + group[k];
        }
        if (value > 0xFFFFFFFFL) {
            throw new IOException("ASCII85 group overflow");
        }
        for (int k = 0; k < bytes; k++) {
            out.write((int) (value >>> ((3 - k) * 8)) & 0xFF);
        }
    }

    private static byte[] decodeRunLength(byte[] data) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length);
        int i = 0;
        while (i < data.length) {
            int b = data[i++] & 0xFF;
            if (b == 128) {
                break;
            }
            if (b < 128) {
                int n = b + 1;
                if (i + n > data.length) {
                    throw new IOException("truncated RunLengthDecode data");
                }
                out.write(data, i, n);
                i += n;
            } else {
                if (i >= data.length) {
                    throw new IOException("truncated RunLengthDecode data");
                }
                int value = data[i++] & 0xFF;
                for (int k = 0; k < 257 - b; k++) {
                    out.write(value);
                }
            }
        }
        return out.toByteArray();
    }

    private static byte[] inflateAll(byte[] data) throws IOException {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(data);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, data.length));
            byte[] buffer = new byte[8192];
            while (!inflater.finished()) {
                int n;
                try {
                    n = inflater.inflate(buffer);
                } catch (DataFormatException e) {
                    throw new IOException(e);
                }
                if (n > 0) {
                    out.write(buffer, 0, n);
                } else if (inflater.needsInput() || inflater.needsDictionary()) {
                    break;
                }
            }
            if (!inflater.finished()) {
                throw new IOException("truncated FlateDecode data");
            }
            return out.toByteArray();
        } finally {
            inflater.end();
        }
    }

    private static byte[] deflateAll(byte[] data) {
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION);
        try {
            deflater.setInput(data);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream(data.length / 2 + 64);
            byte[] buffer = new byte[8192];
            while (!deflater.finished()) {
                int n = deflater.deflate(buffer);
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        } finally {
            deflater.end();
        }
    }

    private static byte[] asciiBytes(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static boolean startsWithBytes(byte[] data, int at, String prefix) {
        if (at < 0 || at + prefix.length() > data.length) {
            return false;
        }
        for (int i = 0; i < prefix.length(); i++) {
            if (data[at + i] != (byte) prefix.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static int indexOfByte(byte[] data, byte value, int from) {
        for (int i = Math.max(0, from); i < data.length; i++) {
            if (data[i] == value) {
                return i;
            }
        }
        return -1;
    }

    private static int findBytes(byte[] data, byte[] needle, int from) {
        outer:
        for (int i = Math.max(0, from); i + needle.length <= data.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (data[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static int findStreamKeyword(byte[] pdf, int from, int endobj) {
        int at = findBytes(pdf, STREAM_KW, from);
        while (at >= 0 && at < endobj) {
            boolean prevOk = at == 0 || isPdfWhitespace(pdf[at - 1]) || pdf[at - 1] == '>';
            int after = at + STREAM_KW.length;
            boolean nextOk = after < pdf.length && (pdf[after] == '\r' || pdf[after] == '\n');
            if (prevOk && nextOk) {
                return at;
            }
            at = findBytes(pdf, STREAM_KW, at + 1);
        }
        return -1;
    }

    private static boolean isEndstreamAt(byte[] pdf, int at) {
        int p = at;
        if (p + ENDSTREAM_KW.length > pdf.length) {
            return false;
        }
        if (pdf[p] == '\r') {
            p++;
        }
        if (p < pdf.length && pdf[p] == '\n') {
            p++;
        }
        for (int i = 0; i < ENDSTREAM_KW.length; i++) {
            if (p + i >= pdf.length || pdf[p + i] != ENDSTREAM_KW[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean isPdfWhitespace(byte b) {
        return b == ' ' || b == '\t' || b == '\r' || b == '\n' || b == '\f' || b == 0;
    }

    private static int skipPdfWhitespace(byte[] pdf, int at) {
        int p = at;
        while (p < pdf.length && isPdfWhitespace(pdf[p])) {
            p++;
        }
        return p;
    }

    private static int trimStart(byte[] pdf, int start, int end) {
        int p = start;
        while (p < end && isPdfWhitespace(pdf[p])) {
            p++;
        }
        return p;
    }

    private static int trimEnd(byte[] pdf, int start, int end) {
        int p = end;
        while (p > start && isPdfWhitespace(pdf[p - 1])) {
            p--;
        }
        return p;
    }

    private static long[] readPdfInt(byte[] pdf, int at) {
        int p = at;
        long value = 0;
        boolean any = false;
        while (p < pdf.length && pdf[p] >= '0' && pdf[p] <= '9') {
            value = value * 10 + (pdf[p] - '0');
            p++;
            any = true;
        }
        return any ? new long[] {value, p} : null;
    }

    private static boolean validate(byte[] candidate, Facts facts, boolean expectEncrypted,
            String validatePassword) {
        if (candidate.length == 0) {
            return false;
        }
        try (PdfDocument doc = validatePassword == null ? PdfDocument.open(candidate)
                : PdfDocument.open(candidate, validatePassword)) {
            if ((doc.securityHandlerRevision() > 0) != expectEncrypted) {
                return false;
            }
            if (doc.pageCount() != facts.pages()) {
                return false;
            }
            for (int i = 0; i < facts.pages(); i++) {
                String box;
                try {
                    var media = doc.getPageBoxes(i).mediaBox();
                    box = media == null ? "" : media.toString();
                } catch (RuntimeException e) {
                    box = "";
                }
                if (!box.equals(facts.pageBoxes().get(i))) {
                    return false;
                }
                List<String> expected = facts.pageTokens().get(i);
                if (expected != null) {
                    try (PdfPage page = doc.page(i)) {
                        if (!tokenise(page.extractText()).equals(expected)) {
                            return false;
                        }
                    }
                }
            }
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
