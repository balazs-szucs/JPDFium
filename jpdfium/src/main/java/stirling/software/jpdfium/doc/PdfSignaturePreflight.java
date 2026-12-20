package stirling.software.jpdfium.doc;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.security.auth.x500.X500Principal;

/**
 * Pure-JDK cryptographic signature preflight and structural shadow-attack detector.
 *
 * <p>This evaluator parses the PDF signature dictionaries, validates byte ranges, performs
 * bounded DER parsing of CMS SignedData, checks the document {@code messageDigest} and the
 * CMS signature with the embedded X.509 certificate key, and flags suspicious post-signature
 * incremental updates. It never claims CA trust-chain validation; every signature report
 * includes {@code TRUST_CHAIN_NOT_EVALUATED_EXTERNAL}.
 */
public final class PdfSignaturePreflight {

    private static final int MAX_CONTENTS_BYTES = 1 << 20;
    private static final int MAX_PDF_TOKEN_BYTES = 1 << 20;
    private static final int MAX_DER_DEPTH = 32;
    private static final int MAX_CERTIFICATES = 64;
    private static final int MAX_ATTRIBUTES = 512;
    private static final int MAX_OBJECTS = 100_000;
    private static final int MAX_SIGNATURES = 1_024;
    private static final int MAX_PDF_DEPTH = 32;
    private static final int MAX_COLLECTION_ENTRIES = 65_536;
    private static final int MAX_XREF_ENTRIES = 1_000_000;
    private static final int MAX_XREF_CHAIN = 64;
    private static final int MAX_CERT_BYTES = 2 << 20;

    private PdfSignaturePreflight() {}

    /** Outcome of an individual preflight check. */
    public enum CheckStatus {
        PASS,
        FAIL,
        WARNING,
        NOT_EVALUATED_EXTERNAL,
        UNSUPPORTED
    }

    /** Structural shadow-attack risk derived from post-signature findings. */
    public enum ShadowRisk {
        NONE,
        LOW,
        MEDIUM,
        HIGH
    }

    /** A single rule finding emitted during preflight evaluation. */
    public record Finding(String ruleId, CheckStatus status, String message) {
        public Finding {
            Objects.requireNonNull(ruleId, "ruleId");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(message, "message");
        }
    }

    /** Per-signature preflight evaluation result. */
    public record SignatureReport(
            int index,
            String fieldName,
            String subFilter,
            long[] byteRange,
            boolean byteRangeValid,
            boolean coversWholeRevision,
            boolean hasPostSignatureRevisions,
            String digestAlgorithm,
            CheckStatus digestStatus,
            CheckStatus embeddedKeySignatureStatus,
            int docMdpPermission,
            ShadowRisk shadowRisk,
            List<Finding> findings) {

        public SignatureReport {
            fieldName = fieldName == null ? "" : fieldName;
            subFilter = subFilter == null ? "" : subFilter;
            byteRange = byteRange == null ? new long[0] : byteRange.clone();
            digestAlgorithm = digestAlgorithm == null ? "" : digestAlgorithm;
            digestStatus = digestStatus == null ? CheckStatus.UNSUPPORTED : digestStatus;
            embeddedKeySignatureStatus = embeddedKeySignatureStatus == null
                    ? CheckStatus.UNSUPPORTED
                    : embeddedKeySignatureStatus;
            shadowRisk = shadowRisk == null ? ShadowRisk.NONE : shadowRisk;
            findings = findings == null ? List.of() : List.copyOf(findings);
        }

        @Override
        public long[] byteRange() {
            return byteRange.clone();
        }
    }

    /** Document-level preflight report. */
    public record PreflightReport(
            int revisionCount,
            boolean hasTrailingBytesAfterEof,
            List<SignatureReport> signatures,
            List<Finding> documentFindings) {

        public PreflightReport {
            signatures = signatures == null ? List.of() : List.copyOf(signatures);
            documentFindings = documentFindings == null ? List.of() : List.copyOf(documentFindings);
        }
    }

    /**
     * Evaluates signature structure and cryptographic integrity of PDF bytes.
     *
     * @param pdfBytes complete PDF document bytes
     * @return preflight report
     */
    public static PreflightReport inspect(byte[] pdfBytes) {
        Objects.requireNonNull(pdfBytes, "pdfBytes");
        return inspectInternal(pdfBytes);
    }

    /**
     * Evaluates signature structure and cryptographic integrity of a PDF file.
     *
     * @param path PDF file path
     * @return preflight report
     */
    public static PreflightReport inspect(Path path) {
        Objects.requireNonNull(path, "path");
        try {
            return inspectInternal(Files.readAllBytes(path));
        } catch (IOException e) {
            String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return new PreflightReport(
                    0,
                    false,
                    List.of(),
                    List.of(new Finding("FILE_READ_ERROR", CheckStatus.FAIL, "Unable to read PDF: " + reason)));
        }
    }

    private static PreflightReport inspectInternal(byte[] data) {
        List<Finding> documentFindings = new ArrayList<>();

        int revisionCount = countEofMarkers(data);
        boolean trailingBytes = detectTrailingBytesAfterEof(data, documentFindings);

        Map<Integer, ScannedObject> currentObjects = loadCurrentObjects(data, documentFindings);
        List<ScannedObject> allObjects = scanObjects(data);

        Map<Integer, String> signatureFieldNames = collectSignatureFieldNames(data, currentObjects);

        List<SignatureCandidate> candidates = new ArrayList<>();
        for (ScannedObject obj : currentObjects.values()) {
            PdfDict dict = parseObjectDict(data, obj);
            if (dict == null || !isSignatureDictionary(dict)) {
                continue;
            }
            if (candidates.size() >= MAX_SIGNATURES) {
                documentFindings.add(new Finding(
                        "SIGNATURE_LIMIT_REACHED",
                        CheckStatus.WARNING,
                        "More than " + MAX_SIGNATURES + " signature dictionaries found; remaining entries skipped"));
                break;
            }
            candidates.add(new SignatureCandidate(obj, dict));
        }
        candidates.sort(Comparator.comparingInt(c -> c.object().offset()));

        List<SignatureReport> signatures = new ArrayList<>(candidates.size());
        for (int i = 0; i < candidates.size(); i++) {
            SignatureCandidate candidate = candidates.get(i);
            String fieldName = signatureFieldNames.getOrDefault(candidate.object().number(), "");
            if (fieldName.isEmpty()) {
                fieldName = stringValue(candidate.dict().get("T"));
            }
            signatures.add(buildSignatureReport(
                    data, candidate, i, fieldName, allObjects));
        }

        return new PreflightReport(
                revisionCount,
                trailingBytes,
                List.copyOf(signatures),
                List.copyOf(documentFindings));
    }

    private record SignatureCandidate(ScannedObject object, PdfDict dict) {}

    private static SignatureReport buildSignatureReport(
            byte[] data,
            SignatureCandidate candidate,
            int index,
            String fieldName,
            List<ScannedObject> allObjects) {
        PdfDict dict = candidate.dict();
        List<Finding> findings = new ArrayList<>();
        findings.add(new Finding(
                "TRUST_CHAIN_NOT_EVALUATED_EXTERNAL",
                CheckStatus.NOT_EVALUATED_EXTERNAL,
                "Embedded-key verification is not certificate trust-chain validation"));

        String subFilter = nameValue(dict.get("SubFilter"));
        if (subFilter.isEmpty()) {
            subFilter = "";
        }

        ParsedByteRange parsedRange = parseByteRange(dict.get("ByteRange"));
        long[] byteRange = parsedRange.values();

        PdfScalar contentsScalar = hexScalar(dict.get("Contents"));
        int contentsStart = contentsScalar == null ? -1 : contentsScalar.start();
        int contentsEnd = contentsScalar == null ? -1 : contentsScalar.end();

        ByteRangeValidation rangeValidation = validateByteRange(
                byteRange, data.length, contentsStart, contentsEnd);
        boolean byteRangeValid = rangeValidation.valid();
        if (!byteRangeValid) {
            findings.add(new Finding(
                    "BYTERANGE_INVALID",
                    CheckStatus.FAIL,
                    rangeValidation.reason()));
        }

        long signatureEnd = rangeValidation.signedEnd();
        boolean coversWholeRevision = byteRangeValid && endsAtEofBoundary(data, signatureEnd);

        int docMdpPermission = extractDocMdpPermission(dict);
        String digestAlgorithm = "";
        CheckStatus digestStatus = CheckStatus.FAIL;
        CheckStatus embeddedStatus = CheckStatus.FAIL;

        byte[] contentsBytes = null;
        if (contentsScalar == null) {
            findings.add(new Finding(
                    "CONTENTS_MISSING",
                    CheckStatus.FAIL,
                    "Signature dictionary has no hex /Contents token"));
        } else {
            contentsBytes = decodeHexContents(
                    data, contentsStart, contentsEnd, findings);
        }

        CmsData cms = null;
        if (contentsBytes != null) {
            cms = parseCms(contentsBytes, findings);
        }

        if (cms != null) {
            digestAlgorithm = cms.digestAlgorithmName().isEmpty()
                    ? cms.signerDigestOid()
                    : cms.digestAlgorithmName();
            digestStatus = evaluateDigest(
                    data, cms, subFilter, byteRangeValid, rangeValidation, findings);
            embeddedStatus = evaluateEmbeddedSignature(cms, findings);
        }

        PostSignatureAnalysis post = analyzePostSignature(
                data, signatureEnd, byteRangeValid, coversWholeRevision, allObjects,
                docMdpPermission, findings);

        return new SignatureReport(
                index,
                fieldName,
                subFilter,
                byteRange,
                byteRangeValid,
                coversWholeRevision,
                post.hasPostSignatureRevisions(),
                digestAlgorithm,
                digestStatus,
                embeddedStatus,
                docMdpPermission,
                post.shadowRisk(),
                List.copyOf(findings));
    }

    private static Map<Integer, ScannedObject> loadCurrentObjects(
            byte[] data, List<Finding> documentFindings) {
        XrefResult xref = parseXrefChain(data, documentFindings);
        Map<Integer, ScannedObject> objects = new HashMap<>();
        if (xref != null && !xref.fallback()) {
            for (Map.Entry<Integer, Long> entry : xref.offsets().entrySet()) {
                long offset = entry.getValue();
                if (offset < 0 || offset >= data.length) {
                    continue;
                }
                ScannedObject obj = scanObjectAt(data, (int) offset);
                if (obj != null && obj.number() == entry.getKey()) {
                    objects.put(entry.getKey(), obj);
                }
            }
            if (!objects.isEmpty()) {
                return objects;
            }
            documentFindings.add(new Finding(
                    "XREF_OBJECTS_EMPTY",
                    CheckStatus.WARNING,
                    "Classic xref chain resolved no objects; falling back to raw object scan"));
        }

        List<ScannedObject> scanned = scanObjects(data);
        for (ScannedObject obj : scanned) {
            ScannedObject existing = objects.get(obj.number());
            if (existing == null || obj.offset() > existing.offset()) {
                objects.put(obj.number(), obj);
            }
        }
        return objects;
    }

