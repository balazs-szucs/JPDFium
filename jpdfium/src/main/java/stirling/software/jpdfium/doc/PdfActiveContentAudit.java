package stirling.software.jpdfium.doc;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Zero-native static security triage scanner for untrusted PDF files.
 *
 * <p>The scanner reads raw bytes plus bounded decoded stream payloads in pure Java and reports
 * active content, dangerous URIs, risky embedded files, weak encryption, and structural evasion.
 * It never invokes PDFium or a JavaScript engine.
 */
public final class PdfActiveContentAudit {

    private static final int MAX_STREAM_BYTES = 4 * 1024 * 1024;
    private static final int MAX_TOTAL_DECODED_BYTES = 32 * 1024 * 1024;
    private static final int MAX_INFLATION_RATIO = 100;
    private static final int MAX_VALUE_BYTES = 64 * 1024;
    private static final int MAX_INPUT_BYTES = 256 * 1024 * 1024;
    private static final int MAX_DICTIONARY_NESTING = 64;
    private static final int MAX_NAME_BYTES = 1024;
    private static final int MAX_DICT_ENTRIES = 4096;
    private static final int MAX_FILTERS = 32;
    private static final int MAX_FINDINGS = 10_000;

    private static final byte[] PDF_HEADER = ascii("%PDF-");
    private static final byte[] EOF_MARKER = ascii("%%EOF");
    private static final byte[] ENDSTREAM = ascii("endstream");

    private static final Set<String> SUPPORTED_FILTERS = Set.of(
            "flatedecode", "fl", "asciihexdecode", "ahx", "ascii85decode", "a85");

    private static final Set<FindingKind> ACTIVE_CONTENT_KINDS = Set.of(
            FindingKind.JAVASCRIPT,
            FindingKind.OPEN_ACTION,
            FindingKind.ADDITIONAL_ACTION,
            FindingKind.LAUNCH_ACTION,
            FindingKind.REMOTE_GOTO,
            FindingKind.EMBEDDED_GOTO,
            FindingKind.SUBMIT_FORM,
            FindingKind.IMPORT_DATA,
            FindingKind.RENDITION_ACTION,
            FindingKind.DANGEROUS_URI,
            FindingKind.XFA_FORM,
            FindingKind.MULTIMEDIA_3D,
            FindingKind.EMBEDDED_FILE,
            FindingKind.RISKY_EMBEDDED_FILE);

    private static final Set<String> ACTIVE_NAMES = Set.of(
            "javascript", "js", "openaction", "additionalactions", "aa", "launch", "gotor",
            "gotoe", "submitform", "importdata", "rendition", "uri", "xfa", "movie", "sound",
            "richmedia", "3d", "3dref", "3dannot", "embeddedfiles", "embeddedfile", "encrypt");

    private static final Set<String> RISKY_EXTENSIONS = Set.of(
            "exe", "bat", "cmd", "com", "ps1", "vbs", "vbe", "js", "jse", "jar", "scr", "hta",
            "msi", "dll", "lnk", "docm", "xlsm", "pptm", "sh");

    private PdfActiveContentAudit() {}

    /** Risk level assigned to a finding and to the overall report. */
    public enum RiskLevel {
        NONE,
        LOW,
        MEDIUM,
        HIGH,
        CRITICAL
    }

    /** Categories of static security findings. */
    public enum FindingKind {
        JAVASCRIPT,
        OPEN_ACTION,
        ADDITIONAL_ACTION,
        LAUNCH_ACTION,
        REMOTE_GOTO,
        EMBEDDED_GOTO,
        SUBMIT_FORM,
        IMPORT_DATA,
        RENDITION_ACTION,
        DANGEROUS_URI,
        XFA_FORM,
        MULTIMEDIA_3D,
        EMBEDDED_FILE,
        RISKY_EMBEDDED_FILE,
        WEAK_ENCRYPTION,
        ENCRYPTED,
        NAME_OBFUSCATION,
        POLYGLOT_HEADER,
        MULTIPLE_REVISIONS,
        TRAILING_BYTES_AFTER_EOF,
        DECOMPRESSION_BOMB_RISK,
        TRUNCATED_OR_CORRUPT_STREAM,
        OBJSTM_PRESENT
    }

    /**
     * A single static audit finding.
     *
     * @param kind category of the finding
     * @param severity severity of the finding
     * @param offset byte offset in the source PDF, or the stream offset for decoded content
     * @param detail human-readable explanation
     */
    public record RiskFinding(FindingKind kind, RiskLevel severity, int offset, String detail) {
        public RiskFinding {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(severity, "severity");
            Objects.requireNonNull(detail, "detail");
        }
    }

    /**
     * Result of scanning a PDF.
     *
     * @param overallRisk maximum severity across all findings, or {@link RiskLevel#NONE} if empty
     * @param revisionCount number of top-level {@code %%EOF} markers observed
     * @param hasActiveContent whether any active-content finding was reported
     * @param encrypted whether an {@code /Encrypt} entry was observed
     * @param findings immutable list of findings in discovery order
     */
    public record RiskReport(
            RiskLevel overallRisk,
            int revisionCount,
            boolean hasActiveContent,
            boolean encrypted,
            List<RiskFinding> findings) {

        public RiskReport {
            Objects.requireNonNull(overallRisk, "overallRisk");
            findings = findings == null ? List.of() : List.copyOf(findings);
        }

        /**
         * Returns findings whose severity is at least the requested threshold.
         *
         * @param minimumSeverity minimum severity to include
         * @return immutable list of matching findings
         */
        public List<RiskFinding> findings(RiskLevel minimumSeverity) {
            Objects.requireNonNull(minimumSeverity, "minimumSeverity");
            return findings.stream()
                    .filter(f -> f.severity().compareTo(minimumSeverity) >= 0)
                    .toList();
        }
    }

    /**
     * Scans raw PDF bytes without loading any native library.
     *
     * @param pdfBytes raw PDF bytes
     * @return immutable audit report
     */
    public static RiskReport scan(byte[] pdfBytes) {
        Objects.requireNonNull(pdfBytes, "pdfBytes");
        AuditContext ctx = new AuditContext();
        analyzeHeader(pdfBytes, ctx);
        new ContentScanner(pdfBytes, ctx, true, 0).scan();
        finishEncryption(pdfBytes, ctx);
        finishStructure(pdfBytes, ctx);

        RiskLevel overall = RiskLevel.NONE;
        boolean active = false;
        for (RiskFinding finding : ctx.findings) {
            if (finding.severity().compareTo(overall) > 0) {
                overall = finding.severity();
            }
            if (ACTIVE_CONTENT_KINDS.contains(finding.kind())) {
                active = true;
            }
        }
        return new RiskReport(
                overall, ctx.revisionCount, active, ctx.encrypted, ctx.findings);
    }

