package stirling.software.jpdfium.redact;

import org.w3c.dom.Document;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.InflaterInputStream;

/**
 * Pure-Java post-redaction leak auditor for PDF documents.
 *
 * <p>The auditor inspects raw PDF bytes without native dependencies. It parses
 * classic xref tables, xref streams, and the {@code /Prev} chain, then searches
 * all common leak vectors for forbidden literal terms or regular expressions:
 * page content streams, {@code /ActualText}, links, annotations, document
 * metadata, XMP, outline titles, AcroForm fields, structure tree text,
 * thumbnails, and previous incremental revisions.
 *
 * <p>Streams are decoded only for {@code FlateDecode}, {@code ASCIIHexDecode},
 * and {@code ASCII85Decode}; each stream is capped at 4 MiB and all decoded
 * output is capped at 64 MiB. Unsupported filters, encrypted documents, and
 * object streams are reported as uninspected and fail closed.
 */
public final class PdfRedactionLeakAuditor {

    /** Maximum decoded bytes accepted from a single stream. */
    public static final int MAX_STREAM_BYTES = 4 * 1024 * 1024;

    /** Maximum total decoded bytes accepted across one audit. */
    public static final int MAX_TOTAL_DECODED_BYTES = 64 * 1024 * 1024;

    private static final int MAX_INPUT_BYTES = 256 * 1024 * 1024;
    private static final int MAX_STRING_BYTES = 4 * 1024 * 1024;
    private static final int MAX_EVIDENCE_LENGTH = 120;
    private static final int MAX_DEPTH = 64;
    private static final int MAX_REF_DEPTH = 8;
    private static final int MAX_FINDINGS = 2000;
    private static final int MAX_ARRAY_ITEMS = 100_000;
    private static final int MAX_DICT_ENTRIES = 10_000;
    private static final int MAX_XREF_ENTRIES = 2_000_000;
    private static final int MAX_OBJECT_NUMBER = 10_000_000;
    private static final int MAX_VISITED = 200_000;
    private static final int MAX_XML_NODES = 500_000;
    private static final int MAX_XREF_SECTIONS = 64;

    private static final byte[] STREAM_END = ascii("endstream");

    private PdfRedactionLeakAuditor() {
        // Utility class.
    }

    /** Leak vectors inspected by the auditor. */
    public enum LeakVector {
        /** Text extracted from document pages via the native page handle. */
        PAGE_TEXT,
        /** Decoded page or form XObject content streams. */
        CONTENT_STREAM,
        /** {@code /ActualText} replacement strings. */
        ACTUAL_TEXT,
        /** Link annotation {@code /URI} actions, including {@code mailto:}. */
        LINK_URI,
        /** Annotation text such as {@code /Contents}, {@code /Subj}, and popups. */
        ANNOTATION,
        /** Document information dictionary values. */
        INFO_DICT,
        /** XMP metadata streams. */
        XMP_METADATA,
        /** Outline item titles. */
        OUTLINE_TITLE,
        /** AcroForm field names and values. */
        FORM_FIELD,
        /** Structure tree elements and text. */
        STRUCT_TREE,
        /** Pre-rendered {@code /Thumb} image present on a page or annotation. */
        THUMBNAIL_PRESENT,
        /** Forbidden content surviving in an earlier incremental revision. */
        INCREMENTAL_HISTORY,
        /** Encrypted document whose strings and streams were not inspected. */
        ENCRYPTED_UNINSPECTED,
        /** Object streams present; compressed objects were not inspected. */
        OBJSTM_UNINSPECTED
    }

    /** Severity assigned to a finding. */
    public enum Severity {
        /** A real leak or a condition that prevents complete inspection. */
        HIGH,
        /** A hardening warning such as a pre-rendered thumbnail. */
        WARNING
    }

    /**
     * Single leak finding.
     *
     * @param vector       leak vector that produced the finding
     * @param objectNumber PDF object number, or -1 when not tied to one object
     * @param termMatched  forbidden term, pattern, or marker that matched
     * @param evidence     short sanitized excerpt, never longer than 120 characters
     */
    public record LeakFinding(LeakVector vector, int objectNumber, String termMatched, String evidence) {

        public LeakFinding {
            Objects.requireNonNull(vector, "vector");
            termMatched = truncate(sanitizeInline(termMatched == null ? "" : termMatched));
            evidence = truncate(sanitizeInline(evidence == null ? "" : evidence));
        }

        /** Severity is derived from the vector; thumbnails are warnings. */
        public Severity severity() {
            return vector == LeakVector.THUMBNAIL_PRESENT ? Severity.WARNING : Severity.HIGH;
        }
    }

    /**
     * Result of a leak audit.
     *
     * <p>{@link #clean()} is true if and only if {@link #findings()} is empty.
     * Findings include fail-closed markers for encrypted or object-stream
     * content, and warnings for thumbnails. Use {@link #hasHighSeverityLeaks()}
     * to distinguish high-severity leaks from warning-only findings.
     *
     * @param clean            true when there are no findings
     * @param findings         immutable list of findings
     * @param checkedVectors   immutable set of vectors that were inspected
     * @param uninspectedVectors immutable set of vectors that could not be inspected
     */
    public record AuditReport(boolean clean, List<LeakFinding> findings,
                              Set<LeakVector> checkedVectors,
                              Set<LeakVector> uninspectedVectors) {

        public AuditReport {
            findings = findings == null ? List.of() : List.copyOf(findings);
            checkedVectors = copyVectorSet(checkedVectors);
            uninspectedVectors = copyVectorSet(uninspectedVectors);
            clean = findings.isEmpty();
        }

        /** Returns true if and only if there are no findings. */
        @Override
        public boolean clean() {
            return findings.isEmpty();
        }

        /** Returns true when at least one finding has {@link Severity#HIGH}. */
        public boolean hasHighSeverityLeaks() {
            for (LeakFinding finding : findings) {
                if (finding.severity() == Severity.HIGH) {
                    return true;
                }
            }
            return false;
        }

        /** Returns true when any vector could not be inspected. */
        public boolean hasUninspectedVectors() {
            return !uninspectedVectors.isEmpty();
        }
    }

    /**
     * Audits a PDF byte array for forbidden terms.
     *
     * @param pdfBytes       complete PDF document bytes
     * @param forbiddenTerms case-insensitive literal terms to search for
     * @return audit report
     */
    public static AuditReport audit(byte[] pdfBytes, Collection<String> forbiddenTerms) {
        return audit(pdfBytes, forbiddenTerms, List.of());
    }

    /**
     * Audits a PDF byte array for forbidden terms and regular expressions.
     *
     * @param pdfBytes         complete PDF document bytes
     * @param forbiddenTerms   case-insensitive literal terms to search for
     * @param forbiddenPatterns regular expressions to search for
     * @return audit report
     */
    public static AuditReport audit(byte[] pdfBytes, Collection<String> forbiddenTerms,
                                    Collection<Pattern> forbiddenPatterns) {
        Objects.requireNonNull(pdfBytes, "pdfBytes");
        if (pdfBytes.length > MAX_INPUT_BYTES) {
            throw new IllegalArgumentException("PDF exceeds maximum supported input size");
        }
        return execute(pdfBytes, forbiddenTerms, forbiddenPatterns, List.of(), false, 0);
    }

    /**
     * Audits a PDF file for forbidden terms.
     *
     * @param path           PDF file path
     * @param forbiddenTerms case-insensitive literal terms to search for
     * @return audit report
     */
    public static AuditReport audit(Path path, Collection<String> forbiddenTerms) {
        Objects.requireNonNull(path, "path");
        byte[] bytes = readBounded(path);
        return audit(bytes, forbiddenTerms);
    }

    /**
     * Audits an open document without closing or otherwise mutating it.
     *
     * <p>Extracted page text is checked against {@link LeakVector#PAGE_TEXT}.
     * Raw document bytes are obtained from {@link PdfDocument#sourceBytes()} or,
     * when unavailable, from {@link PdfDocument#saveBytes()}. If neither is
     * available, only page text is checked and the remaining vectors are marked
     * uninspected.
     *
     * @param document       open document to inspect
     * @param forbiddenTerms case-insensitive literal terms to search for
     * @return audit report
     */
    public static AuditReport audit(PdfDocument document, Collection<String> forbiddenTerms) {
        Objects.requireNonNull(document, "document");
        List<PageText> pageTexts = new ArrayList<>();
        int failures = 0;
        int pageCount = 0;
        try {
            pageCount = Math.max(0, document.pageCount());
        } catch (RuntimeException ex) {
            failures++;
        }
        for (int i = 0; i < pageCount; i++) {
            try (PdfPage page = document.page(i)) {
                String text = page.extractText();
                if (text != null) {
                    pageTexts.add(new PageText(i, text));
                }
            } catch (RuntimeException ex) {
                failures++;
            }
        }
        byte[] bytes = null;
        try {
            bytes = document.sourceBytes();
        } catch (RuntimeException ex) {
            bytes = null;
        }
        if (bytes == null) {
            try {
                bytes = document.saveBytes();
            } catch (RuntimeException ex) {
                bytes = null;
            }
        }
        if (bytes != null && bytes.length > MAX_INPUT_BYTES) {
            throw new IllegalArgumentException("PDF exceeds maximum supported input size");
        }
        return execute(bytes, forbiddenTerms, List.of(), pageTexts, true, failures);
    }

    private static byte[] readBounded(Path path) {
        try (InputStream in = Files.newInputStream(path)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            long total = 0;
            int read;
            while ((read = in.read(buf)) != -1) {
                total += read;
                if (total > MAX_INPUT_BYTES) {
                    throw new IOException("PDF exceeds maximum supported input size");
                }
                out.write(buf, 0, read);
            }
            return out.toByteArray();
        } catch (IOException ex) {
            throw new UncheckedIOException("Unable to read PDF: " + path, ex);
        }
    }

    private static AuditReport execute(byte[] pdf, Collection<String> forbiddenTerms,
                                       Collection<Pattern> forbiddenPatterns,
                                       List<PageText> pageTexts, boolean pageTextChecked,
                                       int pageTextFailures) {
        AuditContext ctx = new AuditContext(buildSpecs(forbiddenTerms, forbiddenPatterns));
        if (pdf != null) {
            new Auditor(ctx, pdf).run();
        } else {
            ctx.markUninspected(LeakVector.CONTENT_STREAM);
            ctx.markUninspected(LeakVector.ACTUAL_TEXT);
            ctx.markUninspected(LeakVector.LINK_URI);
            ctx.markUninspected(LeakVector.ANNOTATION);
            ctx.markUninspected(LeakVector.INFO_DICT);
            ctx.markUninspected(LeakVector.XMP_METADATA);
            ctx.markUninspected(LeakVector.OUTLINE_TITLE);
            ctx.markUninspected(LeakVector.FORM_FIELD);
            ctx.markUninspected(LeakVector.STRUCT_TREE);
            ctx.markUninspected(LeakVector.THUMBNAIL_PRESENT);
            ctx.markUninspected(LeakVector.INCREMENTAL_HISTORY);
        }
        if (pageTextChecked) {
            ctx.markChecked(LeakVector.PAGE_TEXT);
        }
        if (pageTextFailures > 0) {
            ctx.markUninspected(LeakVector.PAGE_TEXT);
            ctx.addFinding(LeakVector.PAGE_TEXT, -1, "",
                    pageTextFailures + " page(s) could not have text extracted");
        }
        for (PageText pageText : pageTexts) {
            checkPlainText(ctx, LeakVector.PAGE_TEXT, -1, pageText.text(),
                    "page " + pageText.pageIndex() + " text");
        }
        return ctx.toReport();
    }