    private static Map<Integer, String> collectSignatureFieldNames(
            byte[] data, Map<Integer, ScannedObject> objects) {
        Map<Integer, String> names = new HashMap<>();
        for (ScannedObject obj : objects.values()) {
            PdfDict dict = parseObjectDict(data, obj);
            if (dict == null) {
                continue;
            }
            if (!"Sig".equals(nameValue(dict.get("FT")))) {
                continue;
            }
            String fieldName = stringValue(dict.get("T"));
            PdfValue value = dict.get("V");
            if (value instanceof PdfRef ref) {
                names.putIfAbsent(ref.number(), fieldName);
            }
        }
        return names;
    }

    private static void addWarningOnce(
            List<Finding> findings, String ruleId, String message) {
        for (Finding finding : findings) {
            if (finding.ruleId().equals(ruleId)) {
                return;
            }
        }
        findings.add(new Finding(ruleId, CheckStatus.WARNING, message));
    }

    private static boolean isSignatureDictionary(PdfDict dict) {
        if ("Sig".equals(nameValue(dict.get("Type")))) {
            return true;
        }
        return dict.get("ByteRange") instanceof PdfArray
                && dict.get("Contents") instanceof PdfScalar scalar
                && scalar.kind() == PdfScalarKind.HEX;
    }

    private static PdfScalar hexScalar(PdfValue value) {
        if (value instanceof PdfScalar scalar && scalar.kind() == PdfScalarKind.HEX) {
            return scalar;
        }
        return null;
    }

    private static String nameValue(PdfValue value) {
        if (value instanceof PdfScalar scalar && scalar.kind() == PdfScalarKind.NAME) {
            return scalar.text();
        }
        return "";
    }

    private static String stringValue(PdfValue value) {
        if (value instanceof PdfScalar scalar
                && (scalar.kind() == PdfScalarKind.STRING || scalar.kind() == PdfScalarKind.HEX)) {
            return scalar.text();
        }
        return "";
    }

    // ---------------------------------------------------------------------
    // PDF token and object parsing
    // ---------------------------------------------------------------------

    private enum PdfScalarKind {
        NAME,
        STRING,
        HEX,
        NUMBER,
        BOOLEAN,
        NULL
    }

    private sealed interface PdfValue permits PdfDict, PdfArray, PdfScalar, PdfRef {}

    private record PdfDict(Map<String, PdfValue> entries) implements PdfValue {
        PdfValue get(String key) {
            return entries.get(key);
        }
    }

    private record PdfArray(List<PdfValue> items) implements PdfValue {}

    private record PdfScalar(
            PdfScalarKind kind,
            String text,
            long number,
            boolean hasNumber,
            int start,
            int end) implements PdfValue {}

    private record PdfRef(int number) implements PdfValue {}

    private static final class PdfParseException extends Exception {
        private static final long serialVersionUID = 1L;

        PdfParseException(String message) {
            super(message);
        }
    }

    private static final class PdfParser {
        private final byte[] data;
        private final int limit;
        private int pos;

        PdfParser(byte[] data, int start, int limit) {
            this.data = data;
            this.pos = start;
            this.limit = limit;
        }

        PdfValue parseValue(int depth) throws PdfParseException {
            if (depth > MAX_PDF_DEPTH) {
                throw new PdfParseException("PDF nesting depth limit exceeded");
            }
            skipWhitespaceAndComments();
            if (pos >= limit) {
                throw new PdfParseException("Unexpected end of PDF object");
            }
            int start = pos;
            int b = data[pos] & 0xFF;
            if (b == '<' && pos + 1 < limit && data[pos + 1] == '<') {
                return parseDictionary(depth);
            }
            if (b == '<') {
                return parseHexString();
            }
            if (b == '[') {
                return parseArray(depth);
            }
            if (b == '/') {
                return parseName();
            }
            if (b == '(') {
                return parseLiteralString();
            }
            if (b == '+' || b == '-' || b == '.' || (b >= '0' && b <= '9')) {
                return parseNumberOrReference();
            }
            if (matchKeyword("true")) {
                pos += 4;
                return new PdfScalar(PdfScalarKind.BOOLEAN, "true", 0, false, start, pos);
            }
            if (matchKeyword("false")) {
                pos += 5;
                return new PdfScalar(PdfScalarKind.BOOLEAN, "false", 0, false, start, pos);
            }
            if (matchKeyword("null")) {
                pos += 4;
                return new PdfScalar(PdfScalarKind.NULL, "null", 0, false, start, pos);
            }
            while (pos < limit && !isWhitespace(data[pos]) && !isDelimiter(data[pos])) {
                pos++;
            }
            if (pos == start) {
                throw new PdfParseException("Unexpected PDF token");
            }
            String token = new String(data, start, pos - start, StandardCharsets.ISO_8859_1);
            return new PdfScalar(PdfScalarKind.NULL, token, 0, false, start, pos);
        }

        private PdfDict parseDictionary(int depth) throws PdfParseException {
            pos += 2;
            Map<String, PdfValue> entries = new LinkedHashMap<>();
            while (true) {
                skipWhitespaceAndComments();
                if (pos + 1 < limit && data[pos] == '>' && data[pos + 1] == '>') {
                    pos += 2;
                    return new PdfDict(entries);
                }
                if (pos >= limit) {
                    throw new PdfParseException("Unterminated PDF dictionary");
                }
                if (data[pos] != '/') {
                    throw new PdfParseException("PDF dictionary key is not a name");
                }
                PdfValue key = parseName();
                PdfValue value = parseValue(depth + 1);
                if (entries.size() >= MAX_COLLECTION_ENTRIES) {
                    throw new PdfParseException("PDF dictionary entry limit exceeded");
                }
                entries.put(((PdfScalar) key).text(), value);
            }
        }

        private PdfArray parseArray(int depth) throws PdfParseException {
            pos++;
            List<PdfValue> items = new ArrayList<>();
            while (true) {
                skipWhitespaceAndComments();
                if (pos >= limit) {
                    throw new PdfParseException("Unterminated PDF array");
                }
                if (data[pos] == ']') {
                    pos++;
                    return new PdfArray(items);
                }
                if (items.size() >= MAX_COLLECTION_ENTRIES) {
                    throw new PdfParseException("PDF array entry limit exceeded");
                }
                items.add(parseValue(depth + 1));
            }
        }

        private PdfScalar parseName() throws PdfParseException {
            int start = pos;
            pos++;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            while (pos < limit) {
                int b = data[pos] & 0xFF;
                if (isWhitespace((byte) b) || isDelimiter((byte) b)) {
                    break;
                }
                if (out.size() >= MAX_PDF_TOKEN_BYTES) {
                    throw new PdfParseException("PDF name size limit exceeded");
                }
                if (b == '#' && pos + 2 < limit
                        && hexDigit(data[pos + 1]) >= 0 && hexDigit(data[pos + 2]) >= 0) {
                    int value = (hexDigit(data[pos + 1]) << 4) | hexDigit(data[pos + 2]);
                    out.write(value);
                    pos += 3;
                } else {
                    out.write(b);
                    pos++;
                }
            }
            String text = out.toString(StandardCharsets.ISO_8859_1);
            return new PdfScalar(PdfScalarKind.NAME, text, 0, false, start, pos);
        }

        private PdfScalar parseHexString() throws PdfParseException {
            int start = pos;
            pos++;
            while (pos < limit && data[pos] != '>') {
                pos++;
            }
            if (pos >= limit) {
                throw new PdfParseException("Unterminated hex string");
            }
            pos++;
            int end = pos;
            String text = decodeLenientHex(data, start + 1, end - 1);
            return new PdfScalar(PdfScalarKind.HEX, text, 0, false, start, end);
        }

        private PdfScalar parseLiteralString() throws PdfParseException {
            int start = pos;
            pos++;
            int nesting = 1;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            while (pos < limit) {
                int b = data[pos] & 0xFF;
                pos++;
                if (b == '\\') {
                    if (pos >= limit) {
                        break;
                    }
                    int esc = data[pos] & 0xFF;
                    pos++;
                    switch (esc) {
                        case 'n' -> out.write('\n');
                        case 'r' -> out.write('\r');
                        case 't' -> out.write('\t');
                        case 'b' -> out.write('\b');
                        case 'f' -> out.write('\f');
                        case '(', ')', '\\' -> out.write(esc);
                        case '\r' -> {
                            if (pos < limit && data[pos] == '\n') {
                                pos++;
                            }
                        }
                        case '\n' -> {
                            // line continuation
                        }
                        default -> out.write(esc);
                    }
                } else if (b == '(') {
                    nesting++;
                    out.write(b);
                } else if (b == ')') {
                    nesting--;
                    if (nesting == 0) {
                        String text = out.toString(StandardCharsets.ISO_8859_1);
                        return new PdfScalar(PdfScalarKind.STRING, text, 0, false, start, pos);
                    }
                    out.write(b);
                } else {
                    out.write(b);
                }
                if (out.size() > MAX_PDF_TOKEN_BYTES) {
                    throw new PdfParseException("PDF literal string size limit exceeded");
                }
            }
            throw new PdfParseException("Unterminated literal string");
        }

        private PdfValue parseNumberOrReference() throws PdfParseException {
            int start = pos;
            int firstStart = pos;
            while (firstStart < limit && isNumberChar(data[firstStart])) {
                firstStart++;
            }
            String firstToken = new String(data, pos, firstStart - pos, StandardCharsets.ISO_8859_1);
            Long firstNumber = parseLongToken(firstToken);
            int afterFirst = firstStart;
            if (firstNumber == null || firstToken.indexOf('.') >= 0) {
                pos = firstStart;
                return new PdfScalar(PdfScalarKind.NUMBER, firstToken, 0, false, start, pos);
            }
            pos = afterFirst;
            int save = pos;
            skipWhitespaceAndComments();
            int secondStart = pos;
            while (pos < limit && isNumberChar(data[pos])) {
                pos++;
            }
            if (pos > secondStart) {
                String secondToken = new String(
                        data, secondStart, pos - secondStart, StandardCharsets.ISO_8859_1);
                Long secondNumber = parseLongToken(secondToken);
                if (secondNumber != null && secondToken.indexOf('.') < 0) {
                    skipWhitespaceAndComments();
                    if (pos < limit && data[pos] == 'R' && isKeywordBoundary(pos + 1)) {
                        pos++;
                        return new PdfRef(firstNumber.intValue());
                    }
                }
            }
            pos = save;
            return new PdfScalar(
                    PdfScalarKind.NUMBER, firstToken, firstNumber, true, start, afterFirst);
        }

        private void skipWhitespaceAndComments() {
            while (pos < limit) {
                byte b = data[pos];
                if (isWhitespace(b)) {
                    pos++;
                } else if (b == '%') {
                    while (pos < limit && data[pos] != '\n' && data[pos] != '\r') {
                        pos++;
                    }
                } else {
                    return;
                }
            }
        }

        private boolean matchKeyword(String keyword) {
            int len = keyword.length();
            if (pos + len > limit) {
                return false;
            }
            for (int i = 0; i < len; i++) {
                if (data[pos + i] != (byte) keyword.charAt(i)) {
                    return false;
                }
            }
            return pos == 0 || isKeywordBoundary(pos + len);
        }

        private boolean isKeywordBoundary(int index) {
            if (index >= limit) {
                return true;
            }
            byte b = data[index];
            return isWhitespace(b) || isDelimiter(b);
        }
    }

    private static Long parseLongToken(String token) {
        try {
            return Long.parseLong(token);
        } catch (NumberFormatException _) {
            return null;
        }
    }