    /**
     * Scans a PDF file without loading any native library.
     *
     * @param path path to the PDF file
     * @return immutable audit report
     * @throws IOException if the file cannot be read or exceeds the audit size limit
     */
    public static RiskReport scan(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        long size = Files.size(path);
        if (size > MAX_INPUT_BYTES) {
            throw new IOException("PDF input exceeds audit size limit of " + MAX_INPUT_BYTES + " bytes");
        }
        return scan(Files.readAllBytes(path));
    }

    private static void analyzeHeader(byte[] data, AuditContext ctx) {
        int header = indexOf(data, 0, data.length, PDF_HEADER);
        if (header <= 0) {
            return;
        }
        for (int i = 0; i < header; i++) {
            if (!isPaddingWhitespace(data[i] & 0xFF)) {
                ctx.add(FindingKind.POLYGLOT_HEADER, RiskLevel.HIGH, 0,
                        "Non-whitespace prefix before %PDF- header at offset " + header);
                return;
            }
        }
    }

    private static void finishStructure(byte[] data, AuditContext ctx) {
        if (ctx.revisionCount > 1) {
            ctx.add(FindingKind.MULTIPLE_REVISIONS, RiskLevel.LOW, ctx.lastEofStart,
                    "Multiple %%EOF markers observed: " + ctx.revisionCount);
        }
        if (ctx.lastEofEnd >= 0) {
            for (int i = ctx.lastEofEnd; i < data.length; i++) {
                if (!isPaddingWhitespace(data[i] & 0xFF)) {
                    ctx.add(FindingKind.TRAILING_BYTES_AFTER_EOF, RiskLevel.MEDIUM, i,
                            "Non-whitespace bytes appear after the last %%EOF marker");
                    return;
                }
            }
        }
    }

    private static void finishEncryption(byte[] data, AuditContext ctx) {
        if (ctx.encrypted && !ctx.weakEncryptionReported && ctx.encryptObjectNumber >= 0) {
            int[] dict = findIndirectObjectDictionary(data, ctx.encryptObjectNumber);
            if (dict != null) {
                inspectEncryptionDictionary(data, dict[0], dict[1], ctx, dict[0], true);
            }
        }
        if (ctx.encrypted) {
            int offset = ctx.encryptOffset >= 0 ? ctx.encryptOffset : 0;
            ctx.add(FindingKind.ENCRYPTED, RiskLevel.LOW, offset,
                    "PDF contains an /Encrypt entry");
        }
    }

    private static final class AuditContext {
        private final List<RiskFinding> findings = new ArrayList<>();
        private long totalDecodedBytes;
        private int revisionCount;
        private int lastEofStart;
        private int lastEofEnd = -1;
        private boolean encrypted;
        private int encryptOffset = -1;
        private int encryptObjectNumber = -1;
        private boolean weakEncryptionReported;
        private boolean objStmReported;
        private boolean xrefReported;

        private void add(FindingKind kind, RiskLevel severity, int offset, String detail) {
            if (findings.size() >= MAX_FINDINGS) {
                return;
            }
            findings.add(new RiskFinding(kind, severity, offset, detail));
        }

        private void reportWeakEncryption(int offset, int version, int length) {
            if (weakEncryptionReported) {
                return;
            }
            weakEncryptionReported = true;
            StringBuilder detail = new StringBuilder("Weak encryption parameters");
            if (version > 0) {
                detail.append(" (/V ").append(version).append(')');
            }
            if (length > 0) {
                detail.append(" (/Length ").append(length).append(')');
            }
            add(FindingKind.WEAK_ENCRYPTION, RiskLevel.MEDIUM, offset, detail.toString());
        }
    }

    private static final class ContentScanner {
        private final byte[] data;
        private final AuditContext ctx;
        private final boolean topLevel;
        private final int baseOffset;
        private final int[] dictStarts = new int[MAX_DICTIONARY_NESTING];
        private int dictDepth;
        private int lastDictStart = -1;
        private int lastDictEnd = -1;

        private ContentScanner(byte[] data, AuditContext ctx, boolean topLevel, int baseOffset) {
            this.data = data;
            this.ctx = ctx;
            this.topLevel = topLevel;
            this.baseOffset = baseOffset;
        }