    private record PageText(int pageIndex, String text) {
    }

    private static Set<LeakVector> copyVectorSet(Set<LeakVector> source) {
        EnumSet<LeakVector> copy = EnumSet.noneOf(LeakVector.class);
        if (source != null) {
            copy.addAll(source);
        }
        return Collections.unmodifiableSet(copy);
    }

    private record MatchSpec(String label, String literalLower, Pattern pattern) {

        static MatchSpec literal(String term) {
            return new MatchSpec(term, term.toLowerCase(Locale.ROOT), null);
        }

        static MatchSpec regex(Pattern pattern) {
            return new MatchSpec(pattern.pattern(), null, pattern);
        }

        boolean isRegex() {
            return pattern != null;
        }
    }

    private static List<MatchSpec> buildSpecs(Collection<String> terms, Collection<Pattern> patterns) {
        List<MatchSpec> specs = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (terms != null) {
            for (String term : terms) {
                if (term == null) {
                    continue;
                }
                String trimmed = term.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                String lower = trimmed.toLowerCase(Locale.ROOT);
                if (seen.add("L:" + lower)) {
                    specs.add(MatchSpec.literal(trimmed));
                }
            }
        }
        if (patterns != null) {
            for (Pattern pattern : patterns) {
                if (pattern == null || pattern.pattern().isEmpty()) {
                    continue;
                }
                if (seen.add("R:" + pattern.pattern())) {
                    specs.add(MatchSpec.regex(pattern));
                }
            }
        }
        return List.copyOf(specs);
    }

    private static final class AuditContext {

        private final List<MatchSpec> specs;
        private final List<LeakFinding> findings = new ArrayList<>();
        private final Set<LeakVector> checked = EnumSet.noneOf(LeakVector.class);
        private final Set<LeakVector> uninspected = EnumSet.noneOf(LeakVector.class);
        private final Set<String> findingKeys = new HashSet<>();
        private final Set<String> historyTerms = new HashSet<>();
        private long decodedBudget = MAX_TOTAL_DECODED_BYTES;

        AuditContext(List<MatchSpec> specs) {
            this.specs = specs;
        }

        List<MatchSpec> specs() {
            return specs;
        }

        void markChecked(LeakVector vector) {
            checked.add(vector);
        }

        void markUninspected(LeakVector vector) {
            uninspected.add(vector);
        }

        boolean hasHistoryTerm(String label) {
            return historyTerms.contains(label);
        }

        void addFinding(LeakVector vector, int objectNumber, String term, String evidence) {
            if (findings.size() >= MAX_FINDINGS) {
                return;
            }
            LeakFinding finding = new LeakFinding(vector, objectNumber, term, evidence);
            String key = finding.vector() + "|" + finding.objectNumber() + "|"
                    + finding.termMatched() + "|"
                    + (finding.vector() == LeakVector.INCREMENTAL_HISTORY ? "" : finding.evidence());
            if (findingKeys.add(key)) {
                findings.add(finding);
                if (vector == LeakVector.INCREMENTAL_HISTORY && !finding.termMatched().isEmpty()) {
                    historyTerms.add(finding.termMatched());
                }
            }
        }

        long consumeDecoded(long size) {
            if (size < 0 || size > MAX_STREAM_BYTES) {
                throw new PdfStreamException("decoded stream exceeds 4 MiB limit");
            }
            if (size > decodedBudget) {
                throw new PdfStreamException("total decoded stream budget exceeded");
            }
            decodedBudget -= size;
            return size;
        }

        AuditReport toReport() {
            return new AuditReport(findings.isEmpty(), findings, checked, uninspected);
        }
    }

    private static void checkPlainText(AuditContext ctx, LeakVector vector, int objectNumber,
                                       String text, String label) {
        if (text == null || text.isEmpty()) {
            return;
        }
        List<String> candidates = new ArrayList<>(2);
        candidates.add(text);
        String percent = percentDecodeIfNeeded(text);
        if (percent != null && !percent.equals(text)) {
            candidates.add(percent);
        }
        checkCandidates(ctx, vector, objectNumber, candidates, label);
    }

    private static void checkPdfString(AuditContext ctx, LeakVector vector, int objectNumber,
                                       PdfString value, String label) {
        checkCandidates(ctx, vector, objectNumber, stringCandidates(value.bytes()), label);
    }

    private static void checkCandidates(AuditContext ctx, LeakVector vector, int objectNumber,
                                        List<String> candidates, String label) {
        for (MatchSpec spec : ctx.specs()) {
            MatchHit hit = findHit(spec, candidates);
            if (hit != null) {
                String evidence = label + ": " + snippet(hit.candidate(), hit.start(), hit.end());
                ctx.addFinding(vector, objectNumber, spec.label(), evidence);
            }
        }
    }

    private static MatchHit findHit(MatchSpec spec, List<String> candidates) {
        for (String candidate : candidates) {
            if (candidate == null || candidate.isEmpty()) {
                continue;
            }
            if (spec.isRegex()) {
                Matcher matcher = spec.pattern().matcher(candidate);
                if (matcher.find()) {
                    return new MatchHit(matcher.start(), matcher.end(), candidate);
                }
            } else {
                String lower = candidate.toLowerCase(Locale.ROOT);
                int index = lower.indexOf(spec.literalLower());
                if (index >= 0) {
                    int end = Math.min(candidate.length(), index + spec.literalLower().length());
                    return new MatchHit(index, end, candidate);
                }
            }
        }
        return null;
    }

    private record MatchHit(int start, int end, String candidate) {
    }

    private static List<String> stringCandidates(byte[] bytes) {
        Set<String> out = new LinkedHashSet<>();
        int start = 0;
        int length = bytes.length;
        if (length >= 2) {
            int b0 = bytes[0] & 0xFF;
            int b1 = bytes[1] & 0xFF;
            if (b0 == 0xFE && b1 == 0xFF) {
                addUtf16Candidate(out, bytes, 2, length - 2, StandardCharsets.UTF_16BE);
                start = 2;
            } else if (b0 == 0xFF && b1 == 0xFE) {
                addUtf16Candidate(out, bytes, 2, length - 2, StandardCharsets.UTF_16LE);
                start = 2;
            }
        }
        if (start == 0) {
            out.add(new String(bytes, StandardCharsets.ISO_8859_1));
            out.add(new String(bytes, StandardCharsets.UTF_8));
            if (length >= 2 && length % 2 == 0 && looksLikeUtf16(bytes)) {
                addUtf16Candidate(out, bytes, 0, length, StandardCharsets.UTF_16BE);
                addUtf16Candidate(out, bytes, 0, length, StandardCharsets.UTF_16LE);
            }
        } else if (length == 2) {
            out.add("");
        }
        List<String> candidates = new ArrayList<>(out.size() + 1);
        for (String candidate : out) {
            candidates.add(candidate);
            String percent = percentDecodeIfNeeded(candidate);
            if (percent != null && !percent.equals(candidate)) {
                candidates.add(percent);
            }
        }
        return candidates;
    }

    private static void addUtf16Candidate(Set<String> out, byte[] bytes, int offset, int length,
                                          java.nio.charset.Charset charset) {
        String decoded = new String(bytes, offset, length, charset);
        if (!decoded.isEmpty() && decoded.charAt(0) == '\uFEFF') {
            decoded = decoded.substring(1);
        }
        out.add(decoded);
    }

    private static boolean looksLikeUtf16(byte[] bytes) {
        int zeroOdd = 0;
        int zeroEven = 0;
        int half = bytes.length / 2;
        for (int i = 0; i + 1 < bytes.length; i += 2) {
            if (bytes[i] == 0) {
                zeroEven++;
            }
            if (bytes[i + 1] == 0) {
                zeroOdd++;
            }
        }
        return zeroEven > half / 2 || zeroOdd > half / 2;
    }

    private static String percentDecodeIfNeeded(String text) {
        if (text.indexOf('%') < 0) {
            return null;
        }
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '%' && i + 2 < text.length()) {
                int hi = hexValue(text.charAt(i + 1));
                int lo = hexValue(text.charAt(i + 2));
                if (hi >= 0 && lo >= 0) {
                    out.append((char) ((hi << 4) | lo));
                    i += 3;
                    continue;
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static String snippet(String candidate, int start, int end) {
        int length = candidate.length();
        int matchStart = Math.max(0, Math.min(start, length));
        int matchEnd = Math.max(matchStart, Math.min(end, length));
        int from = Math.max(0, matchStart - 40);
        int to = Math.min(length, matchEnd + 40);
        String core = candidate.substring(from, to);
        String clean = sanitizeInline(core);
        if (from > 0) {
            clean = "..." + clean;
        }
        if (to < length) {
            clean = clean + "...";
        }
        return clean;
    }

    private static String sanitizeInline(String text) {
        StringBuilder out = new StringBuilder(Math.min(text.length(), MAX_EVIDENCE_LENGTH + 16));
        boolean lastSpace = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                if (!lastSpace && out.length() > 0) {
                    out.append(' ');
                    lastSpace = true;
                }
            } else {
                out.append(c);
                lastSpace = false;
            }
        }
        return out.toString().trim();
    }

    private static String truncate(String text) {
        if (text.length() <= MAX_EVIDENCE_LENGTH) {
            return text;
        }
        int end = MAX_EVIDENCE_LENGTH;
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }

    private static byte[] ascii(String value) {
        return value.getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] readSlice(PdfStream stream) {
        if (stream.dataLength() > MAX_STREAM_BYTES) {
            throw new PdfStreamException("stream exceeds 4 MiB limit");
        }
        return Arrays.copyOfRange(stream.source(), stream.dataOffset(),
                stream.dataOffset() + stream.dataLength());
    }

    private static byte[] decodeStream(AuditContext ctx, PdfStream stream) {
        List<String> filters = new ArrayList<>();
        collectFilters(stream.dict().get("Filter"), filters);
        byte[] data = readSlice(stream);
        for (String filter : filters) {
            data = switch (filter) {
                case "FlateDecode", "Fl" -> inflateBounded(data);
                case "ASCIIHexDecode", "AHx" -> asciiHexDecode(data);
                case "ASCII85Decode", "A85" -> ascii85Decode(data);
                default -> throw new PdfStreamException("unsupported filter: " + filter);
            };
            if (data.length > MAX_STREAM_BYTES) {
                throw new PdfStreamException("decoded stream exceeds 4 MiB limit");
            }
        }
        ctx.consumeDecoded(data.length);
        return data;
    }