    private static String decodeLenientHex(byte[] data, int start, int end) {
        if ((long) (end - start) > MAX_PDF_TOKEN_BYTES * 2L) {
            return "";
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int high = -1;
        for (int i = start; i < end; i++) {
            int digit = hexDigit(data[i]);
            if (digit < 0) {
                if (isWhitespace(data[i])) {
                    continue;
                }
                return "";
            }
            if (high < 0) {
                high = digit;
            } else {
                out.write((high << 4) | digit);
                high = -1;
            }
        }
        if (high >= 0) {
            out.write(high << 4);
        }
        return out.toString(StandardCharsets.ISO_8859_1);
    }

    private static PdfDict parseObjectDict(byte[] data, ScannedObject obj) {
        if (data == null) {
            return null;
        }
        int start = skipWhitespace(data, obj.bodyStart(), obj.bodyEnd());
        if (start + 1 >= data.length || data[start] != '<' || data[start + 1] != '<') {
            return null;
        }
        PdfParser parser = new PdfParser(data, start, obj.bodyEnd());
        try {
            PdfValue value = parser.parseValue(0);
            if (value instanceof PdfDict dict) {
                return dict;
            }
        } catch (PdfParseException _) {
            return null;
        }
        return null;
    }

    private record ParsedByteRange(long[] values) {}

    private static ParsedByteRange parseByteRange(PdfValue value) {
        if (!(value instanceof PdfArray array)) {
            return new ParsedByteRange(new long[0]);
        }
        List<Long> numbers = new ArrayList<>();
        for (PdfValue item : array.items()) {
            if (item instanceof PdfScalar scalar
                    && scalar.kind() == PdfScalarKind.NUMBER
                    && scalar.hasNumber()) {
                numbers.add(scalar.number());
            } else {
                return new ParsedByteRange(new long[0]);
            }
        }
        long[] result = new long[numbers.size()];
        for (int i = 0; i < numbers.size(); i++) {
            result[i] = numbers.get(i);
        }
        return new ParsedByteRange(result);
    }

    private record ByteRangeValidation(
            boolean valid, long firstEnd, long secondStart, long signedEnd, String reason) {}

    private static ByteRangeValidation validateByteRange(
            long[] range, int dataLength, int contentsStart, int contentsEnd) {
        if (range.length != 4) {
            return new ByteRangeValidation(false, 0, 0, -1, "ByteRange must contain 4 integers");
        }
        for (long value : range) {
            if (value < 0) {
                return new ByteRangeValidation(
                        false, 0, 0, -1, "ByteRange contains a negative value");
            }
        }
        long b0 = range[0];
        long b1 = range[1];
        long b2 = range[2];
        long b3 = range[3];
        if (b0 != 0) {
            return new ByteRangeValidation(false, 0, b2, -1, "ByteRange must start at offset 0");
        }
        long firstEnd;
        long secondEnd;
        try {
            firstEnd = Math.addExact(b0, b1);
            secondEnd = Math.addExact(b2, b3);
        } catch (ArithmeticException _) {
            return new ByteRangeValidation(false, 0, b2, -1, "ByteRange integer overflow");
        }
        if (firstEnd >= b2) {
            return new ByteRangeValidation(false, firstEnd, b2, secondEnd, "ByteRange gap is empty or inverted");
        }
        if (secondEnd > dataLength) {
            return new ByteRangeValidation(false, firstEnd, b2, secondEnd, "ByteRange extends beyond file end");
        }
        if (contentsStart < 0 || contentsEnd < 0) {
            return new ByteRangeValidation(false, firstEnd, b2, secondEnd, "Missing /Contents token");
        }
        if (contentsStart < firstEnd || contentsEnd > b2) {
            return new ByteRangeValidation(
                    false, firstEnd, b2, secondEnd,
                    "ByteRange gap does not enclose the /Contents token");
        }
        return new ByteRangeValidation(true, firstEnd, b2, secondEnd, "");
    }

    // ---------------------------------------------------------------------
    // Revision, EOF, and xref handling
    // ---------------------------------------------------------------------

    private static int countEofMarkers(byte[] data) {
        int count = 0;
        int index = 0;
        byte[] marker = "%%EOF".getBytes(StandardCharsets.ISO_8859_1);
        while (index <= data.length - marker.length) {
            int found = indexOf(data, index, data.length, marker);
            if (found < 0) {
                break;
            }
            count++;
            index = found + marker.length;
        }
        return count;
    }

    private static boolean detectTrailingBytesAfterEof(
            byte[] data, List<Finding> documentFindings) {
        byte[] marker = "%%EOF".getBytes(StandardCharsets.ISO_8859_1);
        int last = lastIndexOf(data, marker);
        if (last < 0) {
            return false;
        }
        int after = last + marker.length;
        boolean trailing = false;
        for (int i = after; i < data.length; i++) {
            if (!isWhitespace(data[i])) {
                trailing = true;
                break;
            }
        }
        if (trailing) {
            documentFindings.add(new Finding(
                    "TRAILING_BYTES_AFTER_EOF",
                    CheckStatus.WARNING,
                    "Non-whitespace bytes follow the final %%EOF marker"));
        }
        return trailing;
    }

    private static boolean endsAtEofBoundary(byte[] data, long signedEnd) {
        if (signedEnd <= 0 || signedEnd > data.length) {
            return false;
        }
        int index = (int) signedEnd - 1;
        while (index >= 0 && isWhitespace(data[index])) {
            index--;
        }
        if (index < 4) {
            return false;
        }
        return data[index] == 'F'
                && data[index - 1] == 'O'
                && data[index - 2] == 'E'
                && data[index - 3] == '%'
                && data[index - 4] == '%';
    }

    private record XrefResult(Map<Integer, Long> offsets, boolean fallback) {}

    private static XrefResult parseXrefChain(byte[] data, List<Finding> documentFindings) {
        long startxref = findStartxrefValue(data);
        if (startxref < 0) {
            addWarningOnce(
                    documentFindings,
                    "XREF_FALLBACK",
                    "No usable startxref found; signature discovery used raw object scan");
            return new XrefResult(Map.of(), true);
        }

        Map<Integer, Long> offsets = new HashMap<>();
        Set<Long> visited = new HashSet<>();
        long offset = startxref;
        boolean fallback = false;
        boolean encrypted = false;
        String fallbackReason = "";

        for (int guard = 0; guard < MAX_XREF_CHAIN; guard++) {
            if (offset < 0 || offset >= data.length) {
                fallback = true;
                fallbackReason = "xref offset out of bounds";
                break;
            }
            if (!visited.add(offset)) {
                fallback = true;
                fallbackReason = "cyclic /Prev xref chain";
                break;
            }
            int pos = skipWhitespaceAndComments(data, (int) offset, data.length);
            if (!startsWithKeyword(data, pos, data.length, "xref")) {
                fallback = true;
                fallbackReason = "xref stream or unsupported cross-reference format";
                break;
            }
            pos += 4;
            XrefSection section = parseXrefSection(data, pos, offsets, documentFindings);
            if (section == null) {
                fallback = true;
                fallbackReason = "malformed classic xref section";
                break;
            }
            PdfDict trailer = section.trailer();
            if (trailer == null) {
                fallback = true;
                fallbackReason = "missing xref trailer dictionary";
                break;
            }
            if (trailer.get("Encrypt") != null) {
                encrypted = true;
            }
            if (trailer.get("XRefStm") != null) {
                fallback = true;
                fallbackReason = "hybrid cross-reference stream (/XRefStm)";
            }
            PdfValue prev = trailer.get("Prev");
            long previousOffset = -1;
            if (prev instanceof PdfScalar scalar
                    && scalar.kind() == PdfScalarKind.NUMBER
                    && scalar.hasNumber()) {
                previousOffset = scalar.number();
            } else if (prev instanceof PdfRef) {
                fallback = true;
                fallbackReason = "invalid /Prev reference";
            }
            if (fallback) {
                break;
            }
            if (previousOffset >= 0) {
                offset = previousOffset;
            } else {
                break;
            }
        }

        if (encrypted) {
            documentFindings.add(new Finding(
                    "ENCRYPTED_PDF",
                    CheckStatus.WARNING,
                    "Trailer contains /Encrypt; raw structure scan cannot decode encrypted strings"));
            fallback = true;
        }
        if (!fallback && containsPdfName(data, 0, data.length, "ObjStm")) {
            fallback = true;
            fallbackReason = "object streams (/ObjStm) present";
        }
        if (fallback) {
            String suffix = fallbackReason.isEmpty() ? "" : ": " + fallbackReason;
            addWarningOnce(
                    documentFindings,
                    "XREF_FALLBACK",
                    "Classic xref scan limited" + suffix + "; falling back to raw object scan");
            return new XrefResult(Map.of(), true);
        }
        return new XrefResult(offsets, false);
    }

    private record XrefSection(PdfDict trailer) {}

    private static XrefSection parseXrefSection(
            byte[] data, int start, Map<Integer, Long> offsets, List<Finding> documentFindings) {
        int pos = start;
        int totalEntries = 0;
        while (true) {
            pos = skipWhitespaceAndComments(data, pos, data.length);
            if (pos >= data.length) {
                return null;
            }
            if (startsWithKeyword(data, pos, data.length, "trailer")) {
                pos += 7;
                break;
            }
            int[] cursor = {pos};
            Long subsectionStart = readInteger(data, cursor, data.length);
            int afterStart = skipWhitespaceAndComments(data, cursor[0], data.length);
            cursor[0] = afterStart;
            Long subsectionCount = readInteger(data, cursor, data.length);
            if (subsectionStart == null || subsectionCount == null
                    || subsectionStart < 0 || subsectionCount < 0) {
                return null;
            }
            if (subsectionCount > MAX_XREF_ENTRIES
                    || totalEntries + subsectionCount > MAX_XREF_ENTRIES
                    || subsectionStart > Integer.MAX_VALUE - subsectionCount) {
                return null;
            }
            totalEntries += subsectionCount.intValue();
            pos = cursor[0];
            for (int i = 0; i < subsectionCount; i++) {
                pos = skipWhitespaceAndComments(data, pos, data.length);
                cursor[0] = pos;
                Long entryOffset = readInteger(data, cursor, data.length);
                if (entryOffset == null) {
                    return null;
                }
                cursor[0] = skipWhitespaceAndComments(data, cursor[0], data.length);
                Long generation = readInteger(data, cursor, data.length);
                if (generation == null) {
                    return null;
                }
                pos = skipWhitespaceAndComments(data, cursor[0], data.length);
                if (pos >= data.length) {
                    return null;
                }
                byte flag = data[pos];
                if (flag != 'n' && flag != 'f') {
                    return null;
                }
                pos++;
                long objectNumber = subsectionStart + i;
                if (objectNumber > Integer.MAX_VALUE) {
                    return null;
                }
                if (flag == 'n') {
                    offsets.putIfAbsent((int) objectNumber, entryOffset);
                }
            }
        }
        pos = skipWhitespaceAndComments(data, pos, data.length);
        if (pos + 1 >= data.length || data[pos] != '<' || data[pos + 1] != '<') {
            return null;
        }
        PdfParser parser = new PdfParser(data, pos, data.length);
        try {
            PdfValue value = parser.parseValue(0);
            if (value instanceof PdfDict trailer) {
                return new XrefSection(trailer);
            }
        } catch (PdfParseException _) {
            addWarningOnce(
                    documentFindings,
                    "XREF_TRAILER_PARSE_ERROR",
                    "Trailer dictionary could not be parsed");
        }
        return null;
    }

    private static Long readInteger(byte[] data, int[] cursor, int limit) {
        int pos = cursor[0];
        int start = pos;
        if (pos < limit && (data[pos] == '+' || data[pos] == '-')) {
            pos++;
        }
        int digitStart = pos;
        while (pos < limit && data[pos] >= '0' && data[pos] <= '9') {
            pos++;
        }
        if (pos == digitStart) {
            return null;
        }
        String token = new String(data, start, pos - start, StandardCharsets.ISO_8859_1);
        cursor[0] = pos;
        return parseLongToken(token);
    }

    private static long findStartxrefValue(byte[] data) {
        byte[] keyword = "startxref".getBytes(StandardCharsets.ISO_8859_1);
        int index = lastIndexOf(data, keyword);
        if (index < 0) {
            return -1;
        }
        int pos = skipWhitespaceAndComments(data, index + keyword.length, data.length);
        int[] cursor = {pos};
        Long value = readInteger(data, cursor, data.length);
        return value == null ? -1 : value;
    }

    private record ScannedObject(int number, int offset, int bodyStart, int bodyEnd) {}

    private record ObjectHeader(int number, int start, int bodyStart) {}

    private static List<ScannedObject> scanObjects(byte[] data) {
        List<ScannedObject> objects = new ArrayList<>();
        int pos = 0;
        while (pos < data.length && objects.size() < MAX_OBJECTS) {
            ObjectHeader header = findNextObjectHeader(data, pos);
            if (header == null) {
                break;
            }
            int headerLimit = header.bodyStart;
            int endObj = findObjectEnd(data, headerLimit);
            if (endObj < 0) {
                objects.add(new ScannedObject(
                        header.number, header.start, headerLimit, data.length));
                break;
            }
            int after = Math.min(data.length, endObj + 6);
            objects.add(new ScannedObject(header.number, header.start, headerLimit, endObj));
            pos = after;
        }
        return objects;
    }

    private static ScannedObject scanObjectAt(byte[] data, int offset) {
        ObjectHeader header = parseObjectHeaderAt(data, offset);
        if (header == null) {
            return null;
        }
        int endObj = findObjectEnd(data, header.bodyStart);
        if (endObj < 0) {
            return new ScannedObject(header.number, offset, header.bodyStart, data.length);
        }
        return new ScannedObject(header.number, offset, header.bodyStart, endObj);
    }

    private static ObjectHeader findNextObjectHeader(byte[] data, int from) {
        for (int i = from; i < data.length; i++) {
            byte b = data[i];
            if (b < '0' || b > '9') {
                continue;
            }
            if (i > 0 && isNameChar(data[i - 1])) {
                continue;
            }
            ObjectHeader header = parseObjectHeaderAt(data, i);
            if (header != null) {
                return header;
            }
        }
        return null;
    }

    private static ObjectHeader parseObjectHeaderAt(byte[] data, int offset) {
        int start = offset;
        int pos = skipWhitespace(data, offset, data.length);
        int[] cursor = {pos};
        Long number = readInteger(data, cursor, data.length);
        if (number == null || number < 0 || number > Integer.MAX_VALUE) {
            return null;
        }
        int afterNumber = cursor[0];
        if (afterNumber < data.length && !isWhitespace(data[afterNumber])) {
            return null;
        }
        pos = skipWhitespace(data, afterNumber, data.length);
        cursor[0] = pos;
        Long generation = readInteger(data, cursor, data.length);
        if (generation == null || generation < 0 || generation > Integer.MAX_VALUE) {
            return null;
        }
        int afterGen = cursor[0];
        if (afterGen < data.length && !isWhitespace(data[afterGen])) {
            return null;
        }
        pos = skipWhitespace(data, afterGen, data.length);
        if (pos + 3 > data.length) {
            return null;
        }
        if (data[pos] != 'o' || data[pos + 1] != 'b' || data[pos + 2] != 'j') {
            return null;
        }
        int afterObj = pos + 3;
        if (afterObj < data.length && !isWhitespace(data[afterObj]) && !isDelimiter(data[afterObj])) {
            return null;
        }
        return new ObjectHeader(number.intValue(), start, afterObj);
    }

    private static final byte[] KW_ENDOBJ = "endobj".getBytes(StandardCharsets.ISO_8859_1);
    private static final byte[] KW_STREAM = "stream".getBytes(StandardCharsets.ISO_8859_1);
    private static final byte[] KW_ENDSTREAM = "endstream".getBytes(StandardCharsets.ISO_8859_1);

    private static int findObjectEnd(byte[] data, int from) {
        int pos = from;
        int len = data.length;
        while (pos < len) {
            byte b = data[pos];
            if (b == 'e' && matchesWordAt(data, pos, KW_ENDOBJ)) {
                return pos;
            }
            if (b == 's' && matchesWordAt(data, pos, KW_STREAM)) {
                int endStream = findWordFrom(data, pos + KW_STREAM.length, KW_ENDSTREAM);
                if (endStream < 0) {
                    return -1;
                }
                pos = endStream + KW_ENDSTREAM.length;
                continue;
            }
            pos++;
        }
        return -1;
    }

    private static boolean matchesWordAt(byte[] data, int pos, byte[] word) {
        int after = pos + word.length;
        if (after > data.length) {
            return false;
        }
        if (pos > 0 && isNameChar(data[pos - 1])) {
            return false;
        }
        if (after < data.length && isNameChar(data[after])) {
            return false;
        }
        for (int i = 0; i < word.length; i++) {
            if (data[pos + i] != word[i]) {
                return false;
            }
        }
        return true;
    }

    private static int findWordFrom(byte[] data, int from, byte[] word) {
        int limit = data.length - word.length;
        byte first = word[0];
        for (int i = from; i <= limit; i++) {
            if (data[i] == first && matchesWordAt(data, i, word)) {
                return i;
            }
        }
        return -1;
    }

    private static int findKeyword(byte[] data, int from, String keyword) {
        byte[] bytes = keyword.getBytes(StandardCharsets.ISO_8859_1);
        int pos = from;
        while (pos <= data.length - bytes.length) {
            int found = indexOf(data, pos, data.length, bytes);
            if (found < 0) {
                return -1;
            }
            boolean leftOk = found == 0 || !isNameChar(data[found - 1]);
            int after = found + bytes.length;
            boolean rightOk = after >= data.length || !isNameChar(data[after]);
            if (leftOk && rightOk) {
                return found;
            }
            pos = found + 1;
        }
        return -1;
    }

    private static boolean containsPdfName(byte[] data, int from, int limit, String name) {
        byte[] bytes = ("/" + name).getBytes(StandardCharsets.ISO_8859_1);
        int pos = from;
        while (pos <= limit - bytes.length) {
            int found = indexOf(data, pos, limit, bytes);
            if (found < 0) {
                return false;
            }
            int after = found + bytes.length;
            if (after >= limit || !isPdfNameChar(data[after])) {
                return true;
            }
            pos = found + 1;
        }
        return false;
    }

    private static boolean containsPdfNameInObject(ScannedObject obj, byte[] data, String name) {
        return containsPdfName(data, obj.bodyStart(), obj.bodyEnd(), name);
    }

    private static boolean startsWithKeyword(byte[] data, int pos, int limit, String keyword) {
        if (pos < 0 || pos + keyword.length() > limit) {
            return false;
        }
        for (int i = 0; i < keyword.length(); i++) {
            if (data[pos + i] != (byte) keyword.charAt(i)) {
                return false;
            }
        }
        int after = pos + keyword.length();
        return after >= limit || !isNameChar(data[after]);
    }

    // ---------------------------------------------------------------------
    // Contents hex decoding and CMS DER parsing
    // ---------------------------------------------------------------------

    private static byte[] decodeHexContents(
            byte[] data, int tokenStart, int tokenEnd, List<Finding> findings) {
        if (tokenStart < 0 || tokenEnd > data.length || tokenEnd - tokenStart < 2
                || data[tokenStart] != '<' || data[tokenEnd - 1] != '>') {
            findings.add(new Finding(
                    "CONTENTS_HEX_INVALID",
                    CheckStatus.FAIL,
                    "/Contents is not a valid hex string token"));
            return null;
        }
        int start = tokenStart + 1;
        int end = tokenEnd - 1;
        long digits = 0;
        for (int i = start; i < end; i++) {
            byte b = data[i];
            if (hexDigit(b) >= 0) {
                digits++;
                if (digits > MAX_CONTENTS_BYTES * 2L) {
                    findings.add(new Finding(
                            "CONTENTS_TOO_LARGE",
                            CheckStatus.FAIL,
                            "/Contents exceeds the " + MAX_CONTENTS_BYTES + " byte parsing cap"));
                    return null;
                }
            } else if (!isWhitespace(b)) {
                findings.add(new Finding(
                        "CONTENTS_HEX_INVALID",
                        CheckStatus.FAIL,
                        "/Contents contains a non-hex character"));
                return null;
            }
        }
        if ((digits & 1L) != 0) {
            findings.add(new Finding(
                    "CONTENTS_HEX_INVALID",
                    CheckStatus.FAIL,
                    "/Contents contains an odd number of hex digits"));
            return null;
        }
        int decodedLength = (int) (digits / 2);
        byte[] decoded = new byte[decodedLength];
        int out = 0;
        int high = -1;
        for (int i = start; i < end; i++) {
            int digit = hexDigit(data[i]);
            if (digit < 0) {
                continue;
            }
            if (high < 0) {
                high = digit;
            } else {
                decoded[out++] = (byte) ((high << 4) | digit);
                high = -1;
            }
        }
        return decoded;
    }

    private record DerTlv(
            int tag, int start, int contentStart, int contentEnd, int end) {}

    private static final class DerException extends Exception {
        private static final long serialVersionUID = 1L;

        DerException(String message) {
            super(message);
        }
    }

    private static final class DerReader {
        private final byte[] data;
        private final int limit;
        private int pos;

        DerReader(byte[] data, int start, int limit) {
            this.data = data;
            this.pos = start;
            this.limit = limit;
        }

        boolean hasRemaining() {
            return pos < limit;
        }

        DerTlv read() throws DerException {
            if (pos >= limit) {
                throw new DerException("Unexpected end of DER");
            }
            int start = pos;
            int tag = data[pos++] & 0xFF;
            if ((tag & 0x1F) == 0x1F) {
                throw new DerException("High-tag-number DER tags are unsupported");
            }
            if (pos >= limit) {
                throw new DerException("Truncated DER length");
            }
            int firstLength = data[pos++] & 0xFF;
            long length;
            if (firstLength < 0x80) {
                length = firstLength;
            } else if (firstLength == 0x80) {
                throw new DerException("Indefinite DER length is not permitted");
            } else {
                int lengthBytes = firstLength & 0x7F;
                if (lengthBytes > 4 || pos + lengthBytes > limit) {
                    throw new DerException("Invalid DER length field");
                }
                if (data[pos] == 0 && lengthBytes > 1) {
                    throw new DerException("Non-minimal DER length encoding");
                }
                length = 0;
                for (int i = 0; i < lengthBytes; i++) {
                    length = (length << 8) | (data[pos++] & 0xFF);
                }
                if (length < 0x80) {
                    throw new DerException("Non-minimal DER long-form length");
                }
            }
            if (length > limit - pos) {
                throw new DerException("DER length exceeds available bytes");
            }
            int contentStart = pos;
            int contentEnd = contentStart + (int) length;
            pos = contentEnd;
            return new DerTlv(tag, start, contentStart, contentEnd, pos);
        }
    }

    private record CmsData(
            String digestAlgorithmName,
            String signerDigestOid,
            byte[] eContent,
            byte[] messageDigestAttribute,
            byte[] signedAttributesDer,
            String signatureAlgorithmOid,
            byte[] signatureAlgorithmParams,
            byte[] signatureBytes,
            List<byte[]> certificateDers,
            boolean sidIssuerSerial,
            byte[] sidIssuerDer,
            BigInteger sidSerial,
            byte[] sidSubjectKeyId) {}

    private static CmsData parseCms(byte[] contents, List<Finding> findings) {
        DerTlv outer;
        int outerEnd;
        try {
            DerReader top = new DerReader(contents, 0, contents.length);
            outer = top.read();
            outerEnd = outer.end();
        } catch (DerException e) {
            findings.add(new Finding(
                    "CMS_DER_INVALID",
                    CheckStatus.FAIL,
                    "Truncated or malformed outer DER: " + e.getMessage()));
            return null;
        }

        boolean nonZeroTrailing = false;
        for (int i = outerEnd; i < contents.length; i++) {
            if (contents[i] != 0) {
                nonZeroTrailing = true;
                break;
            }
        }
        if (nonZeroTrailing) {
            findings.add(new Finding(
                    "CMS_TRAILING_NONZERO_PADDING",
                    CheckStatus.WARNING,
                    "Non-zero bytes follow the outer CMS DER object in /Contents"));
        }
        if (outer.tag() != 0x30) {
            findings.add(new Finding(
                    "CMS_DER_INVALID",
                    CheckStatus.FAIL,
                    "ContentInfo is not a DER SEQUENCE"));
            return null;
        }

        try {
            return parseContentInfo(contents, outer);
        } catch (DerException | RuntimeException e) {
            String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            findings.add(new Finding(
                    "CMS_PARSE_ERROR",
                    CheckStatus.FAIL,
                    "CMS SignedData parsing failed: " + reason));
            return null;
        }
    }

    private static CmsData parseContentInfo(byte[] data, DerTlv contentInfo)
            throws DerException {
        DerReader ci = new DerReader(data, contentInfo.contentStart(), contentInfo.contentEnd());
        DerTlv typeOidTlv = ci.read();
        if (typeOidTlv.tag() != 0x06) {
            throw new DerException("ContentInfo contentType is not an OID");
        }
        String contentType = decodeOid(data, typeOidTlv);
        if (!"1.2.840.113549.1.7.2".equals(contentType)) {
            throw new DerException("ContentInfo is not SignedData (1.2.840.113549.1.7.2)");
        }
        DerTlv content = ci.read();
        if (content.tag() != 0xA0) {
            throw new DerException("ContentInfo content is not [0] explicit");
        }
        DerReader contentReader = new DerReader(data, content.contentStart(), content.contentEnd());
        DerTlv signedDataTlv = contentReader.read();
        if (signedDataTlv.tag() != 0x30) {
            throw new DerException("SignedData is not a DER SEQUENCE");
        }
        return parseSignedData(data, signedDataTlv, 2);
    }

    private static CmsData parseSignedData(
            byte[] data, DerTlv signedDataTlv, int depth)
            throws DerException {
        checkDepth(depth);
        DerReader reader = new DerReader(
                data, signedDataTlv.contentStart(), signedDataTlv.contentEnd());
        DerTlv version = reader.read();
        if (version.tag() != 0x02) {
            throw new DerException("SignedData version is not an INTEGER");
        }
        DerTlv digestAlgorithms = reader.read();
        if (digestAlgorithms.tag() != 0x31) {
            throw new DerException("SignedData digestAlgorithms is not a SET");
        }
        validateDigestAlgorithms(data, digestAlgorithms, depth + 1);
        DerTlv encap = reader.read();
        if (encap.tag() != 0x30) {
            throw new DerException("encapContentInfo is not a SEQUENCE");
        }
        byte[] eContent = parseEncapContentInfo(data, encap);

        List<byte[]> certs = new ArrayList<>();
        DerTlv signerInfos = null;
        while (reader.hasRemaining()) {
            DerTlv next = reader.read();
            if (next.tag() == 0xA0) {
                parseCertificates(data, next, certs);
            } else if (next.tag() == 0xA1) {
                // CRLs are not needed for preflight verification.
            } else if (next.tag() == 0x31) {
                signerInfos = next;
            } else {
                throw new DerException("Unexpected element in SignedData");
            }
        }
        if (signerInfos == null || signerInfos.contentStart() == signerInfos.contentEnd()) {
            throw new DerException("SignedData has no signerInfos");
        }
        DerReader signerReader = new DerReader(
                data, signerInfos.contentStart(), signerInfos.contentEnd());
        DerTlv signerInfo = signerReader.read();
        if (signerInfo.tag() != 0x30) {
            throw new DerException("SignerInfo is not a SEQUENCE");
        }
        return parseSignerInfo(data, signerInfo, eContent, certs, depth + 1);
    }

    private static void validateDigestAlgorithms(byte[] data, DerTlv digestAlgorithms, int depth)
            throws DerException {
        checkDepth(depth);
        DerReader reader = new DerReader(
                data, digestAlgorithms.contentStart(), digestAlgorithms.contentEnd());
        if (!reader.hasRemaining()) {
            throw new DerException("SignedData digestAlgorithms SET is empty");
        }
        int count = 0;
        while (reader.hasRemaining()) {
            count++;
            if (count > MAX_CERTIFICATES) {
                throw new DerException("digestAlgorithms entry limit exceeded");
            }
            DerTlv algorithm = reader.read();
            if (algorithm.tag() != 0x30) {
                throw new DerException("digestAlgorithm identifier is not a SEQUENCE");
            }
            readAlgorithmOid(data, algorithm);
        }
    }

    private static byte[] parseEncapContentInfo(byte[] data, DerTlv encap) throws DerException {
        DerReader reader = new DerReader(data, encap.contentStart(), encap.contentEnd());
        DerTlv contentType = reader.read();
        if (contentType.tag() != 0x06) {
            throw new DerException("eContentType is not an OID");
        }
        if (!reader.hasRemaining()) {
            return null;
        }
        DerTlv eContentWrapper = reader.read();
        if (eContentWrapper.tag() != 0xA0) {
            throw new DerException("eContent is not [0] explicit");
        }
        DerReader wrapperReader = new DerReader(
                data, eContentWrapper.contentStart(), eContentWrapper.contentEnd());
        DerTlv octets = wrapperReader.read();
        if (octets.tag() != 0x04) {
            throw new DerException("eContent is not an OCTET STRING");
        }
        return Arrays.copyOfRange(data, octets.contentStart(), octets.contentEnd());
    }

    private static void parseCertificates(byte[] data, DerTlv certificates, List<byte[]> certs)
            throws DerException {
        DerReader reader = new DerReader(
                data, certificates.contentStart(), certificates.contentEnd());
        while (reader.hasRemaining()) {
            DerTlv cert = reader.read();
            if (cert.tag() != 0x30) {
                throw new DerException("Certificate is not a SEQUENCE");
            }
            if (certs.size() >= MAX_CERTIFICATES) {
                throw new DerException("Certificate count limit exceeded");
            }
            int length = cert.end() - cert.start();
            if (length > MAX_CERT_BYTES) {
                throw new DerException("Certificate size limit exceeded");
            }
            certs.add(Arrays.copyOfRange(data, cert.start(), cert.end()));
        }
    }

    private static CmsData parseSignerInfo(
            byte[] data,
            DerTlv signerInfo,
            byte[] eContent,
            List<byte[]> certs,
            int depth) throws DerException {
        checkDepth(depth);
        DerReader reader = new DerReader(data, signerInfo.contentStart(), signerInfo.contentEnd());
        DerTlv version = reader.read();
        if (version.tag() != 0x02) {
            throw new DerException("SignerInfo version is not an INTEGER");
        }
        DerTlv sid = reader.read();
        boolean sidIssuerSerial = sid.tag() == 0x30;
        byte[] sidIssuer = null;
        BigInteger sidSerial = null;
        byte[] sidSubjectKeyId = null;
        if (sid.tag() == 0x30) {
            DerReader sidReader = new DerReader(data, sid.contentStart(), sid.contentEnd());
            DerTlv issuer = sidReader.read();
            if (issuer.tag() != 0x30) {
                throw new DerException("SignerIdentifier issuer is not a Name");
            }
            sidIssuer = Arrays.copyOfRange(data, issuer.start(), issuer.end());
            DerTlv serialTlv = sidReader.read();
            if (serialTlv.tag() != 0x02) {
                throw new DerException("SignerIdentifier serialNumber is not an INTEGER");
            }
            sidSerial = new BigInteger(Arrays.copyOfRange(
                    data, serialTlv.contentStart(), serialTlv.contentEnd()));
        } else if (sid.tag() == 0x80) {
            sidSubjectKeyId = Arrays.copyOfRange(
                    data, sid.contentStart(), sid.contentEnd());
        } else {
            throw new DerException("Unsupported SignerIdentifier form");
        }

        DerTlv digestAlgTlv = reader.read();
        if (digestAlgTlv.tag() != 0x30) {
            throw new DerException("SignerInfo digestAlgorithm is not a SEQUENCE");
        }
        String digestOid = readAlgorithmOid(data, digestAlgTlv);
        String digestName = digestNameForOid(digestOid);

        DerTlv signedAttrsTlv = reader.read();
        byte[] signedAttrsDer = null;
        byte[] messageDigest = null;
        if (signedAttrsTlv.tag() == 0xA0) {
            byte[] signedAttrContent = Arrays.copyOfRange(
                    data, signedAttrsTlv.contentStart(), signedAttrsTlv.contentEnd());
            signedAttrsDer = encodeDerTlv(0x31, signedAttrContent);
            messageDigest = extractMessageDigest(data, signedAttrsTlv, depth + 1);
            DerTlv next = reader.read();
            signedAttrsTlv = next;
        }
        if (signedAttrsTlv.tag() != 0x30) {
            throw new DerException("SignerInfo signatureAlgorithm is not a SEQUENCE");
        }
        DerReader algReader = new DerReader(
                data, signedAttrsTlv.contentStart(), signedAttrsTlv.contentEnd());
        DerTlv algOidTlv = algReader.read();
        if (algOidTlv.tag() != 0x06) {
            throw new DerException("signatureAlgorithm OID missing");
        }
        String sigAlgOid = decodeOid(data, algOidTlv);
        byte[] sigParams = null;
        if (algReader.hasRemaining()) {
            DerTlv params = algReader.read();
            sigParams = Arrays.copyOfRange(data, params.start(), params.end());
        }
        DerTlv signatureTlv = reader.read();
        if (signatureTlv.tag() != 0x04) {
            throw new DerException("SignerInfo signature is not an OCTET STRING");
        }
        byte[] signatureBytes = Arrays.copyOfRange(
                data, signatureTlv.contentStart(), signatureTlv.contentEnd());

        return new CmsData(
                digestName,
                digestOid,
                eContent,
                messageDigest,
                signedAttrsDer,
                sigAlgOid,
                sigParams,
                signatureBytes,
                certs,
                sidIssuerSerial,
                sidIssuer,
                sidSerial,
                sidSubjectKeyId);
    }

    private static byte[] extractMessageDigest(
            byte[] data, DerTlv signedAttrs, int depth) throws DerException {
        checkDepth(depth);
        DerReader attrs = new DerReader(
                data, signedAttrs.contentStart(), signedAttrs.contentEnd());
        byte[] found = null;
        int count = 0;
        while (attrs.hasRemaining()) {
            count++;
            if (count > MAX_ATTRIBUTES) {
                throw new DerException("Signed attribute count limit exceeded");
            }
            DerTlv attr = attrs.read();
            if (attr.tag() != 0x30) {
                throw new DerException("Signed attribute is not a SEQUENCE");
            }
            DerReader attrReader = new DerReader(data, attr.contentStart(), attr.contentEnd());
            DerTlv attrType = attrReader.read();
            if (attrType.tag() != 0x06) {
                throw new DerException("Signed attribute type is not an OID");
            }
            String oid = decodeOid(data, attrType);
            DerTlv values = attrReader.read();
            if (values.tag() != 0x31) {
                throw new DerException("Signed attribute values are not a SET");
            }
            if ("1.2.840.113549.1.9.4".equals(oid)) {
                DerReader valuesReader = new DerReader(
                        data, values.contentStart(), values.contentEnd());
                DerTlv digestValue = valuesReader.read();
                if (digestValue.tag() != 0x04) {
                    throw new DerException("messageDigest attribute is not an OCTET STRING");
                }
                found = Arrays.copyOfRange(
                        data, digestValue.contentStart(), digestValue.contentEnd());
            }
        }
        return found;
    }

    private static String readAlgorithmOid(byte[] data, DerTlv algorithmIdentifier)
            throws DerException {
        DerReader reader = new DerReader(
                data, algorithmIdentifier.contentStart(), algorithmIdentifier.contentEnd());
        DerTlv oid = reader.read();
        if (oid.tag() != 0x06) {
            throw new DerException("AlgorithmIdentifier OID missing");
        }
        return decodeOid(data, oid);
    }

    private static void checkDepth(int depth) throws DerException {
        if (depth > MAX_DER_DEPTH) {
            throw new DerException("DER nesting depth limit exceeded");
        }
    }

    private static String decodeOid(byte[] data, DerTlv oid) throws DerException {
        if (oid.tag() != 0x06 || oid.contentStart() == oid.contentEnd()) {
            throw new DerException("Invalid OID encoding");
        }
        int start = oid.contentStart();
        int end = oid.contentEnd();
        List<Long> arcs = new ArrayList<>();
        long value = 0;
        boolean inArc = false;
        int arcBytes = 0;
        for (int i = start; i < end; i++) {
            int b = data[i] & 0xFF;
            arcBytes++;
            if (arcBytes > 8) {
                throw new DerException("OID arc too large");
            }
            value = (value << 7) | (b & 0x7F);
            inArc = true;
            if ((b & 0x80) == 0) {
                arcs.add(value);
                value = 0;
                inArc = false;
                arcBytes = 0;
            }
        }
        if (inArc || arcs.isEmpty()) {
            throw new DerException("Truncated OID arc");
        }
        long firstCombined = arcs.get(0);
        long first;
        long second;
        if (firstCombined < 40) {
            first = 0;
            second = firstCombined;
        } else if (firstCombined < 80) {
            first = 1;
            second = firstCombined - 40;
        } else {
            first = 2;
            second = firstCombined - 80;
        }
        StringBuilder builder = new StringBuilder();
        builder.append(first).append('.').append(second);
        for (int i = 1; i < arcs.size(); i++) {
            builder.append('.').append(arcs.get(i));
        }
        return builder.toString();
    }

    private static String digestNameForOid(String oid) {
        return switch (oid) {
            case "1.3.14.3.2.26" -> "SHA-1";
            case "2.16.840.1.101.3.4.2.1" -> "SHA-256";
            case "2.16.840.1.101.3.4.2.2" -> "SHA-384";
            case "2.16.840.1.101.3.4.2.3" -> "SHA-512";
            default -> "";
        };
    }

    private static String jcaDigestName(String oid) {
        return switch (oid) {
            case "1.3.14.3.2.26" -> "SHA-1";
            case "2.16.840.1.101.3.4.2.1" -> "SHA-256";
            case "2.16.840.1.101.3.4.2.2" -> "SHA-384";
            case "2.16.840.1.101.3.4.2.3" -> "SHA-512";
            default -> "";
        };
    }

    private static byte[] encodeDerTlv(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(content.length + 6);
        out.write(tag);
        int length = content.length;
        if (length < 0x80) {
            out.write(length);
        } else if (length <= 0xFF) {
            out.write(0x81);
            out.write(length);
        } else if (length <= 0xFFFF) {
            out.write(0x82);
            out.write((length >> 8) & 0xFF);
            out.write(length & 0xFF);
        } else if (length <= 0xFF_FFFF) {
            out.write(0x83);
            out.write((length >> 16) & 0xFF);
            out.write((length >> 8) & 0xFF);
            out.write(length & 0xFF);
        } else {
            out.write(0x84);
            out.write((length >> 24) & 0xFF);
            out.write((length >> 16) & 0xFF);
            out.write((length >> 8) & 0xFF);
            out.write(length & 0xFF);
        }
        out.writeBytes(content);
        return out.toByteArray();
    }

    // ---------------------------------------------------------------------
    // Cryptographic evaluation
    // ---------------------------------------------------------------------

    private static CheckStatus evaluateDigest(
            byte[] data,
            CmsData cms,
            String subFilter,
            boolean byteRangeValid,
            ByteRangeValidation validation,
            List<Finding> findings) {
        if (!byteRangeValid) {
            return CheckStatus.FAIL;
        }
        String jcaDigest = jcaDigestName(cms.signerDigestOid());
        if (jcaDigest.isEmpty()) {
            findings.add(new Finding(
                    "DIGEST_ALGORITHM_UNSUPPORTED",
                    CheckStatus.UNSUPPORTED,
                    "Unsupported CMS digest algorithm OID: " + cms.signerDigestOid()));
            return CheckStatus.UNSUPPORTED;
        }

        return switch (subFilter) {
            case "adbe.pkcs7.detached", "ETSI.CAdES.detached" -> {
                if (cms.messageDigestAttribute() == null) {
                    findings.add(new Finding(
                            "CMS_MESSAGE_DIGEST_MISSING",
                            CheckStatus.FAIL,
                            "Signed attributes contain no messageDigest attribute"));
                    yield CheckStatus.FAIL;
                }
                byte[] computed = computeByteRangeDigest(
                        data, jcaDigest,
                        validation.firstEnd(), validation.secondStart(), validation.signedEnd(),
                        findings);
                if (computed == null) {
                    yield CheckStatus.FAIL;
                }
                yield compareDigests(computed, cms.messageDigestAttribute(), findings);
            }
            case "adbe.pkcs7.sha1" -> {
                byte[] expected = cms.eContent() != null
                        ? cms.eContent()
                        : cms.messageDigestAttribute();
                if (expected == null) {
                    findings.add(new Finding(
                            "CMS_CONTENT_MISSING",
                            CheckStatus.FAIL,
                            "adbe.pkcs7.sha1 has neither eContent nor messageDigest"));
                    yield CheckStatus.FAIL;
                }
                byte[] computed = computeByteRangeDigest(
                        data, jcaDigest,
                        validation.firstEnd(), validation.secondStart(), validation.signedEnd(),
                        findings);
                if (computed == null) {
                    yield CheckStatus.FAIL;
                }
                yield compareDigests(computed, expected, findings);
            }
            default -> {
                findings.add(new Finding(
                        "SUB_FILTER_UNSUPPORTED",
                        CheckStatus.UNSUPPORTED,
                        "Unsupported signature /SubFilter: " + subFilter));
                yield CheckStatus.UNSUPPORTED;
            }
        };
    }

    private static byte[] computeByteRangeDigest(
            byte[] data,
            String jcaDigest,
            long firstEnd,
            long secondStart,
            long signedEnd,
            List<Finding> findings) {
        try {
            MessageDigest digest = MessageDigest.getInstance(jcaDigest);
            int firstLength = (int) firstEnd;
            int secondLength = (int) (signedEnd - secondStart);
            digest.update(data, 0, firstLength);
            digest.update(data, (int) secondStart, secondLength);
            return digest.digest();
        } catch (GeneralSecurityException _) {
            findings.add(new Finding(
                    "DIGEST_ALGORITHM_UNAVAILABLE",
                    CheckStatus.UNSUPPORTED,
                    "JCA digest unavailable: " + jcaDigest));
            return null;
        }
    }

    private static CheckStatus compareDigests(
            byte[] computed, byte[] expected, List<Finding> findings) {
        if (MessageDigest.isEqual(computed, expected)) {
            return CheckStatus.PASS;
        }
        findings.add(new Finding(
                "DIGEST_MISMATCH",
                CheckStatus.FAIL,
                "CMS messageDigest does not match the byte range digest"));
        return CheckStatus.FAIL;
    }

    private static CheckStatus evaluateEmbeddedSignature(CmsData cms, List<Finding> findings) {
        List<X509Certificate> certificates = parseCertificates(cms.certificateDers(), findings);
        if (certificates.isEmpty()) {
            findings.add(new Finding(
                    "EMBEDDED_CERTIFICATE_MISSING",
                    CheckStatus.FAIL,
                    "CMS SignedData contains no usable embedded certificate"));
            return CheckStatus.FAIL;
        }
        List<X509Certificate> candidates = selectCertificates(cms, certificates);
        if (candidates.isEmpty()) {
            findings.add(new Finding(
                    "EMBEDDED_CERTIFICATE_NOT_MATCHED",
                    CheckStatus.FAIL,
                    "No embedded certificate matches the SignerIdentifier"));
            return CheckStatus.FAIL;
        }
        SignatureAlgorithm algorithm = resolveSignatureAlgorithm(cms, findings);
        if (algorithm == null) {
            return CheckStatus.UNSUPPORTED;
        }
        byte[] signedBytes = cms.signedAttributesDer();
        if (signedBytes == null) {
            if (cms.eContent() == null) {
                findings.add(new Finding(
                        "CMS_SIGNED_ATTRIBUTES_MISSING",
                        CheckStatus.FAIL,
                        "SignerInfo has neither signedAttrs nor encapsulated content"));
                return CheckStatus.FAIL;
            }
            signedBytes = cms.eContent();
        }
        for (X509Certificate certificate : candidates) {
            try {
                Signature verifier = Signature.getInstance(algorithm.jcaName());
                if (algorithm.parameters() != null) {
                    verifier.setParameter(algorithm.parameters());
                }
                verifier.initVerify(certificate.getPublicKey());
                verifier.update(signedBytes);
                if (verifier.verify(cms.signatureBytes())) {
                    return CheckStatus.PASS;
                }
            } catch (GeneralSecurityException | RuntimeException _) {
                // Try the next candidate certificate before failing closed.
            }
        }
        findings.add(new Finding(
                "EMBEDDED_KEY_SIGNATURE_INVALID",
                CheckStatus.FAIL,
                "CMS signature did not verify with the embedded certificate public key"));
        return CheckStatus.FAIL;
    }

    private static List<X509Certificate> parseCertificates(
            List<byte[]> certDers, List<Finding> findings) {
        List<X509Certificate> certificates = new ArrayList<>();
        try {
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            for (byte[] der : certDers) {
                try {
                    ByteArrayInputStream input = new ByteArrayInputStream(der);
                    Object parsed = factory.generateCertificate(input);
                    if (parsed instanceof X509Certificate cert) {
                        certificates.add(cert);
                    }
                } catch (CertificateException _) {
                    findings.add(new Finding(
                            "CERTIFICATE_PARSE_ERROR",
                            CheckStatus.WARNING,
                            "An embedded certificate could not be parsed"));
                }
            }
        } catch (CertificateException _) {
            findings.add(new Finding(
                    "CERTIFICATE_FACTORY_UNAVAILABLE",
                    CheckStatus.UNSUPPORTED,
                    "X.509 CertificateFactory is unavailable"));
        }
        return certificates;
    }

    private static List<X509Certificate> selectCertificates(
            CmsData cms, List<X509Certificate> certificates) {
        List<X509Certificate> matches = new ArrayList<>();
        if (cms.sidIssuerSerial() && cms.sidSerial() != null) {
            for (X509Certificate cert : certificates) {
                if (!cms.sidSerial().equals(cert.getSerialNumber())) {
                    continue;
                }
                if (cms.sidIssuerDer() != null) {
                    X500Principal issuer = cert.getIssuerX500Principal();
                    if (Arrays.equals(issuer.getEncoded(), cms.sidIssuerDer())) {
                        matches.add(cert);
                    }
                }
            }
        } else if (cms.sidSubjectKeyId() != null) {
            byte[] keyId = cms.sidSubjectKeyId();
            for (X509Certificate cert : certificates) {
                byte[] extension = cert.getExtensionValue("2.5.29.14");
                if (extension != null && containsBytes(extension, keyId)) {
                    matches.add(cert);
                }
            }
        }
        if (matches.isEmpty() && certificates.size() == 1) {
            matches.add(certificates.get(0));
        }
        if (matches.isEmpty()) {
            matches.addAll(certificates);
        }
        return matches;
    }

    private static boolean containsBytes(byte[] haystack, byte[] needle) {
        if (needle.length == 0 || needle.length > haystack.length) {
            return false;
        }
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private record SignatureAlgorithm(String jcaName, PSSParameterSpec parameters) {}

    private static SignatureAlgorithm resolveSignatureAlgorithm(
            CmsData cms, List<Finding> findings) {
        String oid = cms.signatureAlgorithmOid();
        String digestName = jcaDigestName(cms.signerDigestOid());
        if (digestName.isEmpty()) {
            digestName = switch (oid) {
                case "1.2.840.113549.1.1.5", "1.2.840.10045.4.1" -> "SHA-1";
                case "1.2.840.113549.1.1.11", "1.2.840.10045.4.3.2" -> "SHA-256";
                case "1.2.840.113549.1.1.12", "1.2.840.10045.4.3.3" -> "SHA-384";
                case "1.2.840.113549.1.1.13", "1.2.840.10045.4.3.4" -> "SHA-512";
                default -> "";
            };
        }
        if (digestName.isEmpty()) {
            findings.add(new Finding(
                    "SIGNATURE_ALGORITHM_UNSUPPORTED",
                    CheckStatus.UNSUPPORTED,
                    "Unsupported CMS signature algorithm OID: " + oid));
            return null;
        }
        return switch (oid) {
            case "1.2.840.113549.1.1.1" -> {
                String rsaName = switch (digestName) {
                    case "SHA-1" -> "SHA1withRSA";
                    case "SHA-256" -> "SHA256withRSA";
                    case "SHA-384" -> "SHA384withRSA";
                    case "SHA-512" -> "SHA512withRSA";
                    default -> "";
                };
                if (rsaName.isEmpty()) {
                    findings.add(new Finding(
                            "SIGNATURE_ALGORITHM_UNSUPPORTED",
                            CheckStatus.UNSUPPORTED,
                            "rsaEncryption has unsupported digest " + digestName));
                    yield null;
                }
                yield new SignatureAlgorithm(rsaName, null);
            }
            case "1.2.840.113549.1.1.5" -> new SignatureAlgorithm("SHA1withRSA", null);
            case "1.2.840.113549.1.1.11" -> new SignatureAlgorithm("SHA256withRSA", null);
            case "1.2.840.113549.1.1.12" -> new SignatureAlgorithm("SHA384withRSA", null);
            case "1.2.840.113549.1.1.13" -> new SignatureAlgorithm("SHA512withRSA", null);
            case "1.2.840.10045.4.1" -> new SignatureAlgorithm("SHA1withECDSA", null);
            case "1.2.840.10045.4.3.1" -> new SignatureAlgorithm("SHA224withECDSA", null);
            case "1.2.840.10045.4.3.2" -> new SignatureAlgorithm("SHA256withECDSA", null);
            case "1.2.840.10045.4.3.3" -> new SignatureAlgorithm("SHA384withECDSA", null);
            case "1.2.840.10045.4.3.4" -> new SignatureAlgorithm("SHA512withECDSA", null);
            case "1.2.840.113549.1.1.10" -> resolvePss(cms.signatureAlgorithmParams(), findings);
            default -> {
                findings.add(new Finding(
                        "SIGNATURE_ALGORITHM_UNSUPPORTED",
                        CheckStatus.UNSUPPORTED,
                        "Unsupported CMS signature algorithm OID: " + oid));
                yield null;
            }
        };
    }

    private static SignatureAlgorithm resolvePss(byte[] paramsDer, List<Finding> findings) {
        if (paramsDer == null || paramsDer.length == 0) {
            findings.add(new Finding(
                    "PSS_PARAMETERS_MISSING",
                    CheckStatus.UNSUPPORTED,
                    "RSASSA-PSS signature algorithm has no parameters"));
            return null;
        }
        try {
            DerReader outer = new DerReader(paramsDer, 0, paramsDer.length);
            DerTlv seq = outer.read();
            if (seq.tag() != 0x30) {
                throw new DerException("PSS parameters are not a SEQUENCE");
            }
            DerReader reader = new DerReader(paramsDer, seq.contentStart(), seq.contentEnd());
            String hashName = "SHA-1";
            String mgfHashName = "SHA-1";
            int saltLength = 20;
            int trailerField = 1;
            while (reader.hasRemaining()) {
                DerTlv field = reader.read();
                switch (field.tag()) {
                    case 0xA0 -> hashName = readPssHash(paramsDer, field);
                    case 0xA1 -> mgfHashName = readPssMgfHash(paramsDer, field);
                    case 0x82 -> saltLength = readDerSmallInt(paramsDer, field);
                    case 0xA2 -> {
                        DerReader explicit = new DerReader(
                                paramsDer, field.contentStart(), field.contentEnd());
                        saltLength = readDerSmallInt(paramsDer, explicit.read());
                    }
                    case 0x83 -> trailerField = readDerSmallInt(paramsDer, field);
                    case 0xA3 -> {
                        DerReader explicit = new DerReader(
                                paramsDer, field.contentStart(), field.contentEnd());
                        trailerField = readDerSmallInt(paramsDer, explicit.read());
                    }
                    default -> throw new DerException("Unknown PSS parameter field");
                }
            }
            if (trailerField != 1 || saltLength < 0 || saltLength > 1024) {
                findings.add(new Finding(
                        "PSS_PARAMETERS_UNSUPPORTED",
                        CheckStatus.UNSUPPORTED,
                        "Unsupported RSASSA-PSS trailer or salt length"));
                return null;
            }
            MGF1ParameterSpec mgfSpec = switch (mgfHashName) {
                case "SHA-1" -> MGF1ParameterSpec.SHA1;
                case "SHA-224" -> MGF1ParameterSpec.SHA224;
                case "SHA-256" -> MGF1ParameterSpec.SHA256;
                case "SHA-384" -> MGF1ParameterSpec.SHA384;
                case "SHA-512" -> MGF1ParameterSpec.SHA512;
                default -> null;
            };
            if (mgfSpec == null || !isPssHash(hashName)) {
                findings.add(new Finding(
                        "PSS_PARAMETERS_UNSUPPORTED",
                        CheckStatus.UNSUPPORTED,
                        "Unsupported RSASSA-PSS hash or MGF1 digest"));
                return null;
            }
            PSSParameterSpec spec = new PSSParameterSpec(
                    hashName, "MGF1", mgfSpec, saltLength, trailerField);
            return new SignatureAlgorithm("RSASSA-PSS", spec);
        } catch (DerException | RuntimeException _) {
            findings.add(new Finding(
                    "PSS_PARAMETERS_INVALID",
                    CheckStatus.UNSUPPORTED,
                    "RSASSA-PSS parameters could not be parsed"));
            return null;
        }
    }

    private static boolean isPssHash(String name) {
        return switch (name) {
            case "SHA-1", "SHA-224", "SHA-256", "SHA-384", "SHA-512" -> true;
            default -> false;
        };
    }

    private static String readPssHash(byte[] data, DerTlv wrapper) throws DerException {
        DerReader reader = new DerReader(data, wrapper.contentStart(), wrapper.contentEnd());
        DerTlv alg = reader.read();
        if (alg.tag() != 0x30) {
            throw new DerException("PSS hash AlgorithmIdentifier malformed");
        }
        String oid = readAlgorithmOid(data, alg);
        return switch (oid) {
            case "1.3.14.3.2.26" -> "SHA-1";
            case "2.16.840.1.101.3.4.2.4" -> "SHA-224";
            case "2.16.840.1.101.3.4.2.1" -> "SHA-256";
            case "2.16.840.1.101.3.4.2.2" -> "SHA-384";
            case "2.16.840.1.101.3.4.2.3" -> "SHA-512";
            default -> throw new DerException("Unsupported PSS hash OID");
        };
    }

    private static String readPssMgfHash(byte[] data, DerTlv wrapper) throws DerException {
        DerReader reader = new DerReader(data, wrapper.contentStart(), wrapper.contentEnd());
        DerTlv alg = reader.read();
        if (alg.tag() != 0x30) {
            throw new DerException("PSS MGF AlgorithmIdentifier malformed");
        }
        DerReader algReader = new DerReader(data, alg.contentStart(), alg.contentEnd());
        DerTlv oid = algReader.read();
        if (oid.tag() != 0x06 || !"1.2.840.113549.1.1.8".equals(decodeOid(data, oid))) {
            throw new DerException("PSS mask generation function is not MGF1");
        }
        DerTlv mgfParams = algReader.read();
        if (mgfParams.tag() != 0x30) {
            throw new DerException("PSS MGF1 parameters malformed");
        }
        String oidText = readAlgorithmOid(data, mgfParams);
        return switch (oidText) {
            case "1.3.14.3.2.26" -> "SHA-1";
            case "2.16.840.1.101.3.4.2.4" -> "SHA-224";
            case "2.16.840.1.101.3.4.2.1" -> "SHA-256";
            case "2.16.840.1.101.3.4.2.2" -> "SHA-384";
            case "2.16.840.1.101.3.4.2.3" -> "SHA-512";
            default -> throw new DerException("Unsupported PSS MGF1 hash OID");
        };
    }

    private static int readDerSmallInt(byte[] data, DerTlv tlv) throws DerException {
        if (tlv.tag() != 0x02 && tlv.tag() != 0x82 && tlv.tag() != 0x83) {
            throw new DerException("Expected PSS INTEGER");
        }
        int length = tlv.contentEnd() - tlv.contentStart();
        if (length <= 0 || length > 4) {
            throw new DerException("PSS INTEGER out of range");
        }
        int value = 0;
        for (int i = tlv.contentStart(); i < tlv.contentEnd(); i++) {
            value = (value << 8) | (data[i] & 0xFF);
        }
        if (value < 0) {
            throw new DerException("Negative PSS INTEGER");
        }
        return value;
    }

    // ---------------------------------------------------------------------
    // Shadow-attack and post-signature structure checks
    // ---------------------------------------------------------------------

    private record PostSignatureAnalysis(boolean hasPostSignatureRevisions, ShadowRisk shadowRisk) {}

    private static PostSignatureAnalysis analyzePostSignature(
            byte[] data,
            long signatureEnd,
            boolean byteRangeValid,
            boolean coversWholeRevision,
            List<ScannedObject> allObjects,
            int docMdpPermission,
            List<Finding> findings) {
        if (!byteRangeValid || signatureEnd < 0 || signatureEnd > data.length) {
            return new PostSignatureAnalysis(false, ShadowRisk.NONE);
        }
        int end = (int) signatureEnd;
        Set<Integer> catalogObjects = new LinkedHashSet<>();
        Set<Integer> pageObjects = new LinkedHashSet<>();
        Set<Integer> ocgObjects = new LinkedHashSet<>();
        Set<Integer> annotObjects = new LinkedHashSet<>();

        for (ScannedObject obj : allObjects) {
            if (obj.offset() < end) {
                continue;
            }
            classifyPostSignatureObject(data, obj, catalogObjects, pageObjects, ocgObjects, annotObjects);
        }

        boolean markerAfter = coversWholeRevision
                && (startsWithKeywordAfter(data, end, "xref")
                        || startsWithKeywordAfter(data, end, "startxref"));
        boolean hasPostRevisions = !catalogObjects.isEmpty()
                || !pageObjects.isEmpty()
                || !ocgObjects.isEmpty()
                || !annotObjects.isEmpty()
                || markerAfter
                || hasObjectAfter(allObjects, end);

        if (!catalogObjects.isEmpty()) {
            findings.add(new Finding(
                    "POST_SIG_CATALOG_MODIFIED",
                    CheckStatus.FAIL,
                    "Post-signature objects modify the catalog: " + sortedObjects(catalogObjects)));
        }
        if (!pageObjects.isEmpty()) {
            findings.add(new Finding(
                    "POST_SIG_PAGE_OR_CONTENT_MODIFIED",
                    CheckStatus.FAIL,
                    "Post-signature objects modify pages or content: " + sortedObjects(pageObjects)));
        }
        if (!ocgObjects.isEmpty()) {
            findings.add(new Finding(
                    "POST_SIG_OCG_MODIFIED",
                    CheckStatus.FAIL,
                    "Post-signature objects modify optional content: " + sortedObjects(ocgObjects)));
        }
        if (!annotObjects.isEmpty()) {
            findings.add(new Finding(
                    "POST_SIG_ANNOT_MODIFIED",
                    CheckStatus.FAIL,
                    "Post-signature objects modify annotations: " + sortedObjects(annotObjects)));
        }
        boolean docMdpViolation = docMdpPermission == 1 && hasPostRevisions;
        if (docMdpViolation) {
            findings.add(new Finding(
                    "DOCMDP_VIOLATION",
                    CheckStatus.FAIL,
                    "DocMDP permission P=1 forbids changes after signing"));
        }

        ShadowRisk risk;
        if (docMdpViolation || !pageObjects.isEmpty() || !ocgObjects.isEmpty()
                || !catalogObjects.isEmpty()) {
            risk = ShadowRisk.HIGH;
        } else if (!annotObjects.isEmpty()) {
            risk = ShadowRisk.MEDIUM;
        } else if (hasPostRevisions) {
            risk = ShadowRisk.LOW;
        } else {
            risk = ShadowRisk.NONE;
        }
        return new PostSignatureAnalysis(hasPostRevisions, risk);
    }

    private static boolean hasObjectAfter(List<ScannedObject> objects, int end) {
        for (ScannedObject obj : objects) {
            if (obj.offset() >= end) {
                return true;
            }
        }
        return false;
    }

    private static boolean startsWithKeywordAfter(byte[] data, int from, String keyword) {
        int pos = from;
        while (pos < data.length) {
            int found = findKeyword(data, pos, keyword);
            if (found < 0) {
                return false;
            }
            if (found >= from) {
                return true;
            }
            pos = found + 1;
        }
        return false;
    }

    private static void classifyPostSignatureObject(
            byte[] data,
            ScannedObject obj,
            Set<Integer> catalogObjects,
            Set<Integer> pageObjects,
            Set<Integer> ocgObjects,
            Set<Integer> annotObjects) {
        PdfDict dict = parseObjectDict(data, obj);
        if (dict != null) {
            String type = nameValue(dict.get("Type"));
            if ("Catalog".equals(type)) {
                catalogObjects.add(obj.number());
            }
            if ("Page".equals(type) || "Pages".equals(type)) {
                pageObjects.add(obj.number());
            }
            if (hasAnyKey(dict, "Contents", "Resources", "XObject", "MediaBox", "CropBox")) {
                pageObjects.add(obj.number());
            }
            if ("OCG".equals(type) || "OCMD".equals(type)
                    || hasAnyKey(dict, "OCProperties", "OCGs", "OCG", "ON", "OFF")
                    || (dict.get("D") != null && (dict.get("ON") != null || dict.get("OFF") != null))) {
                ocgObjects.add(obj.number());
            }
            if (hasAnyKey(dict, "Annots")) {
                annotObjects.add(obj.number());
            }
            return;
        }
        if (containsPdfNameInObject(obj, data, "Catalog")) {
            catalogObjects.add(obj.number());
        }
        if (containsPdfNameInObject(obj, data, "Page")
                || containsPdfNameInObject(obj, data, "Pages")
                || containsPdfNameInObject(obj, data, "Contents")
                || containsPdfNameInObject(obj, data, "Resources")
                || containsPdfNameInObject(obj, data, "XObject")) {
            pageObjects.add(obj.number());
        }
        if (containsPdfNameInObject(obj, data, "OCProperties")
                || containsPdfNameInObject(obj, data, "OCGs")
                || containsPdfNameInObject(obj, data, "OCG")
                || (containsPdfNameInObject(obj, data, "D")
                        && (containsPdfNameInObject(obj, data, "ON")
                                || containsPdfNameInObject(obj, data, "OFF")))) {
            ocgObjects.add(obj.number());
        }
        if (containsPdfNameInObject(obj, data, "Annots")) {
            annotObjects.add(obj.number());
        }
    }

    private static boolean hasAnyKey(PdfDict dict, String... keys) {
        for (String key : keys) {
            if (dict.get(key) != null) {
                return true;
            }
        }
        return false;
    }

    private static String sortedObjects(Set<Integer> objects) {
        List<Integer> sorted = new ArrayList<>(objects);
        sorted.sort(Integer::compareTo);
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < sorted.size(); i++) {
            if (i > 0) {
                builder.append(", ");
            }
            builder.append(sorted.get(i));
        }
        return builder.toString();
    }

    private static int extractDocMdpPermission(PdfDict dict) {
        int[] result = {0};
        findDocMdp(dict, 0, result);
        return result[0];
    }

    private static void findDocMdp(PdfValue value, int depth, int[] result) {
        if (value == null || depth > MAX_PDF_DEPTH || result[0] != 0) {
            return;
        }
        if (value instanceof PdfDict dict) {
            PdfValue transformMethod = dict.get("TransformMethod");
            if ("DocMDP".equals(nameValue(transformMethod))) {
                PdfValue params = dict.get("TransformParams");
                int permission = readPermission(params);
                if (permission == 0) {
                    permission = readPermission(dict);
                }
                result[0] = permission == 0 ? 2 : permission;
                return;
            }
            PdfValue docMdp = dict.get("DocMDP");
            if (docMdp != null) {
                int permission = readPermission(docMdp);
                if (permission != 0) {
                    result[0] = permission;
                    return;
                }
            }
            for (PdfValue child : dict.entries().values()) {
                findDocMdp(child, depth + 1, result);
                if (result[0] != 0) {
                    return;
                }
            }
        } else if (value instanceof PdfArray array) {
            for (PdfValue item : array.items()) {
                findDocMdp(item, depth + 1, result);
                if (result[0] != 0) {
                    return;
                }
            }
        }
    }

    private static int readPermission(PdfValue value) {
        if (value instanceof PdfDict dict) {
            return readPermission(dict.get("P"));
        }
        if (value instanceof PdfScalar scalar
                && scalar.kind() == PdfScalarKind.NUMBER
                && scalar.hasNumber()) {
            long number = scalar.number();
            if (number >= 1 && number <= 3) {
                return (int) number;
            }
        }
        return 0;
    }

    // ---------------------------------------------------------------------
    // Byte helpers
    // ---------------------------------------------------------------------

    private static int skipWhitespace(byte[] data, int from, int limit) {
        int pos = from;
        while (pos < limit && isWhitespace(data[pos])) {
            pos++;
        }
        return pos;
    }

    private static int skipWhitespaceAndComments(byte[] data, int from, int limit) {
        int pos = from;
        while (pos < limit) {
            if (isWhitespace(data[pos])) {
                pos++;
            } else if (data[pos] == '%') {
                while (pos < limit && data[pos] != '\n' && data[pos] != '\r') {
                    pos++;
                }
            } else {
                break;
            }
        }
        return pos;
    }

    private static boolean isWhitespace(byte b) {
        return b == 0x00 || b == '\t' || b == '\n' || b == '\f' || b == '\r' || b == ' ';
    }

    private static boolean isDelimiter(byte b) {
        return b == '(' || b == ')' || b == '<' || b == '>' || b == '['
                || b == ']' || b == '{' || b == '}' || b == '/' || b == '%';
    }

    private static boolean isNameChar(byte b) {
        return b > 0x20 && !isDelimiter(b);
    }

    private static boolean isPdfNameChar(byte b) {
        return !isWhitespace(b) && !isDelimiter(b);
    }

    private static boolean isNumberChar(byte b) {
        return (b >= '0' && b <= '9') || b == '+' || b == '-' || b == '.';
    }

    private static int hexDigit(byte b) {
        if (b >= '0' && b <= '9') {
            return b - '0';
        }
        if (b >= 'a' && b <= 'f') {
            return b - 'a' + 10;
        }
        if (b >= 'A' && b <= 'F') {
            return b - 'A' + 10;
        }
        return -1;
    }

    private static int indexOf(byte[] data, int from, int limit, byte[] needle) {
        if (needle.length == 0 || from > limit - needle.length) {
            return -1;
        }
        int max = limit - needle.length;
        for (int i = from; i <= max; i++) {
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

    private static int lastIndexOf(byte[] data, byte[] needle) {
        if (needle.length == 0 || needle.length > data.length) {
            return -1;
        }
        for (int i = data.length - needle.length; i >= 0; i--) {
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
}