        private int fileOffset(int local) {
            long combined = (long) baseOffset + (long) local;
            return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, combined));
        }

        private void scan() {
            int n = data.length;
            int i = 0;
            while (i < n) {
                int b = data[i] & 0xFF;
                if (isPdfWhitespace(b)) {
                    i++;
                    continue;
                }
                if (b == '%') {
                    if (topLevel && matchesAt(data, i, EOF_MARKER)) {
                        ctx.revisionCount++;
                        ctx.lastEofStart = i;
                        ctx.lastEofEnd = i + EOF_MARKER.length;
                    }
                    i = skipLine(data, i, n);
                    continue;
                }
                if (b == '(') {
                    i = skipLiteralStringEnd(data, i, n);
                    continue;
                }
                if (b == '<') {
                    if (i + 1 < n && data[i + 1] == '<') {
                        if (dictDepth < MAX_DICTIONARY_NESTING) {
                            dictStarts[dictDepth] = i;
                            dictDepth++;
                        }
                        i += 2;
                        continue;
                    }
                    i = skipHexStringEnd(data, i, n);
                    continue;
                }
                if (b == '>' && i + 1 < n && data[i + 1] == '>') {
                    if (dictDepth > 0) {
                        dictDepth--;
                        if (dictDepth == 0) {
                            int start = dictStarts[0];
                            lastDictStart = start;
                            lastDictEnd = i + 2;
                            if (topLevel) {
                                inspectEncryptionDictionary(
                                        data, start, i + 2, ctx, fileOffset(start), false);
                            }
                        }
                    }
                    i += 2;
                    continue;
                }
                if (b == '/') {
                    int end = nameEnd(data, i + 1, n);
                    handleName(i, end);
                    i = end;
                    continue;
                }
                if (isRegular(b)) {
                    int tokenStart = i;
                    while (i < n && isRegular(data[i] & 0xFF)) {
                        i++;
                    }
                    int tokenEnd = i;
                    if (topLevel && matchesAscii(data, tokenStart, tokenEnd, "stream")) {
                        i = handleStream(tokenStart, tokenEnd);
                    } else if (topLevel && matchesAscii(data, tokenStart, tokenEnd, "obj")) {
                        lastDictStart = -1;
                        lastDictEnd = -1;
                    }
                    continue;
                }
                i++;
            }
        }

        private void handleName(int slashPos, int nameEnd) {
            DecodedName name = decodeNameToken(data, slashPos + 1, nameEnd);
            String lower = name.text().toLowerCase(Locale.ROOT);
            if (name.hadEscapes() && !ACTIVE_NAMES.contains(lower)) {
                String canonical = nearestActiveName(lower);
                if (canonical != null) {
                    lower = canonical;
                }
            }
            if (name.hadEscapes() && ACTIVE_NAMES.contains(lower)) {
                ctx.add(FindingKind.NAME_OBFUSCATION, RiskLevel.MEDIUM, fileOffset(slashPos),
                        "Hex-escaped active name '/" + sanitizeDetail(name.text()) + "'");
            }
            switch (lower) {
                case "javascript", "js" -> ctx.add(FindingKind.JAVASCRIPT, RiskLevel.HIGH,
                        fileOffset(slashPos), "JavaScript action or entry present");
                case "openaction" -> ctx.add(FindingKind.OPEN_ACTION, RiskLevel.MEDIUM,
                        fileOffset(slashPos), "Document OpenAction present");
                case "additionalactions", "aa" -> ctx.add(FindingKind.ADDITIONAL_ACTION,
                        RiskLevel.MEDIUM, fileOffset(slashPos), "Additional action present");
                case "launch" -> ctx.add(FindingKind.LAUNCH_ACTION, RiskLevel.HIGH,
                        fileOffset(slashPos), "Launch action present");
                case "gotor" -> ctx.add(FindingKind.REMOTE_GOTO, RiskLevel.MEDIUM,
                        fileOffset(slashPos), "Remote GoTo action present");
                case "gotoe" -> ctx.add(FindingKind.EMBEDDED_GOTO, RiskLevel.MEDIUM,
                        fileOffset(slashPos), "Embedded-file GoTo action present");
                case "submitform" -> ctx.add(FindingKind.SUBMIT_FORM, RiskLevel.HIGH,
                        fileOffset(slashPos), "Form submit action present");
                case "importdata" -> ctx.add(FindingKind.IMPORT_DATA, RiskLevel.HIGH,
                        fileOffset(slashPos), "Form import action present");
                case "rendition" -> ctx.add(FindingKind.RENDITION_ACTION, RiskLevel.MEDIUM,
                        fileOffset(slashPos), "Rendition action present");
                case "xfa" -> ctx.add(FindingKind.XFA_FORM, RiskLevel.HIGH,
                        fileOffset(slashPos), "XFA form data present");
                case "movie", "sound", "richmedia", "3d", "3dref", "3dannot" ->
                        ctx.add(FindingKind.MULTIMEDIA_3D, RiskLevel.MEDIUM,
                                fileOffset(slashPos), "Multimedia or 3D content present");
                case "embeddedfiles", "embeddedfile" -> ctx.add(FindingKind.EMBEDDED_FILE,
                        RiskLevel.MEDIUM, fileOffset(slashPos), "Embedded file present");
                case "uri" -> inspectUriValue(nameEnd, slashPos);
                case "f", "uf" -> inspectEmbeddedFileName(nameEnd, slashPos);
                case "encrypt" -> inspectEncryptName(nameEnd, slashPos);
                case "objstm" -> reportObjStm(slashPos);
                case "xref", "xrefstm" -> reportXref(slashPos);
                default -> { }
            }
        }

        private void inspectUriValue(int nameEnd, int slashPos) {
            int p = skipWsAndComments(data, nameEnd, data.length);
            byte[] value = readStringValue(data, p);
            if (value == null) {
                return;
            }
            String uri = decodeTextString(value);
            String normalized = stripLeadingControls(uri);
            String lower = normalized.toLowerCase(Locale.ROOT);
            String scheme = dangerousScheme(lower);
            if (scheme == null) {
                return;
            }
            RiskLevel severity = "javascript:".equals(scheme) || "vbscript:".equals(scheme)
                    ? RiskLevel.CRITICAL : RiskLevel.HIGH;
            ctx.add(FindingKind.DANGEROUS_URI, severity, fileOffset(slashPos),
                    "URI uses dangerous scheme '" + scheme + "'");
        }

        private void inspectEmbeddedFileName(int nameEnd, int slashPos) {
            int p = skipWsAndComments(data, nameEnd, data.length);
            byte[] value = readStringValue(data, p);
            if (value == null) {
                return;
            }
            String filename = decodeTextString(value);
            String risk = classifyRiskyFilename(filename);
            if (risk != null) {
                ctx.add(FindingKind.RISKY_EMBEDDED_FILE, RiskLevel.CRITICAL,
                        fileOffset(slashPos), risk);
            }
        }

        private void inspectEncryptName(int nameEnd, int slashPos) {
            if (!ctx.encrypted) {
                ctx.encrypted = true;
                ctx.encryptOffset = fileOffset(slashPos);
            }
            int p = skipWsAndComments(data, nameEnd, data.length);
            if (p >= data.length) {
                return;
            }
            if (data[p] == '<' && p + 1 < data.length && data[p + 1] == '<') {
                int end = findDictEnd(data, p, data.length);
                inspectEncryptionDictionary(data, p, end, ctx, fileOffset(p), true);
                return;
            }
            int ref = parseIndirectRefObjectNumber(data, p);
            if (ref >= 0 && ctx.encryptObjectNumber < 0) {
                ctx.encryptObjectNumber = ref;
            }
        }

        private void reportObjStm(int slashPos) {
            if (!ctx.objStmReported) {
                ctx.objStmReported = true;
                ctx.add(FindingKind.OBJSTM_PRESENT, RiskLevel.LOW, fileOffset(slashPos),
                        "Object stream (/ObjStm) present and inspected");
            }
        }

        private void reportXref(int slashPos) {
            if (!ctx.xrefReported) {
                ctx.xrefReported = true;
                ctx.add(FindingKind.OBJSTM_PRESENT, RiskLevel.LOW, fileOffset(slashPos),
                        "Cross-reference stream (/XRef) present and inspected");
            }
        }

        private int handleStream(int kwStart, int kwEnd) {
            int n = data.length;
            int p = kwEnd;
            while (p < n && (data[p] == ' ' || data[p] == '\t')) {
                p++;
            }
            if (p >= n || (data[p] != '\r' && data[p] != '\n')) {
                return kwEnd;
            }
            int dataStart;
            if (data[p] == '\r' && p + 1 < n && data[p + 1] == '\n') {
                dataStart = p + 2;
            } else {
                dataStart = p + 1;
            }
            int dictStart = lastDictStart;
            int dictEnd = lastDictEnd;
            lastDictStart = -1;
            lastDictEnd = -1;

            List<String> filters = List.of();
            int directLength = -1;
            if (dictStart >= 0 && dictEnd > dictStart && dictEnd <= n) {
                Map<String, int[]> entries = parseDictionary(data, dictStart, dictEnd);
                filters = parseFilterList(data, entries);
                directLength = parseNumericEntry(data, entries, "length");
            }

            int dataEnd = -1;
            int nextIndex = -1;
            if (directLength >= 0 && directLength <= n - dataStart) {
                int candidateEnd = dataStart + directLength;
                int check = skipPdfWhitespace(data, candidateEnd, n);
                if (matchesAt(data, check, ENDSTREAM)) {
                    dataEnd = candidateEnd;
                    nextIndex = check + ENDSTREAM.length;
                }
            }
            if (dataEnd < 0) {
                int found = indexOf(data, dataStart, n, ENDSTREAM);
                if (found < 0) {
                    ctx.add(FindingKind.TRUNCATED_OR_CORRUPT_STREAM, RiskLevel.MEDIUM,
                            fileOffset(kwStart), "Stream has no endstream marker");
                    return n;
                }
                dataEnd = found;
                nextIndex = found + ENDSTREAM.length;
            }
            int rawLength = Math.max(0, dataEnd - dataStart);
            int streamOffset = fileOffset(kwStart);
            if (filters.isEmpty()) {
                scanUnfilteredStream(dataStart, rawLength, streamOffset);
            } else {
                boolean supported = true;
                for (String filter : filters) {
                    if (!SUPPORTED_FILTERS.contains(filter)) {
                        supported = false;
                        break;
                    }
                }
                if (supported) {
                    DecodeResult result = decodePipeline(
                            data, dataStart, rawLength, filters, ctx);
                    if (result.errorKind() != null) {
                        RiskLevel severity = result.errorKind() == FindingKind.DECOMPRESSION_BOMB_RISK
                                ? RiskLevel.HIGH : RiskLevel.MEDIUM;
                        ctx.add(result.errorKind(), severity, streamOffset, result.detail());
                    } else if (result.bytes() != null) {
                        scanDecoded(result.bytes(), streamOffset);
                    }
                }
            }
            return nextIndex;
        }

        private void scanUnfilteredStream(int dataStart, int rawLength, int streamOffset) {
            int scanLength = Math.min(rawLength, MAX_STREAM_BYTES);
            if (scanLength <= 0) {
                return;
            }
            if (ctx.totalDecodedBytes + scanLength > MAX_TOTAL_DECODED_BYTES) {
                ctx.add(FindingKind.DECOMPRESSION_BOMB_RISK, RiskLevel.HIGH, streamOffset,
                        "Total decoded stream budget exceeds 32 MiB");
                return;
            }
            byte[] slice = Arrays.copyOfRange(data, dataStart, dataStart + scanLength);
            scanDecoded(slice, streamOffset);
        }

        private void scanDecoded(byte[] decoded, int streamOffset) {
            if (ctx.totalDecodedBytes + decoded.length > MAX_TOTAL_DECODED_BYTES) {
                ctx.add(FindingKind.DECOMPRESSION_BOMB_RISK, RiskLevel.HIGH, streamOffset,
                        "Total decoded stream budget exceeds 32 MiB");
                return;
            }
            ctx.totalDecodedBytes += decoded.length;
            new ContentScanner(decoded, ctx, false, streamOffset).scan();
        }
    }

    private static String nearestActiveName(String candidate) {
        String match = null;
        for (String active : ACTIVE_NAMES) {
            if (isOneEditApart(candidate, active)) {
                if (match != null) {
                    return null;
                }
                match = active;
            }
        }
        return match;
    }

    private static boolean isOneEditApart(String first, String second) {
        int firstLength = first.length();
        int secondLength = second.length();
        if (firstLength - secondLength > 1 || secondLength - firstLength > 1) {
            return false;
        }
        if (firstLength == secondLength) {
            int mismatches = 0;
            for (int i = 0; i < firstLength; i++) {
                if (first.charAt(i) != second.charAt(i)) {
                    mismatches++;
                    if (mismatches > 1) {
                        return false;
                    }
                }
            }
            return mismatches == 1;
        }
        if (firstLength + 1 == secondLength) {
            return isOneInsertionApart(first, second);
        }
        return isOneInsertionApart(second, first);
    }

    private static boolean isOneInsertionApart(String shorter, String longer) {
        int i = 0;
        int j = 0;
        boolean skipped = false;
        while (i < shorter.length() && j < longer.length()) {
            if (shorter.charAt(i) == longer.charAt(j)) {
                i++;
                j++;
            } else if (skipped) {
                return false;
            } else {
                skipped = true;
                j++;
            }
        }
        return true;
    }

    private static String dangerousScheme(String lower) {
        if (lower.startsWith("javascript:")) {
            return "javascript:";
        }
        if (lower.startsWith("vbscript:")) {
            return "vbscript:";
        }
        if (lower.startsWith("file:")) {
            return "file:";
        }
        if (lower.startsWith("data:")) {
            return "data:";
        }
        if (lower.startsWith("smb:")) {
            return "smb:";
        }
        if (lower.startsWith("ftp:")) {
            return "ftp:";
        }
        return null;
    }

    private static String stripLeadingControls(String value) {
        int i = 0;
        while (i < value.length()) {
            char c = value.charAt(i);
            if (c <= 0x20 || c == 0x7F || c == '\uFEFF'
                    || Character.isISOControl(c) || Character.isWhitespace(c)) {
                i++;
            } else {
                break;
            }
        }
        return value.substring(i);
    }

    private static String classifyRiskyFilename(String filename) {
        String trimmed = filename.trim();
        int slash = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
        String base = slash >= 0 ? trimmed.substring(slash + 1) : trimmed;
        if (base.isEmpty()) {
            return null;
        }
        String lower = base.toLowerCase(Locale.ROOT);
        int firstDot = lower.indexOf('.');
        if (firstDot < 0) {
            return null;
        }
        String riskyExt = null;
        int extensionCount = 0;
        int pos = firstDot;
        while (pos >= 0 && pos < lower.length()) {
            int next = lower.indexOf('.', pos + 1);
            String ext = next < 0 ? lower.substring(pos + 1) : lower.substring(pos + 1, next);
            if (!ext.isEmpty()) {
                extensionCount++;
                if (riskyExt == null && RISKY_EXTENSIONS.contains(ext)) {
                    riskyExt = ext;
                }
            }
            pos = next;
        }
        if (riskyExt == null) {
            return null;
        }
        String label = extensionCount >= 2 ? "Risky double-extension" : "Risky embedded filename";
        return label + " '" + sanitizeDetail(base) + "' (." + riskyExt + ")";
    }

    private static void inspectEncryptionDictionary(
            byte[] buf, int start, int end, AuditContext ctx, int offset, boolean forced) {
        if (start < 0 || end > buf.length || end - start < 4) {
            return;
        }
        Map<String, int[]> entries = parseDictionary(buf, start, end);
        if (entries.isEmpty()) {
            return;
        }
        if (!forced) {
            boolean standard = false;
            int[] filterSpan = entries.get("filter");
            if (filterSpan != null) {
                String filter = parseSingleName(buf, filterSpan[0], filterSpan[1]);
                standard = filter != null && "standard".equals(filter);
            }
            boolean hasOU = entries.containsKey("o") && entries.containsKey("u");
            if (!standard && !hasOU) {
                return;
            }
        }
        int version = parseNumericEntry(buf, entries, "v");
        int length = parseNumericEntry(buf, entries, "length");
        if (version == 1 || version == 2 || length == 40) {
            ctx.reportWeakEncryption(offset, version, length);
        }
    }

    private static final class BoundedByteBuffer {
        private final int maxBytes;
        private byte[] buffer = new byte[256];
        private int size;

        private BoundedByteBuffer(int maxBytes) {
            this.maxBytes = Math.max(0, maxBytes);
        }

        private boolean append(byte value) {
            if (size >= maxBytes) {
                return false;
            }
            ensureCapacity(size + 1);
            buffer[size++] = value;
            return true;
        }

        private boolean append(byte[] source, int offset, int length) {
            if (length <= 0) {
                return true;
            }
            if (length > maxBytes - size) {
                return false;
            }
            ensureCapacity(size + length);
            System.arraycopy(source, offset, buffer, size, length);
            size += length;
            return true;
        }

        private void ensureCapacity(int needed) {
            if (needed <= buffer.length) {
                return;
            }
            int newCapacity = buffer.length;
            while (newCapacity < needed) {
                long doubled = (long) newCapacity * 2L;
                newCapacity = (int) Math.min(maxBytes, Math.max((long) needed, doubled));
            }
            buffer = Arrays.copyOf(buffer, newCapacity);
        }

        private byte[] toByteArray() {
            return Arrays.copyOf(buffer, size);
        }
    }

    private record DecodeResult(byte[] bytes, FindingKind errorKind, String detail) {
        private static DecodeResult ok(byte[] bytes) {
            return new DecodeResult(bytes, null, null);
        }

        private static DecodeResult bomb(String detail) {
            return new DecodeResult(null, FindingKind.DECOMPRESSION_BOMB_RISK, detail);
        }

        private static DecodeResult corrupt(String detail) {
            return new DecodeResult(null, FindingKind.TRUNCATED_OR_CORRUPT_STREAM, detail);
        }

        private static DecodeResult skipped() {
            return new DecodeResult(null, null, null);
        }
    }

    private static DecodeResult decodePipeline(
            byte[] data, int offset, int length, List<String> filters, AuditContext ctx) {
        byte[] current = null;
        int currentOffset = offset;
        int currentLength = length;
        for (String filter : filters) {
            byte[] input = current == null ? data : current;
            DecodeResult result;
            if ("flatedecode".equals(filter) || "fl".equals(filter)) {
                result = inflate(input, currentOffset, currentLength, ctx);
            } else if ("asciihexdecode".equals(filter) || "ahx".equals(filter)) {
                result = decodeAsciiHex(input, currentOffset, currentLength, ctx);
            } else if ("ascii85decode".equals(filter) || "a85".equals(filter)) {
                result = decodeAscii85(input, currentOffset, currentLength, ctx);
            } else {
                return DecodeResult.skipped();
            }
            if (result.errorKind() != null) {
                return result;
            }
            if (result.bytes() == null) {
                return DecodeResult.skipped();
            }
            current = result.bytes();
            currentOffset = 0;
            currentLength = current.length;
        }
        return current == null ? DecodeResult.skipped() : DecodeResult.ok(current);
    }

    private static DecodeResult inflate(byte[] input, int offset, int length, AuditContext ctx) {
        DecodeResult zlib = inflateAttempt(input, offset, length, false, ctx);
        if (zlib.errorKind() == FindingKind.TRUNCATED_OR_CORRUPT_STREAM) {
            DecodeResult raw = inflateAttempt(input, offset, length, true, ctx);
            if (raw.bytes() != null) {
                return raw;
            }
        }
        return zlib;
    }

    private static DecodeResult inflateAttempt(
            byte[] input, int offset, int length, boolean nowrap, AuditContext ctx) {
        Inflater inflater = new Inflater(nowrap);
        try {
            inflater.setInput(input, offset, length);
            BoundedByteBuffer out = new BoundedByteBuffer(MAX_STREAM_BYTES);
            byte[] chunk = new byte[8192];
            long produced = 0L;
            long ratioLimit = (long) Math.max(length, 1) * (long) MAX_INFLATION_RATIO;
            while (true) {
                int producedNow;
                try {
                    producedNow = inflater.inflate(chunk);
                } catch (DataFormatException e) {
                    return DecodeResult.corrupt("FlateDecode data is corrupt");
                }
                if (producedNow > 0) {
                    produced += producedNow;
                    if (produced > MAX_STREAM_BYTES) {
                        return DecodeResult.bomb("FlateDecode output exceeds 4 MiB cap");
                    }
                    if (produced > ratioLimit) {
                        return DecodeResult.bomb("FlateDecode inflation ratio exceeds 100x");
                    }
                    if (ctx.totalDecodedBytes + produced > MAX_TOTAL_DECODED_BYTES) {
                        return DecodeResult.bomb("Total decoded stream budget exceeds 32 MiB");
                    }
                    if (!out.append(chunk, 0, producedNow)) {
                        return DecodeResult.bomb("FlateDecode output exceeds 4 MiB cap");
                    }
                    continue;
                }
                if (inflater.finished()) {
                    break;
                }
                if (inflater.needsDictionary()) {
                    return DecodeResult.corrupt("FlateDecode stream requires a preset dictionary");
                }
                return DecodeResult.corrupt(
                        "FlateDecode stream ended before end-of-stream marker");
            }
            return DecodeResult.ok(out.toByteArray());
        } finally {
            inflater.end();
        }
    }

    private static DecodeResult decodeAsciiHex(
            byte[] input, int offset, int length, AuditContext ctx) {
        BoundedByteBuffer out = new BoundedByteBuffer(MAX_STREAM_BYTES);
        int end = offset + length;
        int high = -1;
        long produced = 0L;
        for (int i = offset; i < end; i++) {
            int c = input[i] & 0xFF;
            if (isPdfWhitespace(c)) {
                continue;
            }
            if (c == '>') {
                break;
            }
            int nibble = hexValue(c);
            if (nibble < 0) {
                return DecodeResult.corrupt("Invalid ASCIIHexDecode byte");
            }
            if (high < 0) {
                high = nibble;
            } else {
                produced++;
                DecodeResult cap = checkDecodeCap(produced, ctx);
                if (cap != null) {
                    return cap;
                }
                if (!out.append((byte) ((high << 4) | nibble))) {
                    return DecodeResult.bomb("ASCIIHexDecode output exceeds 4 MiB cap");
                }
                high = -1;
            }
        }
        if (high >= 0) {
            produced++;
            DecodeResult cap = checkDecodeCap(produced, ctx);
            if (cap != null) {
                return cap;
            }
            if (!out.append((byte) (high << 4))) {
                return DecodeResult.bomb("ASCIIHexDecode output exceeds 4 MiB cap");
            }
        }
        return DecodeResult.ok(out.toByteArray());
    }

    private static DecodeResult decodeAscii85(
            byte[] input, int offset, int length, AuditContext ctx) {
        BoundedByteBuffer out = new BoundedByteBuffer(MAX_STREAM_BYTES);
        int end = offset + length;
        int[] group = new int[5];
        int count = 0;
        long produced = 0L;
        for (int i = offset; i < end; i++) {
            int c = input[i] & 0xFF;
            if (isPdfWhitespace(c)) {
                continue;
            }
            if (c == '~') {
                int j = i + 1;
                while (j < end && isPdfWhitespace(input[j] & 0xFF)) {
                    j++;
                }
                if (j >= end || input[j] != '>') {
                    return DecodeResult.corrupt("ASCII85Decode '~' not followed by '>'");
                }
                break;
            }
            if (c == 'z') {
                if (count != 0) {
                    return DecodeResult.corrupt("ASCII85Decode 'z' inside a group");
                }
                produced += 4L;
                DecodeResult cap = checkDecodeCap(produced, ctx);
                if (cap != null) {
                    return cap;
                }
                for (int k = 0; k < 4; k++) {
                    if (!out.append((byte) 0)) {
                        return DecodeResult.bomb("ASCII85Decode output exceeds 4 MiB cap");
                    }
                }
                continue;
            }
            if (c < 33 || c > 117) {
                return DecodeResult.corrupt("Invalid ASCII85Decode byte");
            }
            group[count++] = c - 33;
            if (count == 5) {
                long value = ascii85Value(group, 5);
                if (value < 0L) {
                    return DecodeResult.corrupt("ASCII85Decode group overflow");
                }
                produced += 4L;
                DecodeResult cap = checkDecodeCap(produced, ctx);
                if (cap != null) {
                    return cap;
                }
                for (int shift = 24; shift >= 0; shift -= 8) {
                    if (!out.append((byte) (value >>> shift))) {
                        return DecodeResult.bomb("ASCII85Decode output exceeds 4 MiB cap");
                    }
                }
                count = 0;
            }
        }
        if (count == 1) {
            return DecodeResult.corrupt("ASCII85Decode trailing single character");
        }
        if (count > 1) {
            int original = count;
            while (count < 5) {
                group[count++] = 84;
            }
            long value = ascii85Value(group, 5);
            if (value < 0L) {
                return DecodeResult.corrupt("ASCII85Decode group overflow");
            }
            int bytesOut = original - 1;
            produced += bytesOut;
            DecodeResult cap = checkDecodeCap(produced, ctx);
            if (cap != null) {
                return cap;
            }
            for (int k = 0; k < bytesOut; k++) {
                if (!out.append((byte) (value >>> (24 - 8 * k)))) {
                    return DecodeResult.bomb("ASCII85Decode output exceeds 4 MiB cap");
                }
            }
        }
        return DecodeResult.ok(out.toByteArray());
    }

    private static long ascii85Value(int[] group, int count) {
        long value = 0L;
        for (int i = 0; i < count; i++) {
            value = value * 85L + (long) group[i];
        }
        return value > 0xFFFFFFFFL ? -1L : value;
    }

    private static DecodeResult checkDecodeCap(long produced, AuditContext ctx) {
        if (produced > MAX_STREAM_BYTES) {
            return DecodeResult.bomb("Decoded stream exceeds 4 MiB cap");
        }
        if (ctx.totalDecodedBytes + produced > MAX_TOTAL_DECODED_BYTES) {
            return DecodeResult.bomb("Total decoded stream budget exceeds 32 MiB");
        }
        return null;
    }

    private record DecodedName(String text, boolean hadEscapes) {}

    private static DecodedName decodeNameToken(byte[] buf, int start, int end) {
        int length = Math.max(0, end - start);
        byte[] out = new byte[Math.min(length, MAX_NAME_BYTES)];
        int outLen = 0;
        boolean escaped = false;
        int i = start;
        while (i < end && outLen < out.length) {
            int c = buf[i] & 0xFF;
            if (c == '#' && i <= end - 3) {
                int hi = hexValue(buf[i + 1] & 0xFF);
                int lo = hexValue(buf[i + 2] & 0xFF);
                if (hi >= 0 && lo >= 0) {
                    out[outLen++] = (byte) ((hi << 4) | lo);
                    escaped = true;
                    i += 3;
                    continue;
                }
            }
            out[outLen++] = (byte) c;
            i++;
        }
        return new DecodedName(
                new String(out, 0, outLen, StandardCharsets.ISO_8859_1), escaped);
    }

    private static byte[] readStringValue(byte[] buf, int pos) {
        if (pos >= buf.length) {
            return null;
        }
        if (buf[pos] == '(') {
            return parseLiteralString(buf, pos);
        }
        if (buf[pos] == '<' && !(pos + 1 < buf.length && buf[pos + 1] == '<')) {
            return parseHexString(buf, pos);
        }
        return null;
    }

    private static byte[] parseLiteralString(byte[] buf, int start) {
        BoundedByteBuffer out = new BoundedByteBuffer(MAX_VALUE_BYTES);
        int n = buf.length;
        int depth = 0;
        int i = start;
        while (i < n) {
            int c = buf[i++] & 0xFF;
            if (c == '(') {
                depth++;
                if (depth > 1) {
                    out.append((byte) c);
                }
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    break;
                }
                out.append((byte) c);
            } else if (c == '\\') {
                if (i >= n) {
                    break;
                }
                int esc = buf[i++] & 0xFF;
                switch (esc) {
                    case 'n' -> out.append((byte) '\n');
                    case 'r' -> out.append((byte) '\r');
                    case 't' -> out.append((byte) '\t');
                    case 'b' -> out.append((byte) '\b');
                    case 'f' -> out.append((byte) '\f');
                    case '(', ')', '\\' -> out.append((byte) esc);
                    case '\r' -> {
                        if (i < n && buf[i] == '\n') {
                            i++;
                        }
                    }
                    case '\n' -> { }
                    default -> i = appendEscapedDefault(out, buf, esc, i, n);
                }
            } else {
                out.append((byte) c);
            }
        }
        return out.toByteArray();
    }

    private static int appendEscapedDefault(
            BoundedByteBuffer out, byte[] buf, int esc, int index, int limit) {
        if (esc >= '0' && esc <= '7') {
            int value = esc - '0';
            int i = index;
            for (int k = 0; k < 2 && i < limit; k++) {
                int next = buf[i] & 0xFF;
                if (next < '0' || next > '7') {
                    break;
                }
                value = value * 8 + (next - '0');
                i++;
            }
            out.append((byte) value);
            return i;
        }
        out.append((byte) esc);
        return index;
    }

    private static byte[] parseHexString(byte[] buf, int start) {
        BoundedByteBuffer out = new BoundedByteBuffer(MAX_VALUE_BYTES);
        int n = buf.length;
        int high = -1;
        int i = start + 1;
        while (i < n) {
            int c = buf[i++] & 0xFF;
            if (c == '>') {
                break;
            }
            if (isPdfWhitespace(c)) {
                continue;
            }
            int nibble = hexValue(c);
            if (nibble < 0) {
                break;
            }
            if (high < 0) {
                high = nibble;
            } else {
                out.append((byte) ((high << 4) | nibble));
                high = -1;
            }
        }
        if (high >= 0) {
            out.append((byte) (high << 4));
        }
        return out.toByteArray();
    }

    private static String decodeTextString(byte[] bytes) {
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
        }
        if (looksLikeUtf16Be(bytes)) {
            return new String(bytes, StandardCharsets.UTF_16BE);
        }
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }

    private static boolean looksLikeUtf16Be(byte[] bytes) {
        if (bytes.length < 4 || (bytes.length & 1) != 0) {
            return false;
        }
        for (int i = 0; i < bytes.length; i += 2) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static String sanitizeDetail(String value) {
        StringBuilder out = new StringBuilder(Math.min(value.length(), 120));
        int limit = Math.min(value.length(), 120);
        for (int i = 0; i < limit; i++) {
            char c = value.charAt(i);
            out.append(c < 0x20 || c == 0x7F ? '?' : c);
        }
        return out.toString();
    }

    private static Map<String, int[]> parseDictionary(byte[] buf, int start, int end) {
        Map<String, int[]> entries = new HashMap<>();
        if (start < 0 || end > buf.length || end - start < 4
                || buf[start] != '<' || buf[start + 1] != '<') {
            return entries;
        }
        int limit = end;
        if (buf[end - 2] == '>' && buf[end - 1] == '>') {
            limit = end - 2;
        }
        int i = start + 2;
        while (i < limit && entries.size() < MAX_DICT_ENTRIES) {
            i = skipWsAndComments(buf, i, limit);
            if (i >= limit) {
                break;
            }
            if (buf[i] != '/') {
                i++;
                continue;
            }
            int nameStart = i + 1;
            int nameEnd = nameEnd(buf, nameStart, limit);
            if (nameEnd == nameStart) {
                i++;
                continue;
            }
            String key = decodeNameToken(buf, nameStart, nameEnd)
                    .text().toLowerCase(Locale.ROOT);
            int valueStart = skipWsAndComments(buf, nameEnd, limit);
            if (valueStart >= limit) {
                break;
            }
            int valueEnd = skipValue(buf, valueStart, limit);
            entries.put(key, new int[] {valueStart, valueEnd});
            i = valueEnd > i ? valueEnd : i + 1;
        }
        return entries;
    }

    private static int skipValue(byte[] buf, int pos, int end) {
        int i = skipWsAndComments(buf, pos, end);
        if (i >= end) {
            return end;
        }
        int c = buf[i] & 0xFF;
        if (c == '(') {
            return skipLiteralStringEnd(buf, i, end);
        }
        if (c == '<') {
            if (i + 1 < end && buf[i + 1] == '<') {
                return findDictEnd(buf, i, end);
            }
            return skipHexStringEnd(buf, i, end);
        }
        if (c == '[') {
            return skipArrayEnd(buf, i, end);
        }
        if (c == '/') {
            return nameEnd(buf, i + 1, end);
        }
        if (isRegular(c)) {
            int tokenEnd = i;
            while (tokenEnd < end && isRegular(buf[tokenEnd] & 0xFF)) {
                tokenEnd++;
            }
            if (isIntegerToken(buf, i, tokenEnd)) {
                int p = skipWsAndComments(buf, tokenEnd, end);
                if (p < end && isRegular(buf[p] & 0xFF)) {
                    int genEnd = p;
                    while (genEnd < end && isRegular(buf[genEnd] & 0xFF)) {
                        genEnd++;
                    }
                    if (isIntegerToken(buf, p, genEnd)) {
                        int q = skipWsAndComments(buf, genEnd, end);
                        if (q < end && buf[q] == 'R'
                                && !(q + 1 < end && isRegular(buf[q + 1] & 0xFF))) {
                            return q + 1;
                        }
                    }
                }
            }
            return tokenEnd;
        }
        return i + 1;
    }

    private static List<String> parseFilterList(byte[] buf, Map<String, int[]> entries) {
        int[] span = entries.get("filter");
        if (span == null) {
            return List.of();
        }
        int start = span[0];
        int end = span[1];
        int i = skipWsAndComments(buf, start, end);
        if (i >= end) {
            return List.of();
        }
        List<String> filters = new ArrayList<>();
        if (buf[i] == '/') {
            int nameEnd = nameEnd(buf, i + 1, end);
            filters.add(decodeNameToken(buf, i + 1, nameEnd)
                    .text().toLowerCase(Locale.ROOT));
            return filters;
        }
        if (buf[i] == '[') {
            i++;
            while (i < end) {
                i = skipWsAndComments(buf, i, end);
                if (i >= end || buf[i] == ']') {
                    break;
                }
                if (filters.size() >= MAX_FILTERS) {
                    filters.add("__cap_exceeded__");
                    break;
                }
                if (buf[i] == '/') {
                    int nameEnd = nameEnd(buf, i + 1, end);
                    filters.add(decodeNameToken(buf, i + 1, nameEnd)
                            .text().toLowerCase(Locale.ROOT));
                    i = nameEnd;
                } else {
                    int next = skipValue(buf, i, end);
                    i = next > i ? next : i + 1;
                }
            }
        }
        return filters;
    }

    private static int parseNumericEntry(byte[] buf, Map<String, int[]> entries, String key) {
        int[] span = entries.get(key);
        if (span == null) {
            return -1;
        }
        return parseSingleInt(buf, span[0], span[1]);
    }

    private static int parseSingleInt(byte[] buf, int start, int end) {
        int i = skipWsAndComments(buf, start, end);
        if (i >= end) {
            return -1;
        }
        boolean negative = false;
        if (buf[i] == '-') {
            negative = true;
            i++;
        } else if (buf[i] == '+') {
            i++;
        }
        int digits = 0;
        long value = 0L;
        while (i < end) {
            int c = buf[i] & 0xFF;
            if (c < '0' || c > '9') {
                break;
            }
            value = value * 10L + (long) (c - '0');
            if (value > Integer.MAX_VALUE) {
                return -1;
            }
            digits++;
            i++;
        }
        if (digits == 0) {
            return -1;
        }
        int remaining = skipWsAndComments(buf, i, end);
        if (remaining != end) {
            return -1;
        }
        int parsed = (int) value;
        return negative ? -parsed : parsed;
    }

    private static String parseSingleName(byte[] buf, int start, int end) {
        int i = skipWsAndComments(buf, start, end);
        if (i >= end || buf[i] != '/') {
            return null;
        }
        int nameEnd = nameEnd(buf, i + 1, end);
        int after = skipWsAndComments(buf, nameEnd, end);
        if (after != end) {
            return null;
        }
        return decodeNameToken(buf, i + 1, nameEnd).text().toLowerCase(Locale.ROOT);
    }

    private static int parseIndirectRefObjectNumber(byte[] buf, int start) {
        int i = skipWsAndComments(buf, start, buf.length);
        if (i >= buf.length) {
            return -1;
        }
        int numEnd = i;
        while (numEnd < buf.length && isRegular(buf[numEnd] & 0xFF)) {
            numEnd++;
        }
        int objectNumber = parseSingleInt(buf, i, numEnd);
        if (objectNumber < 0) {
            return -1;
        }
        int p = skipWsAndComments(buf, numEnd, buf.length);
        int genEnd = p;
        while (genEnd < buf.length && isRegular(buf[genEnd] & 0xFF)) {
            genEnd++;
        }
        if (parseSingleInt(buf, p, genEnd) < 0) {
            return -1;
        }
        int q = skipWsAndComments(buf, genEnd, buf.length);
        if (q < buf.length && buf[q] == 'R'
                && !(q + 1 < buf.length && isRegular(buf[q + 1] & 0xFF))) {
            return objectNumber;
        }
        return -1;
    }

    private static int[] findIndirectObjectDictionary(byte[] buf, int wantedObject) {
        int n = buf.length;
        for (int i = 0; i < n; i++) {
            if (buf[i] < '0' || buf[i] > '9') {
                continue;
            }
            if (i > 0 && isRegular(buf[i - 1] & 0xFF)) {
                continue;
            }
            int numEnd = i;
            while (numEnd < n && buf[numEnd] >= '0' && buf[numEnd] <= '9') {
                numEnd++;
            }
            int objectNumber = parseSingleInt(buf, i, numEnd);
            if (objectNumber != wantedObject) {
                i = numEnd - 1;
                continue;
            }
            int p = skipWsAndComments(buf, numEnd, n);
            int genEnd = p;
            while (genEnd < n && buf[genEnd] >= '0' && buf[genEnd] <= '9') {
                genEnd++;
            }
            if (genEnd == p) {
                continue;
            }
            int q = skipWsAndComments(buf, genEnd, n);
            if (q > n - 3 || !matchesAscii(buf, q, q + 3, "obj")) {
                continue;
            }
            if (q + 3 < n && isRegular(buf[q + 3] & 0xFF)) {
                continue;
            }
            int dictStart = skipWsAndComments(buf, q + 3, n);
            if (dictStart < n - 1 && buf[dictStart] == '<' && buf[dictStart + 1] == '<') {
                int dictEnd = findDictEnd(buf, dictStart, n);
                return new int[] {dictStart, dictEnd};
            }
        }
        return null;
    }

    private static int findDictEnd(byte[] buf, int start, int end) {
        int depth = 0;
        int i = start;
        while (i < end) {
            int c = buf[i] & 0xFF;
            if (c == '%') {
                i = skipLine(buf, i, end);
            } else if (c == '(') {
                i = skipLiteralStringEnd(buf, i, end);
            } else if (c == '<') {
                if (i + 1 < end && buf[i + 1] == '<') {
                    depth++;
                    i += 2;
                } else {
                    i = skipHexStringEnd(buf, i, end);
                }
            } else if (c == '>' && i + 1 < end && buf[i + 1] == '>') {
                depth--;
                i += 2;
                if (depth <= 0) {
                    return i;
                }
            } else {
                i++;
            }
        }
        return end;
    }

    private static int skipArrayEnd(byte[] buf, int start, int end) {
        int depth = 0;
        int i = start;
        while (i < end) {
            int c = buf[i] & 0xFF;
            switch (c) {
                case '%' -> i = skipLine(buf, i, end);
                case '(' -> i = skipLiteralStringEnd(buf, i, end);
                case '<' -> {
                    if (i + 1 < end && buf[i + 1] == '<') {
                        i = findDictEnd(buf, i, end);
                    } else {
                        i = skipHexStringEnd(buf, i, end);
                    }
                }
                case '[' -> {
                    depth++;
                    i++;
                }
                case ']' -> {
                    depth--;
                    i++;
                    if (depth <= 0) {
                        return i;
                    }
                }
                default -> i++;
            }
        }
        return end;
    }

    private static int skipLiteralStringEnd(byte[] buf, int start, int end) {
        int depth = 0;
        int i = start;
        while (i < end) {
            int c = buf[i++] & 0xFF;
            if (c == '\\') {
                if (i < end) {
                    int esc = buf[i++] & 0xFF;
                    if (esc == '\r' && i < end && buf[i] == '\n') {
                        i++;
                    }
                }
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth <= 0) {
                    return i;
                }
            }
        }
        return end;
    }

    private static int skipHexStringEnd(byte[] buf, int start, int end) {
        int i = start + 1;
        while (i < end) {
            if (buf[i] == '>') {
                return i + 1;
            }
            i++;
        }
        return end;
    }

    private static int skipWsAndComments(byte[] buf, int pos, int end) {
        int i = pos;
        while (i < end) {
            int c = buf[i] & 0xFF;
            if (isPdfWhitespace(c)) {
                i++;
            } else if (c == '%') {
                i = skipLine(buf, i, end);
            } else {
                break;
            }
        }
        return i;
    }

    private static int skipPdfWhitespace(byte[] buf, int pos, int end) {
        int i = pos;
        while (i < end && isPdfWhitespace(buf[i] & 0xFF)) {
            i++;
        }
        return i;
    }

    private static int skipLine(byte[] buf, int pos, int end) {
        int i = pos;
        while (i < end) {
            int c = buf[i] & 0xFF;
            if (c == '\r' || c == '\n') {
                break;
            }
            i++;
        }
        return i;
    }

    private static int nameEnd(byte[] buf, int start, int end) {
        int i = start;
        while (i < end) {
            int c = buf[i] & 0xFF;
            if (isPdfWhitespace(c) || isDelimiter(c)) {
                break;
            }
            i++;
        }
        return i;
    }

    private static boolean isIntegerToken(byte[] buf, int start, int end) {
        return parseSingleInt(buf, start, end) >= 0;
    }

    private static boolean matchesAscii(byte[] buf, int start, int end, String text) {
        if (end - start != text.length()) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if ((buf[start + i] & 0xFF) != (text.charAt(i) & 0xFF)) {
                return false;
            }
        }
        return true;
    }

    private static boolean matchesAt(byte[] buf, int pos, byte[] needle) {
        if (pos < 0 || pos > buf.length - needle.length) {
            return false;
        }
        for (int i = 0; i < needle.length; i++) {
            if (buf[pos + i] != needle[i]) {
                return false;
            }
        }
        return true;
    }

    private static int indexOf(byte[] buf, int from, int to, byte[] needle) {
        if (needle.length == 0 || from >= to) {
            return -1;
        }
        int limit = to - needle.length;
        for (int i = Math.max(0, from); i <= limit; i++) {
            boolean match = true;
            for (int j = 0; j < needle.length; j++) {
                if (buf[i + j] != needle[j]) {
                    match = false;
                    break;
                }
            }
            if (match) {
                return i;
            }
        }
        return -1;
    }

    private static int hexValue(int c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        if (c >= 'A' && c <= 'F') {
            return c - 'A' + 10;
        }
        return -1;
    }

    private static boolean isPdfWhitespace(int c) {
        return c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32;
    }

    private static boolean isPaddingWhitespace(int c) {
        return c == 9 || c == 10 || c == 12 || c == 13 || c == 32;
    }

    private static boolean isDelimiter(int c) {
        return c == '(' || c == ')' || c == '<' || c == '>' || c == '[' || c == ']'
                || c == '{' || c == '}' || c == '/' || c == '%';
    }

    private static boolean isRegular(int c) {
        return !isPdfWhitespace(c) && !isDelimiter(c);
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }
}