    private static void collectFilters(Object filterValue, List<String> out) {
        if (filterValue == null) {
            return;
        }
        if (filterValue instanceof PdfName name) {
            out.add(name.value());
        } else if (filterValue instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof PdfName name)) {
                    throw new PdfStreamException("unsupported stream filter entry");
                }
                out.add(name.value());
            }
        } else {
            throw new PdfStreamException("unsupported or indirect stream filter");
        }
        if (out.size() > 8) {
            throw new PdfStreamException("too many stream filters");
        }
    }

    private static byte[] inflateBounded(byte[] input) {
        try (InflaterInputStream in = new InflaterInputStream(new ByteArrayInputStream(input))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(input.length, 8192));
            byte[] buf = new byte[8192];
            int read;
            while ((read = in.read(buf)) != -1) {
                if (out.size() + read > MAX_STREAM_BYTES) {
                    throw new PdfStreamException("inflated stream exceeds 4 MiB limit");
                }
                out.write(buf, 0, read);
            }
            return out.toByteArray();
        } catch (IOException ex) {
            throw new PdfStreamException("invalid FlateDecode stream");
        }
    }

    private static byte[] asciiHexDecode(byte[] input) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int high = -1;
        for (int i = 0; i < input.length; i++) {
            int b = input[i] & 0xFF;
            if (b == '>') {
                break;
            }
            if (isWhitespaceByte(b)) {
                continue;
            }
            int value = hexValue(b);
            if (value < 0) {
                throw new PdfStreamException("invalid ASCIIHexDecode data");
            }
            if (high < 0) {
                high = value;
            } else {
                out.write((high << 4) | value);
                if (out.size() > MAX_STREAM_BYTES) {
                    throw new PdfStreamException("ASCIIHexDecode stream exceeds 4 MiB limit");
                }
                high = -1;
            }
        }
        if (high >= 0) {
            out.write(high << 4);
        }
        return out.toByteArray();
    }

    private static byte[] ascii85Decode(byte[] input) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int[] group = new int[5];
        int count = 0;
        int i = 0;
        while (i < input.length && isWhitespaceByte(input[i] & 0xFF)) {
            i++;
        }
        if (i + 1 < input.length && input[i] == '<' && input[i + 1] == '~') {
            i += 2;
        }
        while (i < input.length) {
            int b = input[i++] & 0xFF;
            if (isWhitespaceByte(b)) {
                continue;
            }
            if (b == '~') {
                break;
            }
            if (b == 'z' && count == 0) {
                writeAsc85Bytes(out, 0L, 4);
                continue;
            }
            if (b < 33 || b > 117) {
                throw new PdfStreamException("invalid ASCII85Decode data");
            }
            group[count++] = b - 33;
            if (count == 5) {
                long value = 0;
                for (int j = 0; j < 5; j++) {
                    value = value * 85 + group[j];
                }
                if (value > 0xFFFFFFFFL) {
                    throw new PdfStreamException("invalid ASCII85Decode group");
                }
                writeAsc85Bytes(out, value, 4);
                count = 0;
            }
        }
        if (count > 0) {
            if (count == 1) {
                throw new PdfStreamException("invalid ASCII85Decode final group");
            }
            for (int j = count; j < 5; j++) {
                group[j] = 84;
            }
            long value = 0;
            for (int j = 0; j < 5; j++) {
                value = value * 85 + group[j];
            }
            writeAsc85Bytes(out, value, count - 1);
        }
        return out.toByteArray();
    }

    private static void writeAsc85Bytes(ByteArrayOutputStream out, long value, int bytes) {
        if (out.size() + bytes > MAX_STREAM_BYTES) {
            throw new PdfStreamException("ASCII85Decode stream exceeds 4 MiB limit");
        }
        for (int shift = 24; shift >= 0 && bytes > 0; shift -= 8, bytes--) {
            out.write((int) ((value >>> shift) & 0xFF));
        }
    }

    private static int hexValue(int b) {
        if (b >= '0' && b <= '9') {
            return b - '0';
        }
        if (b >= 'A' && b <= 'F') {
            return b - 'A' + 10;
        }
        if (b >= 'a' && b <= 'f') {
            return b - 'a' + 10;
        }
        return -1;
    }

    private static boolean isWhitespaceByte(int b) {
        return b == 0 || b == 9 || b == 10 || b == 12 || b == 13 || b == 32;
    }

    private static boolean isDelimiterByte(int b) {
        return b == '(' || b == ')' || b == '<' || b == '>' || b == '['
                || b == ']' || b == '{' || b == '}' || b == '/' || b == '%';
    }

    private static boolean isTokenBoundary(byte[] data, int index) {
        if (index < 0 || index >= data.length) {
            return true;
        }
        int b = data[index] & 0xFF;
        return isWhitespaceByte(b) || isDelimiterByte(b);
    }

    private static int indexOf(byte[] data, byte[] needle, int from) {
        if (needle.length == 0 || from < 0 || from > data.length - needle.length) {
            return -1;
        }
        int limit = data.length - needle.length;
        for (int i = from; i <= limit; i++) {
            boolean match = true;
            for (int j = 0; j < needle.length; j++) {
                if (data[i + j] != needle[j]) {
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

    private static int lastIndexOf(byte[] data, byte[] needle, int from) {
        if (needle.length == 0) {
            return -1;
        }
        int start = Math.min(from, data.length - needle.length);
        for (int i = start; i >= 0; i--) {
            boolean match = true;
            for (int j = 0; j < needle.length; j++) {
                if (data[i + j] != needle[j]) {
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

    private static int indexOfIgnoreCase(byte[] data, int from, int to, byte[] needle) {
        if (needle.length == 0 || to - from < needle.length) {
            return -1;
        }
        int limit = to - needle.length;
        for (int i = from; i <= limit; i++) {
            int j = 0;
            while (j < needle.length
                    && asciiLower(data[i + j] & 0xFF) == asciiLower(needle[j] & 0xFF)) {
                j++;
            }
            if (j == needle.length) {
                return i;
            }
        }
        return -1;
    }

    private static int asciiLower(int b) {
        return b >= 'A' && b <= 'Z' ? b + 32 : b;
    }

    private static boolean containsToken(byte[] data, String token) {
        byte[] needle = ascii(token);
        int from = 0;
        while (from <= data.length - needle.length) {
            int index = indexOf(data, needle, from);
            if (index < 0) {
                return false;
            }
            if (isTokenBoundary(data, index + needle.length)) {
                return true;
            }
            from = index + 1;
        }
        return false;
    }

    private static boolean isIntegerString(String token) {
        if (token == null || token.isEmpty()) {
            return false;
        }
        int start = token.charAt(0) == '+' || token.charAt(0) == '-' ? 1 : 0;
        if (start == token.length()) {
            return false;
        }
        for (int i = start; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static boolean looksNumeric(String token) {
        if (token.isEmpty()) {
            return false;
        }
        boolean digit = false;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c >= '0' && c <= '9') {
                digit = true;
            } else if (c != '+' && c != '-' && c != '.' && c != 'e' && c != 'E') {
                return false;
            }
        }
        return digit;
    }

    private record PdfName(String value) {
    }

    private static final class PdfString {
        private final byte[] bytes;

        PdfString(byte[] bytes) {
            this.bytes = bytes;
        }

        byte[] bytes() {
            return bytes;
        }
    }

    private enum PdfNull {
        INSTANCE
    }

    private record PdfRef(int number, int generation) {
    }

    private static final class PdfDict {
        private final Map<String, Object> entries = new LinkedHashMap<>();

        void put(String key, Object value) {
            entries.put(key, value);
        }

        Object get(String key) {
            return entries.get(key);
        }

        boolean containsKey(String key) {
            return entries.containsKey(key);
        }

        Set<Map.Entry<String, Object>> entrySet() {
            return entries.entrySet();
        }

        int size() {
            return entries.size();
        }
    }

    private static final class PdfStream {
        private final PdfDict dict;
        private final byte[] source;
        private final int dataOffset;
        private final int dataLength;

        PdfStream(PdfDict dict, byte[] source, int dataOffset, int dataLength) {
            this.dict = dict;
            this.source = source;
            this.dataOffset = dataOffset;
            this.dataLength = dataLength;
        }

        PdfDict dict() {
            return dict;
        }

        byte[] source() {
            return source;
        }

        int dataOffset() {
            return dataOffset;
        }

        int dataLength() {
            return dataLength;
        }
    }

    private record ParsedObject(int number, int generation, Object value) {
    }

    private record XEntry(int offset, int generation, boolean inUse, boolean compressed) {
    }

    private record XrefSection(Map<Integer, XEntry> entries, PdfDict trailer) {
    }

    private static final class PdfParseFailure extends RuntimeException {
        private static final long serialVersionUID = 1L;

        PdfParseFailure(String message) {
            super(message);
        }
    }

    private static final class PdfStreamException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        PdfStreamException(String message) {
            super(message);
        }
    }

    private static final class ParsedPdf {
        private final byte[] data;
        private final int end;
        private int pos;
        private int depth;

        ParsedPdf(byte[] data, int pos, int end) {
            this.data = data;
            this.pos = Math.max(0, Math.min(pos, data.length));
            this.end = Math.max(this.pos, Math.min(end, data.length));
        }

        boolean atEnd() {
            return pos >= end;
        }

        int position() {
            return pos;
        }

        int peekRaw() {
            return pos < end ? data[pos] & 0xFF : -1;
        }

        void advanceRaw(int count) {
            pos = Math.min(end, pos + count);
        }

        boolean nextIsDictStart() {
            return pos + 1 < end && data[pos] == '<' && data[pos + 1] == '<';
        }

        void skipWhitespace() {
            while (pos < end) {
                int b = data[pos] & 0xFF;
                if (isWhitespaceByte(b)) {
                    pos++;
                } else if (b == '%') {
                    while (pos < end && data[pos] != '\n' && data[pos] != '\r') {
                        pos++;
                    }
                } else {
                    break;
                }
            }
        }

        void skipWhitespaceSpacesOnly() {
            while (pos < end && (data[pos] == ' ' || data[pos] == '\t')) {
                pos++;
            }
        }

        boolean startsWithLiteral(String literal) {
            byte[] needle = ascii(literal);
            if (pos + needle.length > end) {
                return false;
            }
            for (int i = 0; i < needle.length; i++) {
                if (data[pos + i] != needle[i]) {
                    return false;
                }
            }
            return true;
        }

        boolean tryConsumeKeyword(String keyword) {
            skipWhitespace();
            if (!startsWithLiteral(keyword)) {
                return false;
            }
            int after = pos + keyword.length();
            if (!isTokenBoundary(data, after)) {
                return false;
            }
            pos = after;
            return true;
        }

        long readLongToken() {
            skipWhitespace();
            int start = pos;
            if (pos < end && (data[pos] == '+' || data[pos] == '-')) {
                pos++;
            }
            while (pos < end && data[pos] >= '0' && data[pos] <= '9') {
                pos++;
            }
            if (pos == start || pos - start > 24) {
                throw new PdfParseFailure("expected integer");
            }
            String token = new String(data, start, pos - start, StandardCharsets.US_ASCII);
            try {
                return Long.parseLong(token);
            } catch (NumberFormatException ex) {
                throw new PdfParseFailure("invalid integer");
            }
        }

        int readByteToken() {
            if (pos >= end) {
                throw new PdfParseFailure("unexpected end of data");
            }
            return data[pos++] & 0xFF;
        }

        Object parseValue() {
            skipWhitespace();
            if (pos >= end) {
                throw new PdfParseFailure("unexpected end of data");
            }
            if (++depth > MAX_DEPTH) {
                depth--;
                throw new PdfParseFailure("maximum nesting depth exceeded");
            }
            try {
                int b = data[pos] & 0xFF;
                return switch (b) {
                    case '(' -> parseLiteralString();
                    case '<' -> nextIsDictStart() ? parseDictionary() : parseHexString();
                    case '[' -> parseArray();
                    case '/' -> parseName();
                    default -> parseKeywordOrNumber();
                };
            } finally {
                depth--;
            }
        }

        PdfString parseLiteralString() {
            if (pos >= end || data[pos] != '(') {
                throw new PdfParseFailure("expected literal string");
            }
            pos++;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int nesting = 1;
            while (pos < end) {
                int b = data[pos++] & 0xFF;
                if (b == '(') {
                    nesting++;
                    appendStringByte(out, b);
                } else if (b == ')') {
                    nesting--;
                    if (nesting == 0) {
                        return new PdfString(out.toByteArray());
                    }
                    appendStringByte(out, b);
                } else if (b == '\\') {
                    if (pos >= end) {
                        break;
                    }
                    int escaped = data[pos++] & 0xFF;
                    switch (escaped) {
                        case 'n' -> appendStringByte(out, '\n');
                        case 'r' -> appendStringByte(out, '\r');
                        case 't' -> appendStringByte(out, '\t');
                        case 'b' -> appendStringByte(out, '\b');
                        case 'f' -> appendStringByte(out, '\f');
                        case '(' -> appendStringByte(out, '(');
                        case ')' -> appendStringByte(out, ')');
                        case '\\' -> appendStringByte(out, '\\');
                        case '\r' -> {
                            if (pos < end && data[pos] == '\n') {
                                pos++;
                            }
                        }
                        case '\n' -> {
                            // Line continuation.
                        }
                        default -> {
                            if (escaped >= '0' && escaped <= '7') {
                                int value = escaped - '0';
                                for (int k = 0; k < 2 && pos < end; k++) {
                                    int digit = data[pos] & 0xFF;
                                    if (digit < '0' || digit > '7') {
                                        break;
                                    }
                                    value = value * 8 + (digit - '0');
                                    pos++;
                                }
                                appendStringByte(out, value & 0xFF);
                            } else {
                                appendStringByte(out, escaped);
                            }
                        }
                    }
                } else if (b == '\r') {
                    if (pos < end && data[pos] == '\n') {
                        pos++;
                    }
                    appendStringByte(out, '\n');
                } else {
                    appendStringByte(out, b);
                }
            }
            throw new PdfParseFailure("unterminated literal string");
        }

        PdfString parseHexString() {
            if (pos >= end || data[pos] != '<') {
                throw new PdfParseFailure("expected hex string");
            }
            pos++;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int high = -1;
            while (pos < end) {
                int b = data[pos++] & 0xFF;
                if (b == '>') {
                    if (high >= 0) {
                        appendStringByte(out, high << 4);
                    }
                    return new PdfString(out.toByteArray());
                }
                if (isWhitespaceByte(b)) {
                    continue;
                }
                int value = hexValue(b);
                if (value < 0) {
                    throw new PdfParseFailure("invalid hex string");
                }
                if (high < 0) {
                    high = value;
                } else {
                    appendStringByte(out, (high << 4) | value);
                    high = -1;
                }
            }
            throw new PdfParseFailure("unterminated hex string");
        }

        PdfName parseName() {
            if (pos >= end || data[pos] != '/') {
                throw new PdfParseFailure("expected name");
            }
            pos++;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            while (pos < end) {
                int b = data[pos] & 0xFF;
                if (isWhitespaceByte(b) || isDelimiterByte(b)) {
                    break;
                }
                pos++;
                if (b == '#' && pos + 1 < end) {
                    int hi = hexValue(data[pos] & 0xFF);
                    int lo = hexValue(data[pos + 1] & 0xFF);
                    if (hi >= 0 && lo >= 0) {
                        appendStringByte(out, (hi << 4) | lo);
                        pos += 2;
                        continue;
                    }
                }
                appendStringByte(out, b);
            }
            return new PdfName(new String(out.toByteArray(), StandardCharsets.ISO_8859_1));
        }

        PdfDict parseDictionary() {
            if (!nextIsDictStart()) {
                throw new PdfParseFailure("expected dictionary");
            }
            pos += 2;
            PdfDict dict = new PdfDict();
            while (true) {
                skipWhitespace();
                if (pos >= end) {
                    throw new PdfParseFailure("unterminated dictionary");
                }
                if (data[pos] == '>' && pos + 1 < end && data[pos + 1] == '>') {
                    pos += 2;
                    return dict;
                }
                if (data[pos] != '/') {
                    throw new PdfParseFailure("dictionary key must be a name");
                }
                PdfName key = parseName();
                if (dict.size() >= MAX_DICT_ENTRIES) {
                    throw new PdfParseFailure("dictionary too large");
                }
                Object value = parseValue();
                dict.put(key.value(), value);
            }
        }

        List<Object> parseArray() {
            if (pos >= end || data[pos] != '[') {
                throw new PdfParseFailure("expected array");
            }
            pos++;
            List<Object> list = new ArrayList<>();
            while (true) {
                skipWhitespace();
                if (pos >= end) {
                    throw new PdfParseFailure("unterminated array");
                }
                if (data[pos] == ']') {
                    pos++;
                    return list;
                }
                if (list.size() >= MAX_ARRAY_ITEMS) {
                    throw new PdfParseFailure("array too large");
                }
                list.add(parseValue());
            }
        }

        private Object parseKeywordOrNumber() {
            String token = readRegularToken();
            if (token.isEmpty()) {
                throw new PdfParseFailure("unexpected token");
            }
            return switch (token) {
                case "true" -> true;
                case "false" -> false;
                case "null" -> PdfNull.INSTANCE;
                default -> parseNumberOrReference(token);
            };
        }

        private Object parseNumberOrReference(String token) {
            if (!looksNumeric(token)) {
                return token;
            }
            if (isIntegerString(token)) {
                long firstValue;
                try {
                    firstValue = Long.parseLong(token);
                } catch (NumberFormatException ex) {
                    throw new PdfParseFailure("invalid integer");
                }
                int saved = pos;
                skipWhitespace();
                if (pos < end && (data[pos] == '+' || data[pos] == '-'
                        || (data[pos] >= '0' && data[pos] <= '9'))) {
                    String secondToken = tryReadRegularToken();
                    if (isIntegerString(secondToken)) {
                        skipWhitespace();
                        if (pos < end && data[pos] == 'R' && isTokenBoundary(data, pos + 1)) {
                            pos++;
                            try {
                                long gen = Long.parseLong(secondToken);
                                if (firstValue >= 0 && firstValue <= Integer.MAX_VALUE
                                        && gen >= 0 && gen <= 65535) {
                                    return new PdfRef((int) firstValue, (int) gen);
                                }
                            } catch (NumberFormatException ex) {
                                throw new PdfParseFailure("invalid reference");
                            }
                        }
                    }
                }
                pos = saved;
                return firstValue;
            }
            try {
                return Double.parseDouble(token);
            } catch (NumberFormatException ex) {
                throw new PdfParseFailure("invalid number");
            }
        }

        private String readRegularToken() {
            skipWhitespace();
            return tryReadRegularToken();
        }

        private String tryReadRegularToken() {
            int start = pos;
            while (pos < end) {
                int b = data[pos] & 0xFF;
                if (isWhitespaceByte(b) || isDelimiterByte(b)) {
                    break;
                }
                pos++;
            }
            return new String(data, start, pos - start, StandardCharsets.ISO_8859_1);
        }

        private static void appendStringByte(ByteArrayOutputStream out, int value) {
            if (out.size() >= MAX_STRING_BYTES) {
                throw new PdfParseFailure("string exceeds size limit");
            }
            out.write(value & 0xFF);
        }
    }

    private static ParsedObject parseIndirectObject(byte[] pdf, int offset) {
        if (offset < 0 || offset >= pdf.length) {
            throw new PdfParseFailure("object offset out of range");
        }
        ParsedPdf parser = new ParsedPdf(pdf, offset, pdf.length);
        long number = parser.readLongToken();
        long generation = parser.readLongToken();
        if (!parser.tryConsumeKeyword("obj")) {
            throw new PdfParseFailure("missing obj keyword");
        }
        Object value = parser.parseValue();
        parser.skipWhitespace();
        if (value instanceof PdfDict dict && parser.tryConsumeKeyword("stream")) {
            parser.skipWhitespaceSpacesOnly();
            if (parser.peekRaw() == '\r') {
                parser.advanceRaw(1);
            }
            if (parser.peekRaw() == '\n') {
                parser.advanceRaw(1);
            }
            int dataStart = parser.position();
            int dataLength = findStreamLength(pdf, dict, dataStart);
            value = new PdfStream(dict, pdf, dataStart, dataLength);
        }
        if (number < 0 || number > Integer.MAX_VALUE) {
            throw new PdfParseFailure("invalid object number");
        }
        return new ParsedObject((int) number, (int) Math.max(0, Math.min(generation, 65535)),
                value);
    }

    private static int findStreamLength(byte[] pdf, PdfDict dict, int dataStart) {
        long declared = asLong(dict.get("Length"), -1);
        if (declared >= 0 && declared <= Integer.MAX_VALUE
                && dataStart + declared <= pdf.length) {
            int after = (int) (dataStart + declared);
            int check = after;
            while (check < pdf.length && isWhitespaceByte(pdf[check] & 0xFF)) {
                check++;
            }
            if (check + STREAM_END.length <= pdf.length
                    && indexOf(pdf, STREAM_END, check) == check) {
                return (int) declared;
            }
        }
        int found = indexOf(pdf, STREAM_END, dataStart);
        if (found < 0) {
            throw new PdfParseFailure("unterminated stream");
        }
        int dataEnd = found;
        if (dataEnd > dataStart && pdf[dataEnd - 1] == '\n') {
            dataEnd--;
            if (dataEnd > dataStart && pdf[dataEnd - 1] == '\r') {
                dataEnd--;
            }
        } else if (dataEnd > dataStart && pdf[dataEnd - 1] == '\r') {
            dataEnd--;
        }
        return dataEnd - dataStart;
    }

    private static long asLong(Object value, long fallback) {
        if (value instanceof Long l) {
            return l;
        }
        if (value instanceof Double d && !d.isNaN() && !d.isInfinite()) {
            return d.longValue();
        }
        return fallback;
    }

    private static PdfName asName(Object value) {
        return value instanceof PdfName name ? name : null;
    }

    private static Resolved resolveOne(Map<Integer, ParsedObject> objects, Object value,
                                       int fallbackObjectNumber) {
        int objectNumber = fallbackObjectNumber;
        Object current = value;
        for (int depth = 0; depth < MAX_REF_DEPTH && current instanceof PdfRef ref; depth++) {
            objectNumber = ref.number();
            ParsedObject parsed = objects.get(ref.number());
            if (parsed == null) {
                return new Resolved(ref.number(), null);
            }
            current = parsed.value();
        }
        return new Resolved(objectNumber, current);
    }

    private record Resolved(int objectNumber, Object value) {
    }

    private static final class Auditor {

        private final AuditContext ctx;
        private final byte[] pdf;
        private final List<XrefSection> sections = new ArrayList<>();
        private final Map<Integer, XEntry> latestEntries = new TreeMap<>();
        private final Map<Integer, ParsedObject> objects = new TreeMap<>();
        private final Set<Object> scannedStreams = identitySet();
        private final Set<Object> inspectedMetadata = identitySet();
        private final Set<Integer> visitedAnnotations = new HashSet<>();
        private final Set<Integer> visitedFormObjects = new HashSet<>();

        Auditor(AuditContext ctx, byte[] pdf) {
            this.ctx = ctx;
            this.pdf = pdf;
        }

        private static <T> Set<T> identitySet() {
            return Collections.newSetFromMap(new IdentityHashMap<>());
        }

        void run() {
            int startXref = findLastStartXref();
            if (startXref >= 0) {
                loadXrefChain(startXref);
            }
            if (sections.isEmpty()) {
                runFallback();
                return;
            }
            for (XrefSection section : sections) {
                for (Map.Entry<Integer, XEntry> entry : section.entries().entrySet()) {
                    latestEntries.putIfAbsent(entry.getKey(), entry.getValue());
                }
            }
            PdfDict trailer = sections.get(0).trailer();
            if (trailer.containsKey("Encrypt") || containsToken(pdf, "/Encrypt")) {
                ctx.markUninspected(LeakVector.ENCRYPTED_UNINSPECTED);
                ctx.addFinding(LeakVector.ENCRYPTED_UNINSPECTED, -1, "",
                        "Document contains /Encrypt; encrypted strings and streams were not inspected");
                return;
            }
            parseLatestObjects();
            detectObjectStreams();
            markStandardVectorsChecked();
            scanLatest();
            scanOlderRevisions();
        }

        private void markStandardVectorsChecked() {
            ctx.markChecked(LeakVector.CONTENT_STREAM);
            ctx.markChecked(LeakVector.ACTUAL_TEXT);
            ctx.markChecked(LeakVector.LINK_URI);
            ctx.markChecked(LeakVector.ANNOTATION);
            ctx.markChecked(LeakVector.INFO_DICT);
            ctx.markChecked(LeakVector.XMP_METADATA);
            ctx.markChecked(LeakVector.OUTLINE_TITLE);
            ctx.markChecked(LeakVector.FORM_FIELD);
            ctx.markChecked(LeakVector.STRUCT_TREE);
            ctx.markChecked(LeakVector.THUMBNAIL_PRESENT);
            ctx.markChecked(LeakVector.INCREMENTAL_HISTORY);
        }

        private int findLastStartXref() {
            byte[] needle = ascii("startxref");
            int index = lastIndexOf(pdf, needle, pdf.length - needle.length);
            if (index < 0) {
                return -1;
            }
            ParsedPdf parser = new ParsedPdf(pdf, index + needle.length, pdf.length);
            try {
                parser.skipWhitespace();
                long offset = parser.readLongToken();
                return offset >= 0 && offset < pdf.length ? (int) offset : -1;
            } catch (PdfParseFailure ex) {
                return -1;
            }
        }

        private void loadXrefChain(int startXref) {
            Set<Integer> seenOffsets = new HashSet<>();
            int next = startXref;
            while (next >= 0 && next < pdf.length
                    && sections.size() < MAX_XREF_SECTIONS && seenOffsets.add(next)) {
                XrefSection section = parseXrefSection(next);
                if (section == null) {
                    break;
                }
                sections.add(section);
                long prev = asLong(section.trailer().get("Prev"), -1);
                next = prev >= 0 && prev < pdf.length ? (int) prev : -1;
            }
        }

        private XrefSection parseXrefSection(int offset) {
            try {
                ParsedPdf parser = new ParsedPdf(pdf, offset, pdf.length);
                parser.skipWhitespace();
                if (parser.startsWithLiteral("xref")) {
                    return parseClassicXref(parser);
                }
                return parseXrefStream(offset);
            } catch (PdfParseFailure | PdfStreamException ex) {
                return null;
            }
        }

        private XrefSection parseClassicXref(ParsedPdf parser) {
            parser.skipWhitespace();
            if (!parser.startsWithLiteral("xref")) {
                throw new PdfParseFailure("missing xref keyword");
            }
            parser.advanceRaw(4);
            Map<Integer, XEntry> entries = new LinkedHashMap<>();
            while (true) {
                parser.skipWhitespace();
                if (parser.tryConsumeKeyword("trailer")) {
                    break;
                }
                long first = parser.readLongToken();
                long count = parser.readLongToken();
                if (first < 0 || count < 0 || count > MAX_XREF_ENTRIES
                        || first > MAX_OBJECT_NUMBER) {
                    throw new PdfParseFailure("invalid xref subsection");
                }
                for (long i = 0; i < count; i++) {
                    long objectOffset = parser.readLongToken();
                    long generation = parser.readLongToken();
                    parser.skipWhitespace();
                    int flag = parser.readByteToken();
                    if (flag != 'n' && flag != 'f') {
                        throw new PdfParseFailure("invalid xref entry flag");
                    }
                    long objectNumber = first + i;
                    if (objectNumber > MAX_OBJECT_NUMBER) {
                        continue;
                    }
                    int number = (int) objectNumber;
                    int gen = (int) Math.max(0, Math.min(generation, 65535));
                    if (flag == 'n' && objectOffset >= 0 && objectOffset < pdf.length) {
                        entries.put(number, new XEntry((int) objectOffset, gen, true, false));
                    } else {
                        entries.put(number, new XEntry(-1, gen, false, false));
                    }
                }
            }
            parser.skipWhitespace();
            Object trailerValue = parser.parseValue();
            if (!(trailerValue instanceof PdfDict trailer)) {
                throw new PdfParseFailure("xref trailer is not a dictionary");
            }
            return new XrefSection(entries, trailer);
        }

        private XrefSection parseXrefStream(int offset) {
            ParsedObject parsed = parseIndirectObject(pdf, offset);
            if (!(parsed.value() instanceof PdfStream stream)) {
                return null;
            }
            PdfDict dict = stream.dict();
            PdfName type = asName(dict.get("Type"));
            if (type == null || !"XRef".equals(type.value())) {
                return null;
            }
            byte[] decoded = decodeStream(ctx, stream);
            List<Long> widths = longList(dict.get("W"));
            if (widths == null || widths.size() != 3) {
                return null;
            }
            long size = asLong(dict.get("Size"), -1);
            if (size < 0 || size > MAX_XREF_ENTRIES) {
                return null;
            }
            List<Long> index = longList(dict.get("Index"));
            if (index == null || index.isEmpty()) {
                index = List.of(0L, size);
            }
            int[] cursor = {0};
            Map<Integer, XEntry> entries = new LinkedHashMap<>();
            for (int p = 0; p + 1 < index.size(); p += 2) {
                long first = index.get(p);
                long count = index.get(p + 1);
                if (first < 0 || count < 0 || count > MAX_XREF_ENTRIES
                        || first > MAX_OBJECT_NUMBER) {
                    return null;
                }
                for (long i = 0; i < count; i++) {
                    long typeValue = readField(decoded, cursor, widths.get(0), 1);
                    long field1 = readField(decoded, cursor, widths.get(1), 0);
                    long field2 = readField(decoded, cursor, widths.get(2), 0);
                    long objectNumber = first + i;
                    if (objectNumber > MAX_OBJECT_NUMBER) {
                        continue;
                    }
                    int number = (int) objectNumber;
                    if (typeValue == 1 && field1 >= 0 && field1 < pdf.length) {
                        entries.put(number, new XEntry((int) field1,
                                (int) Math.max(0, Math.min(field2, 65535)), true, false));
                    } else if (typeValue == 2) {
                        entries.put(number, new XEntry((int) Math.min(field1, Integer.MAX_VALUE),
                                (int) Math.min(field2, Integer.MAX_VALUE), true, true));
                    } else if (typeValue == 0) {
                        entries.put(number, new XEntry(-1,
                                (int) Math.max(0, Math.min(field2, 65535)), false, false));
                    }
                }
            }
            return new XrefSection(entries, dict);
        }

        private long readField(byte[] data, int[] cursor, long width, long defaultValue) {
            if (width == 0) {
                return defaultValue;
            }
            if (width < 0 || width > 8 || cursor[0] < 0 || cursor[0] + width > data.length) {
                throw new PdfParseFailure("invalid xref stream field");
            }
            long value = 0;
            for (int i = 0; i < width; i++) {
                value = (value << 8) | (data[cursor[0] + i] & 0xFFL);
            }
            cursor[0] += (int) width;
            return value;
        }

        private List<Long> longList(Object value) {
            if (!(value instanceof List<?> list)) {
                return null;
            }
            List<Long> result = new ArrayList<>(list.size());
            for (Object item : list) {
                if (!(item instanceof Long l)) {
                    return null;
                }
                result.add(l);
            }
            return result;
        }

        private void parseLatestObjects() {
            for (Map.Entry<Integer, XEntry> entry : latestEntries.entrySet()) {
                XEntry xref = entry.getValue();
                if (!xref.inUse() || xref.compressed()) {
                    continue;
                }
                try {
                    objects.put(entry.getKey(), parseIndirectObject(pdf, xref.offset()));
                } catch (PdfParseFailure ex) {
                    // Unparseable object: continue inspecting the remainder.
                }
            }
        }

        private void detectObjectStreams() {
            boolean found = false;
            for (XEntry entry : latestEntries.values()) {
                if (entry.inUse() && entry.compressed()) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                for (ParsedObject parsed : objects.values()) {
                    PdfDict dict = valueDict(parsed.value());
                    if (dict != null) {
                        PdfName type = asName(dict.get("Type"));
                        if (type != null && "ObjStm".equals(type.value())) {
                            found = true;
                            break;
                        }
                    }
                }
            }
            if (found) {
                ctx.markUninspected(LeakVector.OBJSTM_UNINSPECTED);
                ctx.addFinding(LeakVector.OBJSTM_UNINSPECTED, -1, "",
                        "Object streams (/ObjStm) are present; compressed objects were not inspected");
            }
        }

        private PdfDict valueDict(Object value) {
            if (value instanceof PdfDict dict) {
                return dict;
            }
            if (value instanceof PdfStream stream) {
                return stream.dict();
            }
            return null;
        }

        private void scanLatest() {
            scanGlobalContainers();
            for (Map.Entry<Integer, ParsedObject> entry : objects.entrySet()) {
                int number = entry.getKey();
                Object value = entry.getValue().value();
                if (value instanceof PdfStream stream) {
                    PdfName type = asName(stream.dict().get("Type"));
                    if (type != null && "Metadata".equals(type.value())) {
                        inspectMetadataStream(number, stream);
                    }
                }
                if (value instanceof PdfDict dict) {
                    PdfName type = asName(dict.get("Type"));
                    if (type != null && "Page".equals(type.value())) {
                        processPage(number, dict);
                    }
                }
            }
            for (Map.Entry<Integer, ParsedObject> entry : objects.entrySet()) {
                int number = entry.getKey();
                if (entry.getValue().value() instanceof PdfDict dict
                        && !visitedAnnotations.contains(number)) {
                    PdfName type = asName(dict.get("Type"));
                    PdfName subtype = asName(dict.get("Subtype"));
                    if ((type != null && "Annot".equals(type.value()))
                            || (subtype != null && dict.containsKey("Rect"))) {
                        processAnnotation(number, dict);
                    }
                }
            }
            RootCatalog catalog = findCatalog();
            PdfDict catalogDict = catalog.value();
            if (catalogDict != null) {
                if (catalogDict.containsKey("Outlines")) {
                    processOutlines(catalogDict.get("Outlines"));
                }
                if (catalogDict.containsKey("AcroForm")) {
                    processAcroForm(catalogDict.get("AcroForm"));
                }
                if (catalogDict.containsKey("StructTreeRoot")) {
                    processStructTree(catalogDict.get("StructTreeRoot"));
                }
            }
            processInfo(sections.get(0).trailer().get("Info"));
        }

        private void scanGlobalContainers() {
            Set<Object> visited = identitySet();
            for (Map.Entry<Integer, ParsedObject> entry : objects.entrySet()) {
                walkGlobal(entry.getKey(), entry.getValue().value(), visited, 0);
            }
        }

        private void walkGlobal(int objectNumber, Object value, Set<Object> visited, int depth) {
            if (value == null || depth > MAX_DEPTH) {
                return;
            }
            if (value instanceof PdfDict dict) {
                if (!visited.add(dict)) {
                    return;
                }
                for (Map.Entry<String, Object> entry : dict.entrySet()) {
                    String key = entry.getKey();
                    Object entryValue = entry.getValue();
                    switch (key) {
                        case "ActualText" -> checkTextValue(LeakVector.ACTUAL_TEXT, objectNumber,
                                entryValue, "ActualText");
                        case "Metadata" -> inspectMetadataValue(objectNumber, entryValue);
                        case "Thumb" -> reportThumb(objectNumber, entryValue);
                        default -> {
                            // Recurse below for container values.
                        }
                    }
                    walkGlobal(objectNumber, entryValue, visited, depth + 1);
                }
            } else if (value instanceof List<?> list) {
                if (!visited.add(list)) {
                    return;
                }
                for (Object item : list) {
                    walkGlobal(objectNumber, item, visited, depth + 1);
                }
            } else if (value instanceof PdfStream stream && visited.add(stream)) {
                walkGlobal(objectNumber, stream.dict(), visited, depth + 1);
            }
        }

        private void reportThumb(int objectNumber, Object value) {
            ctx.addFinding(LeakVector.THUMBNAIL_PRESENT, objectNumber, "Thumb",
                    "/Thumb present on object " + objectNumber
                            + "; pre-rendered thumbnail may retain redacted content");
            Resolved resolved = resolveOne(objects, value, objectNumber);
            if (resolved.value() instanceof PdfStream stream) {
                try {
                    byte[] decoded = decodeStream(ctx, stream);
                    scanContentBytes(decoded, resolved.objectNumber(), LeakVector.THUMBNAIL_PRESENT);
                    checkPlainText(ctx, LeakVector.THUMBNAIL_PRESENT, resolved.objectNumber(),
                            new String(decoded, StandardCharsets.ISO_8859_1), "Thumb stream");
                } catch (PdfStreamException ex) {
                    ctx.addFinding(LeakVector.THUMBNAIL_PRESENT, resolved.objectNumber(), "",
                            "Thumb stream could not be decoded: " + ex.getMessage());
                }
            }
        }

        private void inspectMetadataValue(int objectNumber, Object value) {
            Resolved resolved = resolveOne(objects, value, objectNumber);
            if (resolved.value() instanceof PdfStream stream) {
                inspectMetadataStream(resolved.objectNumber(), stream);
            }
        }

        private void inspectMetadataStream(int objectNumber, PdfStream stream) {
            if (!inspectedMetadata.add(stream)) {
                return;
            }
            byte[] decoded;
            try {
                decoded = decodeStream(ctx, stream);
            } catch (PdfStreamException ex) {
                ctx.markUninspected(LeakVector.XMP_METADATA);
                ctx.addFinding(LeakVector.XMP_METADATA, objectNumber, "",
                        "XMP metadata stream could not be decoded: " + ex.getMessage());
                return;
            }
            scanXmp(objectNumber, decoded);
        }

        private void scanXmp(int objectNumber, byte[] bytes) {
            String raw = new String(bytes, StandardCharsets.ISO_8859_1);
            String upper = raw.toUpperCase(Locale.ROOT);
            if (upper.contains("<!DOCTYPE") || upper.contains("<!ENTITY")) {
                ctx.addFinding(LeakVector.XMP_METADATA, objectNumber, "DOCTYPE",
                        "XMP XML DTD or ENTITY rejected to prevent XXE");
                checkPlainText(ctx, LeakVector.XMP_METADATA, objectNumber, raw, "XMP raw");
                return;
            }
            Document document;
            try {
                document = parseXml(bytes);
            } catch (ParserConfigurationException | SAXException | IOException ex) {
                ctx.markUninspected(LeakVector.XMP_METADATA);
                ctx.addFinding(LeakVector.XMP_METADATA, objectNumber, "",
                        "XMP XML parse rejected: " + sanitizeInline(ex.getMessage() == null
                                ? ex.getClass().getSimpleName() : ex.getMessage()));
                checkPlainText(ctx, LeakVector.XMP_METADATA, objectNumber, raw, "XMP raw");
                return;
            }
            walkDom(objectNumber, document);
        }

        private void walkDom(int objectNumber, Document document) {
            Deque<Node> stack = new ArrayDeque<>();
            if (document.getDocumentElement() != null) {
                stack.push(document.getDocumentElement());
            }
            int visitedNodes = 0;
            while (!stack.isEmpty()) {
                if (++visitedNodes > MAX_XML_NODES) {
                    ctx.markUninspected(LeakVector.XMP_METADATA);
                    ctx.addFinding(LeakVector.XMP_METADATA, objectNumber, "",
                            "XMP XML node limit exceeded");
                    return;
                }
                Node node = stack.pop();
                short nodeType = node.getNodeType();
                if (nodeType == Node.TEXT_NODE || nodeType == Node.CDATA_SECTION_NODE
                        || nodeType == Node.COMMENT_NODE
                        || nodeType == Node.PROCESSING_INSTRUCTION_NODE) {
                    String value = node.getNodeValue();
                    if (value != null) {
                        checkPlainText(ctx, LeakVector.XMP_METADATA, objectNumber, value,
                                "XMP text");
                    }
                }
                if (node.hasAttributes()) {
                    NamedNodeMap attributes = node.getAttributes();
                    for (int i = 0; i < attributes.getLength(); i++) {
                        Node attribute = attributes.item(i);
                        if (attribute != null && attribute.getNodeValue() != null) {
                            checkPlainText(ctx, LeakVector.XMP_METADATA, objectNumber,
                                    attribute.getNodeValue(), "XMP attribute");
                        }
                    }
                }
                NodeList children = node.getChildNodes();
                for (int i = 0; i < children.getLength(); i++) {
                    Node child = children.item(i);
                    if (child != null) {
                        stack.push(child);
                    }
                }
            }
        }

        private RootCatalog findCatalog() {
            Object rootValue = sections.get(0).trailer().get("Root");
            if (rootValue != null) {
                Resolved resolved = resolveOne(objects, rootValue, -1);
                if (resolved.value() instanceof PdfDict dict) {
                    return new RootCatalog(dict);
                }
            }
            for (ParsedObject parsed : objects.values()) {
                if (parsed.value() instanceof PdfDict dict) {
                    PdfName type = asName(dict.get("Type"));
                    if (type != null && "Catalog".equals(type.value())) {
                        return new RootCatalog(dict);
                    }
                }
            }
            return new RootCatalog(null);
        }

        private void processInfo(Object infoValue) {
            if (infoValue == null) {
                return;
            }
            Resolved resolved = resolveOne(objects, infoValue, -1);
            if (!(resolved.value() instanceof PdfDict info)) {
                return;
            }
            for (Map.Entry<String, Object> entry : info.entrySet()) {
                checkTextValue(LeakVector.INFO_DICT, resolved.objectNumber(), entry.getValue(),
                        "Info/" + entry.getKey());
            }
        }

        private void processPage(int pageNumber, PdfDict page) {
            Object contents = page.get("Contents");
            if (contents != null) {
                scanContentsValue(pageNumber, contents, 0);
            }
            Object annots = page.get("Annots");
            if (annots != null) {
                Resolved resolved = resolveOne(objects, annots, pageNumber);
                if (resolved.value() instanceof List<?> list) {
                    for (Object item : list) {
                        Resolved annotation = resolveOne(objects, item, pageNumber);
                        if (annotation.value() instanceof PdfDict annotDict) {
                            processAnnotation(annotation.objectNumber(), annotDict);
                        }
                    }
                }
            }
            if (page.containsKey("Resources")) {
                processResources(pageNumber, page.get("Resources"), 0);
            }
        }

        private void scanContentsValue(int ownerNumber, Object value, int depth) {
            if (depth > MAX_REF_DEPTH) {
                return;
            }
            Resolved resolved = resolveOne(objects, value, ownerNumber);
            if (resolved.value() instanceof PdfStream stream) {
                scanContentStreamObject(resolved.objectNumber(), stream, LeakVector.CONTENT_STREAM);
            } else if (resolved.value() instanceof List<?> list) {
                for (Object item : list) {
                    scanContentsValue(ownerNumber, item, depth + 1);
                }
            } else if (resolved.value() instanceof PdfString string) {
                checkPdfString(ctx, LeakVector.CONTENT_STREAM, ownerNumber, string, "Contents");
            }
        }

        private void scanContentStreamObject(int objectNumber, PdfStream stream, LeakVector vector) {
            if (!scannedStreams.add(stream)) {
                return;
            }
            byte[] decoded;
            try {
                decoded = decodeStream(ctx, stream);
            } catch (PdfStreamException ex) {
                ctx.markUninspected(vector);
                ctx.addFinding(vector, objectNumber, "",
                        "stream could not be decoded: " + ex.getMessage());
                return;
            }
            scanContentBytes(decoded, objectNumber, vector);
        }

        private void scanContentBytes(byte[] data, int objectNumber, LeakVector defaultVector) {
            ParsedPdf parser = new ParsedPdf(data, 0, data.length);
            boolean actualTextNext = false;
            boolean hadContentParseError = false;
            int tokens = 0;
            while (true) {
                parser.skipWhitespace();
                if (parser.atEnd()) {
                    break;
                }
                if (++tokens > MAX_ARRAY_ITEMS) {
                    ctx.addFinding(defaultVector, objectNumber, "",
                            "content stream token limit exceeded");
                    return;
                }
                int tokStart = parser.position();
                int b = parser.peekRaw();
                try {
                    if (b == '(') {
                        PdfString string = parser.parseLiteralString();
                        checkContentString(objectNumber, string, defaultVector, actualTextNext);
                        actualTextNext = false;
                    } else if (b == '<') {
                        if (parser.nextIsDictStart()) {
                            Object value = parser.parseValue();
                            actualTextNext = false;
                            checkInlineValue(objectNumber, value, defaultVector, 0);
                        } else {
                            PdfString string = parser.parseHexString();
                            checkContentString(objectNumber, string, defaultVector, actualTextNext);
                            actualTextNext = false;
                        }
                    } else if (b == '[') {
                        Object value = parser.parseValue();
                        actualTextNext = false;
                        checkInlineValue(objectNumber, value, defaultVector, 0);
                    } else if (b == '/') {
                        PdfName name = parser.parseName();
                        actualTextNext = "ActualText".equals(name.value());
                    } else if (isWhitespaceByte(b)) {
                        parser.advanceRaw(1);
                    } else if (isDelimiterByte(b)) {
                        parser.advanceRaw(1);
                        actualTextNext = false;
                    } else {
                        int start = parser.position();
                        while (!parser.atEnd()) {
                            int c = parser.peekRaw();
                            if (isWhitespaceByte(c) || isDelimiterByte(c)) {
                                break;
                            }
                            parser.advanceRaw(1);
                        }
                        if (parser.position() == start) {
                            parser.advanceRaw(1);
                        }
                        actualTextNext = false;
                    }
                } catch (PdfParseFailure ex) {
                    // Malformed token or inline image bytes; advance safely and continue.
                    if (parser.position() <= tokStart) {
                        parser.advanceRaw(1);
                    }
                    actualTextNext = false;
                    hadContentParseError = true;
                }
            }
            if (hadContentParseError) {
                checkPlainText(ctx, defaultVector, objectNumber,
                        new String(data, StandardCharsets.ISO_8859_1), "content stream raw fallback");
            }
        }

        private void checkContentString(int objectNumber, PdfString string,
                                        LeakVector defaultVector, boolean actualText) {
            if (actualText) {
                checkPdfString(ctx, LeakVector.ACTUAL_TEXT, objectNumber, string, "ActualText");
            } else {
                checkPdfString(ctx, defaultVector, objectNumber, string, "content stream");
            }
        }

        private void checkInlineValue(int objectNumber, Object value,
                                      LeakVector defaultVector, int depth) {
            if (depth > MAX_DEPTH) {
                return;
            }
            if (value instanceof PdfString string) {
                checkPdfString(ctx, defaultVector, objectNumber, string, "content stream");
            } else if (value instanceof List<?> list) {
                for (Object item : list) {
                    checkInlineValue(objectNumber, item, defaultVector, depth + 1);
                }
            } else if (value instanceof PdfDict dict) {
                for (Map.Entry<String, Object> entry : dict.entrySet()) {
                    if ("ActualText".equals(entry.getKey())) {
                        checkTextValue(LeakVector.ACTUAL_TEXT, objectNumber, entry.getValue(),
                                "ActualText");
                    } else {
                        checkInlineValue(objectNumber, entry.getValue(), defaultVector, depth + 1);
                    }
                }
            }
        }

        private void processAnnotation(int objectNumber, PdfDict annot) {
            if (!visitedAnnotations.add(objectNumber)) {
                return;
            }
            checkTextValue(LeakVector.ANNOTATION, objectNumber, annot.get("Contents"),
                    "Annot/Contents");
            checkTextValue(LeakVector.ANNOTATION, objectNumber, annot.get("Subj"),
                    "Annot/Subj");
            checkTextValue(LeakVector.ANNOTATION, objectNumber, annot.get("T"),
                    "Annot/T");
            checkTextValue(LeakVector.ANNOTATION, objectNumber, annot.get("RC"),
                    "Annot/RC");
            Set<Object> visitedActions = identitySet();
            if (annot.containsKey("A")) {
                processAction(objectNumber, annot.get("A"), visitedActions, 0);
            }
            if (annot.containsKey("URI")) {
                checkTextValue(LeakVector.LINK_URI, objectNumber, annot.get("URI"),
                        "Annot/URI");
            }
            if (annot.containsKey("Popup")) {
                Resolved popup = resolveOne(objects, annot.get("Popup"), objectNumber);
                if (popup.value() instanceof PdfDict popupDict) {
                    processAnnotation(popup.objectNumber(), popupDict);
                }
            }
            if (annot.containsKey("AP")) {
                Set<Object> visitedAppearance = identitySet();
                scanAppearance(objectNumber, annot.get("AP"), visitedAppearance, 0);
            }
        }

        private void processAction(int ownerNumber, Object actionValue,
                                   Set<Object> visitedActions, int depth) {
            if (depth > MAX_REF_DEPTH) {
                return;
            }
            Resolved resolved = resolveOne(objects, actionValue, ownerNumber);
            if (resolved.value() instanceof List<?> list) {
                for (Object item : list) {
                    processAction(ownerNumber, item, visitedActions, depth + 1);
                }
                return;
            }
            if (!(resolved.value() instanceof PdfDict action) || !visitedActions.add(action)) {
                return;
            }
            if (action.containsKey("URI")) {
                checkTextValue(LeakVector.LINK_URI, resolved.objectNumber(), action.get("URI"),
                        "Link URI");
            }
            if (action.containsKey("Next")) {
                processAction(resolved.objectNumber(), action.get("Next"), visitedActions,
                        depth + 1);
            }
        }

        private void scanAppearance(int ownerNumber, Object apValue,
                                    Set<Object> visited, int depth) {
            if (depth > MAX_REF_DEPTH) {
                return;
            }
            Resolved resolved = resolveOne(objects, apValue, ownerNumber);
            if (resolved.value() instanceof PdfStream stream) {
                PdfName subtype = asName(stream.dict().get("Subtype"));
                if (subtype == null || "Form".equals(subtype.value())) {
                    if (scannedStreams.add(stream)) {
                        try {
                            byte[] decoded = decodeStream(ctx, stream);
                            scanContentBytes(decoded, resolved.objectNumber(),
                                    LeakVector.ANNOTATION);
                        } catch (PdfStreamException ex) {
                            ctx.markUninspected(LeakVector.ANNOTATION);
                            ctx.addFinding(LeakVector.ANNOTATION, resolved.objectNumber(), "",
                                    "appearance stream could not be decoded: " + ex.getMessage());
                        }
                    }
                }
            } else if (resolved.value() instanceof PdfDict dict) {
                if (!visited.add(dict)) {
                    return;
                }
                for (Map.Entry<String, Object> entry : dict.entrySet()) {
                    scanAppearance(ownerNumber, entry.getValue(), visited, depth + 1);
                }
            }
        }

        private void processResources(int ownerNumber, Object resourcesValue, int depth) {
            if (depth > MAX_REF_DEPTH) {
                return;
            }
            Resolved resolved = resolveOne(objects, resourcesValue, ownerNumber);
            if (!(resolved.value() instanceof PdfDict resources)) {
                return;
            }
            if (!resources.containsKey("XObject")) {
                return;
            }
            Resolved xobjects = resolveOne(objects, resources.get("XObject"),
                    resolved.objectNumber());
            if (!(xobjects.value() instanceof PdfDict xobjectDict)) {
                return;
            }
            for (Map.Entry<String, Object> entry : xobjectDict.entrySet()) {
                Resolved streamRef = resolveOne(objects, entry.getValue(),
                        xobjects.objectNumber());
                if (!(streamRef.value() instanceof PdfStream stream)) {
                    continue;
                }
                PdfName subtype = asName(stream.dict().get("Subtype"));
                if (subtype != null && "Form".equals(subtype.value())) {
                    int formObj = streamRef.objectNumber();
                    if (formObj >= 0 && !visitedFormObjects.add(formObj)) {
                        continue;
                    }
                    scanContentStreamObject(formObj, stream,
                            LeakVector.CONTENT_STREAM);
                    if (stream.dict().containsKey("Resources")) {
                        processResources(formObj,
                                stream.dict().get("Resources"), depth + 1);
                    }
                }
            }
        }

        private void processOutlines(Object outlinesValue) {
            Set<Object> visited = identitySet();
            Deque<Object> stack = new ArrayDeque<>();
            stack.push(outlinesValue);
            int processed = 0;
            while (!stack.isEmpty() && processed < MAX_VISITED) {
                Resolved resolved = resolveOne(objects, stack.pop(), -1);
                if (!(resolved.value() instanceof PdfDict item) || !visited.add(item)) {
                    continue;
                }
                processed++;
                if (item.containsKey("Title")) {
                    checkTextValue(LeakVector.OUTLINE_TITLE, resolved.objectNumber(),
                            item.get("Title"), "Outline Title");
                }
                if (item.containsKey("First")) {
                    stack.push(item.get("First"));
                }
                if (item.containsKey("Next")) {
                    stack.push(item.get("Next"));
                }
            }
        }

        private void processAcroForm(Object acroFormValue) {
            Resolved form = resolveOne(objects, acroFormValue, -1);
            if (!(form.value() instanceof PdfDict formDict)) {
                return;
            }
            Set<Object> visited = identitySet();
            Deque<Object> stack = new ArrayDeque<>();
            if (formDict.containsKey("Fields")) {
                stack.push(formDict.get("Fields"));
            }
            int processed = 0;
            List<String> keys = List.of("V", "DV", "TU", "TM", "T", "RV", "Opt");
            while (!stack.isEmpty() && processed < MAX_VISITED) {
                Resolved resolved = resolveOne(objects, stack.pop(), form.objectNumber());
                if (resolved.value() instanceof List<?> list) {
                    if (!visited.add(list)) {
                        continue;
                    }
                    for (Object item : list) {
                        stack.push(item);
                    }
                } else if (resolved.value() instanceof PdfDict field
                        && visited.add(field)) {
                    processed++;
                    for (String key : keys) {
                        if (field.containsKey(key)) {
                            checkTextValue(LeakVector.FORM_FIELD, resolved.objectNumber(),
                                    field.get(key), "Form/" + key);
                        }
                    }
                    if (field.containsKey("Kids")) {
                        stack.push(field.get("Kids"));
                    }
                }
            }
        }

        private void processStructTree(Object rootValue) {
            Set<Object> visited = identitySet();
            Deque<Object> stack = new ArrayDeque<>();
            stack.push(rootValue);
            int processed = 0;
            while (!stack.isEmpty() && processed < MAX_VISITED) {
                Resolved resolved = resolveOne(objects, stack.pop(), -1);
                if (resolved.value() instanceof List<?> list) {
                    if (!visited.add(list)) {
                        continue;
                    }
                    for (Object item : list) {
                        stack.push(item);
                    }
                } else if (resolved.value() instanceof PdfDict dict && visited.add(dict)) {
                    processed++;
                    if (dict.containsKey("ActualText")) {
                        checkTextValue(LeakVector.ACTUAL_TEXT, resolved.objectNumber(),
                                dict.get("ActualText"), "ActualText");
                    }
                    for (Map.Entry<String, Object> entry : dict.entrySet()) {
                        if ("ActualText".equals(entry.getKey())) {
                            continue;
                        }
                        checkDirectStrings(LeakVector.STRUCT_TREE, resolved.objectNumber(),
                                entry.getValue(), "Struct/" + entry.getKey(), 0);
                    }
                    if (dict.containsKey("K")) {
                        stack.push(dict.get("K"));
                    }
                }
            }
        }

        private void checkDirectStrings(LeakVector vector, int objectNumber, Object value,
                                        String label, int depth) {
            if (depth > MAX_REF_DEPTH) {
                return;
            }
            if (value instanceof PdfString string) {
                checkPdfString(ctx, vector, objectNumber, string, label);
            } else if (value instanceof PdfName name) {
                checkPlainText(ctx, vector, objectNumber, name.value(), label);
            } else if (value instanceof List<?> list) {
                for (Object item : list) {
                    checkDirectStrings(vector, objectNumber, item, label, depth + 1);
                }
            }
        }

        private void checkTextValue(LeakVector vector, int objectNumber, Object value,
                                    String label) {
            checkTextValue(vector, objectNumber, value, label, 0);
        }

        private void checkTextValue(LeakVector vector, int objectNumber, Object value,
                                    String label, int depth) {
            if (value == null || depth > MAX_REF_DEPTH) {
                return;
            }
            Resolved resolved = resolveOne(objects, value, objectNumber);
            Object current = resolved.value();
            int resolvedNumber = resolved.objectNumber();
            if (current instanceof PdfString string) {
                checkPdfString(ctx, vector, resolvedNumber, string, label);
            } else if (current instanceof PdfName name) {
                checkPlainText(ctx, vector, resolvedNumber, name.value(), label);
            } else if (current instanceof List<?> list) {
                for (Object item : list) {
                    checkTextValue(vector, objectNumber, item, label, depth + 1);
                }
            } else if (current instanceof PdfDict dict) {
                for (Map.Entry<String, Object> entry : dict.entrySet()) {
                    checkTextValue(vector, objectNumber, entry.getValue(), label, depth + 1);
                }
            }
        }

        private void scanOlderRevisions() {
            for (int i = 1; i < sections.size(); i++) {
                Map<Integer, XEntry> snapshot = new LinkedHashMap<>();
                for (int j = i; j < sections.size(); j++) {
                    for (Map.Entry<Integer, XEntry> entry : sections.get(j).entries().entrySet()) {
                        snapshot.putIfAbsent(entry.getKey(), entry.getValue());
                    }
                }
                for (Map.Entry<Integer, XEntry> entry : snapshot.entrySet()) {
                    int objectNumber = entry.getKey();
                    XEntry oldEntry = entry.getValue();
                    if (!oldEntry.inUse()) {
                        continue;
                    }
                    if (oldEntry.compressed()) {
                        if (!ctx.uninspected.contains(LeakVector.OBJSTM_UNINSPECTED)) {
                            ctx.markUninspected(LeakVector.OBJSTM_UNINSPECTED);
                            ctx.addFinding(LeakVector.OBJSTM_UNINSPECTED, -1, "",
                                    "Earlier revision uses object streams; content was not inspected");
                        }
                        continue;
                    }
                    XEntry latest = latestEntries.get(objectNumber);
                    if (latest != null && latest.inUse() && !latest.compressed()
                            && latest.offset() == oldEntry.offset()
                            && latest.generation() == oldEntry.generation()) {
                        continue;
                    }
                    try {
                        ParsedObject parsed = parseIndirectObject(pdf, oldEntry.offset());
                        scanOldValue(objectNumber, parsed.value(), identitySet(), 0);
                    } catch (PdfParseFailure ex) {
                        // Damaged historical object: raw revision scan below still runs.
                    }
                }
            }
            scanRawHistory();
        }

        private void scanOldValue(int objectNumber, Object value, Set<Object> visited, int depth) {
            if (value == null || depth > MAX_DEPTH) {
                return;
            }
            if (value instanceof PdfString string) {
                checkPdfString(ctx, LeakVector.INCREMENTAL_HISTORY, objectNumber, string,
                        "earlier revision object " + objectNumber);
            } else if (value instanceof PdfName name) {
                checkPlainText(ctx, LeakVector.INCREMENTAL_HISTORY, objectNumber, name.value(),
                        "earlier revision object " + objectNumber);
            } else if (value instanceof PdfDict dict) {
                if (!visited.add(dict)) {
                    return;
                }
                for (Map.Entry<String, Object> entry : dict.entrySet()) {
                    scanOldValue(objectNumber, entry.getValue(), visited, depth + 1);
                }
            } else if (value instanceof List<?> list) {
                if (!visited.add(list)) {
                    return;
                }
                for (Object item : list) {
                    scanOldValue(objectNumber, item, visited, depth + 1);
                }
            } else if (value instanceof PdfStream stream && visited.add(stream)) {
                try {
                    byte[] decoded = decodeStream(ctx, stream);
                    scanContentBytes(decoded, objectNumber, LeakVector.INCREMENTAL_HISTORY);
                    checkPlainText(ctx, LeakVector.INCREMENTAL_HISTORY, objectNumber,
                            new String(decoded, StandardCharsets.ISO_8859_1),
                            "earlier revision stream " + objectNumber);
                } catch (PdfStreamException ex) {
                    ctx.markUninspected(LeakVector.INCREMENTAL_HISTORY);
                    ctx.addFinding(LeakVector.INCREMENTAL_HISTORY, objectNumber, "",
                            "earlier revision stream could not be decoded: " + ex.getMessage());
                }
            }
        }

        private void scanRawHistory() {
            List<Integer> eofs = findAll(pdf, ascii("%%EOF"));
            if (eofs.size() < 2) {
                return;
            }
            for (int i = 0; i < eofs.size() - 1; i++) {
                int start = i == 0 ? 0 : Math.min(pdf.length, eofs.get(i - 1) + 5);
                int end = Math.min(pdf.length, eofs.get(i) + 5);
                if (end > start) {
                    scanRawRange(LeakVector.INCREMENTAL_HISTORY, start, end,
                            "earlier revision bytes");
                }
            }
        }

        private void runFallback() {
            ctx.markChecked(LeakVector.CONTENT_STREAM);
            if (containsToken(pdf, "/Encrypt")) {
                ctx.markUninspected(LeakVector.ENCRYPTED_UNINSPECTED);
                ctx.addFinding(LeakVector.ENCRYPTED_UNINSPECTED, -1, "",
                        "Encrypted marker present but xref could not be parsed; content was not inspected");
            }
            if (containsToken(pdf, "/ObjStm")) {
                ctx.markUninspected(LeakVector.OBJSTM_UNINSPECTED);
                ctx.addFinding(LeakVector.OBJSTM_UNINSPECTED, -1, "",
                        "Object stream marker present but xref could not be parsed; content was not inspected");
            }
            scanRawRange(LeakVector.CONTENT_STREAM, 0, pdf.length, "raw fallback scan");
            List<Integer> eofs = findAll(pdf, ascii("%%EOF"));
            for (int i = 0; i < eofs.size() - 1; i++) {
                int start = i == 0 ? 0 : Math.min(pdf.length, eofs.get(i - 1) + 5);
                int end = Math.min(pdf.length, eofs.get(i) + 5);
                if (end > start) {
                    scanRawRange(LeakVector.INCREMENTAL_HISTORY, start, end,
                            "earlier revision bytes");
                }
            }
        }

        private void scanRawRange(LeakVector vector, int start, int end, String label) {
            for (MatchSpec spec : ctx.specs()) {
                if (vector == LeakVector.INCREMENTAL_HISTORY && ctx.hasHistoryTerm(spec.label())) {
                    continue;
                }
                if (spec.isRegex()) {
                    String text = new String(pdf, start, end - start,
                            StandardCharsets.ISO_8859_1);
                    Matcher matcher = spec.pattern().matcher(text);
                    if (matcher.find()) {
                        ctx.addFinding(vector, -1, spec.label(),
                                label + ": " + snippet(text, matcher.start(), matcher.end()));
                    }
                    continue;
                }
                String lower = spec.literalLower();
                byte[] utf8 = lower.getBytes(StandardCharsets.UTF_8);
                int found = indexOfIgnoreCase(pdf, start, end, utf8);
                int needleLength = utf8.length;
                if (found < 0) {
                    byte[] utf16Be = lower.getBytes(StandardCharsets.UTF_16BE);
                    found = indexOfIgnoreCase(pdf, start, end, utf16Be);
                    needleLength = utf16Be.length;
                }
                if (found < 0) {
                    byte[] utf16Le = lower.getBytes(StandardCharsets.UTF_16LE);
                    found = indexOfIgnoreCase(pdf, start, end, utf16Le);
                    needleLength = utf16Le.length;
                }
                if (found >= 0) {
                    int from = Math.max(start, found - 40);
                    int to = Math.min(end, found + needleLength + 40);
                    String around = new String(pdf, from, to - from,
                            StandardCharsets.ISO_8859_1);
                    ctx.addFinding(vector, -1, spec.label(),
                            label + " near offset " + found + ": " + sanitizeInline(around));
                }
            }
        }
    }

    private record RootCatalog(PdfDict value) {
    }

    private static List<Integer> findAll(byte[] data, byte[] needle) {
        List<Integer> result = new ArrayList<>();
        int from = 0;
        while (from <= data.length - needle.length) {
            int index = indexOf(data, needle, from);
            if (index < 0) {
                break;
            }
            result.add(index);
            from = index + needle.length;
        }
        return result;
    }

    private static Document parseXml(byte[] bytes)
            throws ParserConfigurationException, SAXException, IOException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setValidating(false);
        factory.setNamespaceAware(true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        DocumentBuilder builder = factory.newDocumentBuilder();
        builder.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
        builder.setErrorHandler(new ErrorHandler() {
            @Override
            public void warning(SAXParseException exception) throws SAXException {
                throw exception;
            }

            @Override
            public void error(SAXParseException exception) throws SAXException {
                throw exception;
            }

            @Override
            public void fatalError(SAXParseException exception) throws SAXException {
                throw exception;
            }
        });
        return builder.parse(new InputSource(new ByteArrayInputStream(bytes)));
    }
}
