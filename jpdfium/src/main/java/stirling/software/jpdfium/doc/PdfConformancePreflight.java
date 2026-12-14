package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.util.NativeJsonParser;

import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * Structural preflight for PDF/A and PDF/UA targets: typed findings, never
 * a conformance claim.
 *
 * <p>Every check here is decidable from data the library already reads:
 * the qpdf structural report, the {@code pdfaid} XMP claim found in plain
 * bytes, embedded-font presence, encryption, transparency probes and
 * signature coverage. Full ISO validation (veraPDF for PDF/A, veraPDF or
 * Matterhorn for PDF/UA, Acrobat/callas for PDF/X) stays external, and
 * every report says so with a {@code NOT_EVALUATED_EXTERNAL} finding.
 *
 * <pre>{@code
 * PdfConformancePreflight.Report report = PdfConformancePreflight.preflight(
 *     input, PdfConformancePreflight.Target.PDF_A_2B);
 * report.findings().stream()
 *     .filter(f -> f.status() == PdfConformancePreflight.CheckStatus.FAIL_STRUCTURAL)
 *     .forEach(f -> System.out.println(f.ruleId() + ": " + f.message()));
 * }</pre>
 */
public final class PdfConformancePreflight {

    private PdfConformancePreflight() {}

    /** Conformance target for the checks that depend on the claimed level. */
    public enum Target {
        PDF_A_1B(1, "B"),
        PDF_A_2B(2, "B"),
        PDF_A_2U(2, "U"),
        PDF_A_2A(2, "A"),
        PDF_A_4(4, null),
        PDF_UA_1(0, null);

        private final int part;
        private final String conformance;

        Target(int part, String conformance) {
            this.part = part;
            this.conformance = conformance;
        }

        /** PDF/A part (1, 2 or 4), or 0 for PDF/UA-1. */
        public int part() {
            return part;
        }

        /** PDF/A conformance letter, or empty for PDF/A-4 and PDF/UA-1. */
        public Optional<String> conformance() {
            return Optional.ofNullable(conformance);
        }

        /** Whether this target is PDF/UA-1. */
        public boolean isUa() {
            return this == PDF_UA_1;
        }
    }

    /** Outcome of one structural check; there is deliberately no overall-pass shortcut. */
    public enum CheckStatus {
        PASS_STRUCTURAL,
        FAIL_STRUCTURAL,
        NOT_EVALUATED_EXTERNAL,
        UNKNOWN_UNSUPPORTED
    }

    /** Finding severity. */
    public enum Severity {
        ERROR,
        WARNING
    }

    /**
     * One preflight finding.
     *
     * @param ruleId   stable rule identifier, for example {@code FONT_NOT_EMBEDDED}
     * @param status   structural outcome of this rule
     * @param severity error for failures, warning for advisory findings
     * @param message  human-readable explanation
     * @param page     zero-based page index when the finding is page-scoped
     */
    public record Finding(String ruleId, CheckStatus status, Severity severity,
            String message, OptionalInt page) {

        public Finding {
            Objects.requireNonNull(ruleId, "ruleId");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(severity, "severity");
            Objects.requireNonNull(message, "message");
            Objects.requireNonNull(page, "page");
        }

        /** Document-scoped finding. */
        public static Finding document(String ruleId, CheckStatus status, Severity severity,
                String message) {
            return new Finding(ruleId, status, severity, message, OptionalInt.empty());
        }

        /** Page-scoped finding. */
        public static Finding page(String ruleId, CheckStatus status, Severity severity,
                String message, int pageIndex) {
            return new Finding(ruleId, status, severity, message, OptionalInt.of(pageIndex));
        }
    }

    /**
     * PDF/A claim exactly as found in plain XMP bytes. A missing claim is
     * not proof of absence: a Flate-compressed XMP packet is invisible to
     * the plain scan and is reported as unknown by the caller.
     *
     * @param part         claimed {@code pdfaid:part}, empty when not found
     * @param conformance  claimed {@code pdfaid:conformance} letter, empty when not found
     * @param xmpPresent   whether any {@code /Metadata} reference was seen
     */
    public record Claim(OptionalInt part, Optional<String> conformance, boolean xmpPresent) {}

    /**
     * Typed mirror of the qpdf structural JSON (see {@code inspectPdf} in
     * the native bridge). Native {@code -1} sentinels become empty optionals
     * so "unknown" is never confused with zero.
     *
     * @param status              {@code ok}, {@code password_required}, {@code error} or {@code unsupported}
     * @param qpdfVersion         qpdf version that produced the report
     * @param pdfVersion          document PDF version, for example {@code 1.7}
     * @param pages               page count
     * @param pageTreeValid       whether the page tree enumerated cleanly
     * @param objectCount         indirect object count
     * @param linearized          whether the file carries a linearization dictionary
     * @param linearizationValid  linearization check result, empty when absent
     * @param encrypted           whether the document is encrypted
     * @param requiresPassword    whether a password is needed to inspect it
     * @param encryptionRevision  security handler revision
     * @param permissions         permission bitmask
     * @param pageLabelsPresent   whether a {@code /PageLabels} tree exists
     * @param attachments         embedded-file count, empty when unknown
     * @param formFields          form-field count, empty when unknown
     * @param signatures          signature count, empty when unknown
     * @param warnings            qpdf warning messages
     * @param rawJson             the exact JSON this report was parsed from
     */
    public record StructuralReport(String status, String qpdfVersion, Optional<String> pdfVersion,
            OptionalInt pages, boolean pageTreeValid, OptionalInt objectCount,
            boolean linearized, Optional<Boolean> linearizationValid,
            boolean encrypted, boolean requiresPassword, OptionalInt encryptionRevision,
            OptionalInt permissions, boolean pageLabelsPresent,
            OptionalInt attachments, OptionalInt formFields, OptionalInt signatures,
            List<String> warnings, String rawJson) {

        public StructuralReport {
            warnings = List.copyOf(warnings);
        }

        /** True when qpdf inspected the document successfully. */
        public boolean ok() {
            return "ok".equals(status);
        }
    }

    /**
     * Preflight result. {@link #overall()} is {@code FAIL_STRUCTURAL} when
     * any check fails, {@code NOT_EVALUATED_EXTERNAL} while the external
     * validation finding is present (always, for PDF/A and PDF/UA), and
     * {@code UNKNOWN_UNSUPPORTED} otherwise; it never reports plain PASS
     * as a conformance claim.
     *
     * @param target     requested conformance target
     * @param claim      {@code pdfaid} claim found in plain bytes
     * @param structural typed qpdf report, or an {@code unsupported} stub
     * @param findings   every check, including the external-validation note
     */
    public record Report(Target target, Claim claim, StructuralReport structural,
            List<Finding> findings) {

        public Report {
            findings = List.copyOf(findings);
        }

        /** Worst finding status, in fail > external > unknown > structural order. */
        public CheckStatus overall() {
            CheckStatus overall = CheckStatus.PASS_STRUCTURAL;
            for (Finding finding : findings) {
                overall = switch (overall) {
                    case FAIL_STRUCTURAL -> CheckStatus.FAIL_STRUCTURAL;
                    case NOT_EVALUATED_EXTERNAL ->
                            finding.status() == CheckStatus.FAIL_STRUCTURAL
                                    ? CheckStatus.FAIL_STRUCTURAL : CheckStatus.NOT_EVALUATED_EXTERNAL;
                    case UNKNOWN_UNSUPPORTED ->
                            finding.status() == CheckStatus.NOT_EVALUATED_EXTERNAL
                                    ? CheckStatus.NOT_EVALUATED_EXTERNAL
                                    : finding.status() == CheckStatus.FAIL_STRUCTURAL
                                            ? CheckStatus.FAIL_STRUCTURAL
                                            : CheckStatus.UNKNOWN_UNSUPPORTED;
                    case PASS_STRUCTURAL -> finding.status();
                };
            }
            return overall;
        }

        /** Findings with the given status, in rule order. */
        public List<Finding> findings(CheckStatus status) {
            Objects.requireNonNull(status, "status");
            return findings.stream().filter(f -> f.status() == status).toList();
        }
    }

    /**
     * Preflight raw PDF bytes: structural report, plain-byte claim, version
     * and encryption rules. Font embedding and transparency need an open
     * document; use {@link #preflight(PdfDocument, Target)} for those.
     *
     * @param pdfBytes complete PDF bytes
     * @param target   conformance target
     * @return structural preflight report, never a conformance claim
     */
    public static Report preflight(byte[] pdfBytes, Target target) {
        Objects.requireNonNull(pdfBytes, "pdfBytes");
        Objects.requireNonNull(target, "target");
        StructuralReport structural = PdfStructuralInspector.inspectTyped(pdfBytes);
        Claim claim = readClaim(pdfBytes);
        List<Finding> findings = structuralFindings(structural, claim, target);
        return new Report(target, claim, structural, findings);
    }

    /**
     * Preflight a PDF file. The file bytes are read once for the claim scan;
     * structural inspection itself is file-based and does not materialize
     * the document on the heap.
     *
     * @param path     PDF file
     * @param target   conformance target
     * @return structural preflight report
     * @throws IOException if the file cannot be read
     */
    public static Report preflight(Path path, Target target) throws IOException {
        return preflight(path, null, target);
    }

    /**
     * Preflight an encrypted or unencrypted PDF file with a password.
     *
     * @param path     PDF file
     * @param password document password, may be null
     * @param target   conformance target
     * @return structural preflight report
     * @throws IOException if the file cannot be read
     */
    public static Report preflight(Path path, String password, Target target) throws IOException {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(target, "target");
        StructuralReport structural = PdfStructuralInspector.inspectTyped(path, password);
        Claim claim = readClaim(Files.readAllBytes(path));
        List<Finding> findings = structuralFindings(structural, claim, target);
        return new Report(target, claim, structural, findings);
    }

    /**
     * Preflight an open document: the byte-level rules plus embedded-font
     * presence, PDF/A-1b/2b transparency and signature coverage warnings.
     * The document is only read; it is not marked modified.
     *
     * @param document open document
     * @param target   conformance target
     * @return structural preflight report
     */
    public static Report preflight(PdfDocument document, Target target) {
        Objects.requireNonNull(document, "document");
        Objects.requireNonNull(target, "target");
        byte[] bytes = document.sourceBytes();
        if (bytes == null) {
            bytes = document.saveBytes();
        }
        StructuralReport structural = PdfStructuralInspector.inspectTyped(bytes);
        Claim claim = readClaim(bytes);
        List<Finding> findings = new ArrayList<>(structuralFindings(structural, claim, target));
        findings.removeIf(f -> f.ruleId().equals("PDF_A_FULL_VALIDATION")
                || f.ruleId().equals("PDF_UA_FULL_VALIDATION"));
        addFontFindings(document, target, findings);
        addTransparencyFindings(document, target, findings);
        addSignatureFindings(document, findings);
        findings.add(externalFinding(target));
        return new Report(target, claim, structural, findings);
    }

    /**
     * Parse qpdf structural JSON into a typed report. Package-private for
     * canned-JSON unit tests; public callers use
     * {@link PdfStructuralInspector#inspectTyped(byte[])}.
     */
    static StructuralReport parseStructural(String json) {
        if (json == null || json.isBlank()) {
            return new StructuralReport("unsupported", "", Optional.empty(), OptionalInt.empty(),
                    false, OptionalInt.empty(), false, Optional.empty(), false, false,
                    OptionalInt.empty(), OptionalInt.empty(), false,
                    OptionalInt.empty(), OptionalInt.empty(), OptionalInt.empty(), List.of(), "");
        }
        String status = fieldString(json, "status");
        Optional<Boolean> linearizationValid = hasField(json, "linearization_valid")
                ? Optional.of(NativeJsonParser.boolField(json, "linearization_valid"))
                : Optional.empty();
        return new StructuralReport(
                status.isEmpty() ? "error" : status,
                NativeJsonParser.stringField(json, "qpdf_version"),
                optionalString(json, "pdf_version"),
                nonNegativeInt(json, "pages"),
                NativeJsonParser.boolField(json, "page_tree_valid"),
                nonNegativeInt(json, "object_count"),
                NativeJsonParser.boolField(json, "linearized"),
                linearizationValid,
                NativeJsonParser.boolField(json, "encrypted"),
                NativeJsonParser.boolField(json, "requires_password"),
                nonNegativeInt(json, "encryption_revision"),
                nonNegativeInt(json, "permissions"),
                NativeJsonParser.boolField(json, "page_labels"),
                nonNegativeInt(json, "attachments"),
                nonNegativeInt(json, "form_fields"),
                nonNegativeInt(json, "signatures"),
                extractWarnings(json),
                json);
    }

    private static List<Finding> structuralFindings(StructuralReport structural, Claim claim, Target target) {
        List<Finding> findings = new ArrayList<>();
        if (!structural.ok()) {
            findings.add(Finding.document("INSPECT_FAILED", CheckStatus.FAIL_STRUCTURAL, Severity.ERROR,
                    "qpdf structural inspection did not succeed (status=" + structural.status() + ")"));
        }
        if (structural.encrypted() || structural.requiresPassword()) {
            findings.add(Finding.document("ENCRYPTED", CheckStatus.FAIL_STRUCTURAL, Severity.ERROR,
                    "encrypted documents cannot conform to " + targetName(target)));
        }
        addClaimFindings(claim, target, findings);
        addVersionFinding(structural, target, findings);
        findings.add(externalFinding(target));
        return findings;
    }

    private static void addClaimFindings(Claim claim, Target target, List<Finding> findings) {
        if (target.isUa()) {
            if (claim.xmpPresent()) {
                findings.add(Finding.document("CLAIM_PDF_A_ON_UA_TARGET",
                        CheckStatus.UNKNOWN_UNSUPPORTED, Severity.WARNING,
                        "a pdfaid claim on a PDF/UA-1 target needs external validation"));
            } else {
                findings.add(Finding.document("CLAIM_NOT_EVALUATED", CheckStatus.NOT_EVALUATED_EXTERNAL,
                        Severity.WARNING, "PDF/UA identification is external (veraPDF/Matterhorn)"));
            }
            return;
        }
        if (claim.part().isEmpty()) {
            if (claim.xmpPresent()) {
                findings.add(Finding.document("CLAIM_NOT_READABLE", CheckStatus.UNKNOWN_UNSUPPORTED,
                        Severity.WARNING,
                        "an XMP packet is present but no pdfaid claim was readable in plain bytes; "
                                + "a compressed packet is not evaluated by this preflight"));
            } else {
                findings.add(Finding.document("CLAIM_MISSING", CheckStatus.FAIL_STRUCTURAL, Severity.ERROR,
                        "no pdfaid part/conformance claim was found"));
            }
            return;
        }
        int claimedPart = claim.part().getAsInt();
        if (claimedPart != target.part()) {
            findings.add(Finding.document("CLAIM_MISMATCH", CheckStatus.FAIL_STRUCTURAL, Severity.ERROR,
                    "claimed PDF/A part " + claimedPart + " does not match target part " + target.part()));
            return;
        }
        Optional<String> expected = target.conformance();
        if (expected.isPresent()) {
            if (claim.conformance().isEmpty()) {
                findings.add(Finding.document("CLAIM_CONFORMANCE_MISSING", CheckStatus.FAIL_STRUCTURAL,
                        Severity.ERROR, "claimed PDF/A-" + claimedPart + " has no conformance letter"));
                return;
            }
            if (!expected.get().equalsIgnoreCase(claim.conformance().get())) {
                findings.add(Finding.document("CLAIM_MISMATCH", CheckStatus.FAIL_STRUCTURAL, Severity.ERROR,
                        "claimed conformance " + claim.conformance().get()
                                + " does not match target " + expected.get()));
                return;
            }
        }
        findings.add(Finding.document("CLAIM_MATCHES", CheckStatus.PASS_STRUCTURAL, Severity.WARNING,
                "pdfaid claim matches the target structurally; conformance itself is external"));
    }

    private static void addVersionFinding(StructuralReport structural, Target target, List<Finding> findings) {
        Optional<String> version = structural.pdfVersion();
        if (version.isEmpty()) {
            findings.add(Finding.document("PDF_VERSION_UNKNOWN", CheckStatus.UNKNOWN_UNSUPPORTED,
                    Severity.WARNING, "the structural report carries no PDF version"));
            return;
        }
        String v = version.get().trim();
        boolean ok = switch (target) {
            case PDF_A_1B -> compareVersion(v, "1.4") <= 0;
            case PDF_A_2B, PDF_A_2U, PDF_A_2A -> compareVersion(v, "1.7") <= 0;
            case PDF_A_4 -> v.equals("2.0");
            case PDF_UA_1 -> v.equals("1.7");
        };
        if (!ok) {
            findings.add(Finding.document("PDF_VERSION_MISMATCH", CheckStatus.FAIL_STRUCTURAL, Severity.ERROR,
                    "PDF version " + v + " cannot claim " + targetName(target)));
        }
    }

    private static void addFontFindings(PdfDocument document, Target target, List<Finding> findings) {
        if (!PdfFontAuditor.isSupported()) {
            findings.add(Finding.document("FONT_EMBEDDING_UNKNOWN", CheckStatus.UNKNOWN_UNSUPPORTED,
                    Severity.WARNING, "font audit is not available in this native build"));
            return;
        }
        PdfFontAuditor.AuditReport audit = PdfFontAuditor.auditAll(document);
        for (PdfFontAuditor.FontInfo font : audit.nonEmbeddedFonts()) {
            findings.add(new Finding("FONT_NOT_EMBEDDED", CheckStatus.FAIL_STRUCTURAL, Severity.ERROR,
                    "font " + font.baseName() + " is not embedded", pagesOf(font)));
            break;
        }
        if (audit.nonEmbeddedFonts().isEmpty()) {
            findings.add(Finding.document("FONTS_EMBEDDED", CheckStatus.PASS_STRUCTURAL, Severity.WARNING,
                    audit.totalFontCount() + " font(s) audited, all embedded"));
        }
    }

    private static OptionalInt pagesOf(PdfFontAuditor.FontInfo font) {
        return font.pages().isEmpty()
                ? OptionalInt.empty()
                : OptionalInt.of(font.pages().stream().mapToInt(Integer::intValue).min().orElseThrow());
    }

    private static void addTransparencyFindings(PdfDocument document, Target target, List<Finding> findings) {
        boolean forbiddenTarget = target == Target.PDF_A_1B || target == Target.PDF_A_2B
                || target == Target.PDF_A_2U || target == Target.PDF_A_2A;
        if (!forbiddenTarget) {
            return;
        }
        for (int i = 0; i < document.pageCount(); i++) {
            try (PdfPage page = document.page(i)) {
                MemorySegment rawPage = page.rawHandle();
                if (PdfPageObjects.hasTransparencyStrict(rawPage)) {
                    findings.add(Finding.page("TRANSPARENCY_FORBIDDEN", CheckStatus.FAIL_STRUCTURAL,
                            Severity.ERROR, "transparency is not allowed in " + targetName(target), i));
                    return;
                }
            } catch (RuntimeException e) {
                NativeRuntime.rethrowFatal(e);
                findings.add(Finding.page("TRANSPARENCY_UNKNOWN", CheckStatus.UNKNOWN_UNSUPPORTED,
                        Severity.WARNING, "transparency probe failed on this page: " + e.getMessage(), i));
                return;
            }
        }
        findings.add(Finding.document("TRANSPARENCY_ABSENT", CheckStatus.PASS_STRUCTURAL, Severity.WARNING,
                "no transparency found on any page"));
    }

    private static void addSignatureFindings(PdfDocument document, List<Finding> findings) {
        int count;
        try {
            count = document.signatureCount();
        } catch (RuntimeException e) {
            NativeRuntime.rethrowFatal(e);
            return;
        }
        for (int i = 0; i < count; i++) {
            SignatureDetails details;
            try {
                details = document.signatureDetails(i);
            } catch (RuntimeException e) {
                NativeRuntime.rethrowFatal(e);
                findings.add(Finding.document("SIGNATURE_UNREADABLE", CheckStatus.UNKNOWN_UNSUPPORTED,
                        Severity.WARNING, "signature " + i + " details could not be read"));
                continue;
            }
            if (details.coverage() != SignatureDetails.COVERAGE_WHOLE_REVISION
                    || !details.revisionChainValid()) {
                findings.add(Finding.document("SIGNATURE_COVERAGE", CheckStatus.FAIL_STRUCTURAL,
                        Severity.ERROR, "signature " + i + " does not cover a valid whole revision"));
            }
        }
    }

    private static Finding externalFinding(Target target) {
        if (target.isUa()) {
            return Finding.document("PDF_UA_FULL_VALIDATION", CheckStatus.NOT_EVALUATED_EXTERNAL,
                    Severity.WARNING,
                    "full PDF/UA-1 validation is external; run veraPDF (UA profile) or Matterhorn");
        }
        return Finding.document("PDF_A_FULL_VALIDATION", CheckStatus.NOT_EVALUATED_EXTERNAL,
                Severity.WARNING,
                "full PDF/A validation is external; run veraPDF for this target's profile");
    }

    private static String targetName(Target target) {
        return target.isUa() ? "PDF/UA-1" : "PDF/A-" + target.part()
                + target.conformance().map(c -> c).orElse("");
    }

    static Claim readClaim(byte[] pdf) {
        String text = new String(pdf, StandardCharsets.ISO_8859_1);
        boolean xmpPresent = text.contains("/Metadata");
        OptionalInt part = claimedPart(text);
        Optional<String> conformance = claimedConformance(text);
        return new Claim(part, conformance, xmpPresent);
    }

    private static OptionalInt claimedPart(String text) {
        int at = text.indexOf("pdfaid:part");
        if (at < 0) {
            return OptionalInt.empty();
        }
        int end = Math.min(text.length(), at + 64);
        String window = text.substring(at, end);
        Integer value = firstClaimValue(window, "pdfaid:part");
        return value == null ? OptionalInt.empty() : OptionalInt.of(value);
    }

    private static Optional<String> claimedConformance(String text) {
        int at = text.indexOf("pdfaid:conformance");
        if (at < 0) {
            return Optional.empty();
        }
        int end = Math.min(text.length(), at + 64);
        String window = text.substring(at, end);
        for (int i = 0; i < window.length(); i++) {
            char c = window.charAt(i);
            if (c == 'A' || c == 'B' || c == 'E' || c == 'F' || c == 'U') {
                int after = i + 1;
                boolean beforeOk = i == 0 || window.charAt(i - 1) == '>'
                        || window.charAt(i - 1) == '"' || window.charAt(i - 1) == '\'';
                boolean afterOk = after >= window.length() || window.charAt(after) == '<'
                        || window.charAt(after) == '"' || window.charAt(after) == '\'';
                if (beforeOk && afterOk && i > "pdfaid:conformance".length()) {
                    return Optional.of(String.valueOf(c));
                }
            }
        }
        return Optional.empty();
    }

    private static Integer firstClaimValue(String window, String key) {
        int at = window.indexOf(key);
        if (at < 0) {
            return null;
        }
        int i = at + key.length();
        int value = 0;
        boolean digits = false;
        while (i < window.length()) {
            char c = window.charAt(i);
            if (c >= '0' && c <= '9') {
                value = value * 10 + (c - '0');
                digits = true;
            } else if (digits) {
                break;
            }
            i++;
        }
        return digits ? value : null;
    }

    private static int compareVersion(String a, String b) {
        int[] pa = parseVersion(a);
        int[] pb = parseVersion(b);
        if (pa[0] != pb[0]) {
            return Integer.compare(pa[0], pb[0]);
        }
        return Integer.compare(pa[1], pb[1]);
    }

    private static int[] parseVersion(String version) {
        String[] parts = version.trim().split("\\.", -1);
        int major = 0;
        int minor = 0;
        try {
            if (parts.length > 0 && !parts[0].isEmpty()) {
                major = Integer.parseInt(parts[0]);
            }
            if (parts.length > 1 && !parts[1].isEmpty()) {
                minor = Integer.parseInt(parts[1]);
            }
        } catch (NumberFormatException ignored) {
            return new int[] {0, 0};
        }
        return new int[] {major, minor};
    }

    private static List<String> extractWarnings(String json) {
        int at = json.indexOf("\"warnings\"");
        if (at < 0) {
            return List.of();
        }
        int arrayStart = json.indexOf('[', at);
        if (arrayStart < 0) {
            return List.of();
        }
        List<String> warnings = new ArrayList<>();
        int pos = arrayStart;
        while (true) {
            int messageAt = json.indexOf("\"message\"", pos);
            if (messageAt < 0) {
                break;
            }
            int colon = json.indexOf(':', messageAt + "\"message\"".length());
            if (colon < 0) {
                break;
            }
            int valueStart = colon + 1;
            while (valueStart < json.length() && Character.isWhitespace(json.charAt(valueStart))) {
                valueStart++;
            }
            if (valueStart >= json.length() || json.charAt(valueStart) != '"') {
                break;
            }
            StringBuilder out = new StringBuilder();
            boolean escaped = false;
            int i = valueStart + 1;
            boolean closed = false;
            for (; i < json.length(); i++) {
                char c = json.charAt(i);
                if (escaped) {
                    switch (c) {
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'u' -> {
                            if (i + 4 < json.length()) {
                                try {
                                    out.append((char) Integer.parseInt(json.substring(i + 1, i + 5), 16));
                                    i += 4;
                                } catch (NumberFormatException e) {
                                    out.append("\\u");
                                }
                            } else {
                                out.append("\\u");
                            }
                        }
                        default -> out.append(c);
                    }
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    closed = true;
                    break;
                } else {
                    out.append(c);
                }
            }
            if (!closed) {
                break;
            }
            warnings.add(out.toString());
            pos = i + 1;
        }
        return warnings;
    }

    private static boolean hasField(String json, String key) {
        return json.contains("\"" + key + "\":");
    }

    private static Optional<String> optionalString(String json, String key) {
        if (!hasField(json, key)) {
            return Optional.empty();
        }
        String value = NativeJsonParser.stringField(json, key);
        return value.isEmpty() ? Optional.empty() : Optional.of(value);
    }

    private static OptionalInt nonNegativeInt(String json, String key) {
        if (!hasField(json, key)) {
            return OptionalInt.empty();
        }
        int value = NativeJsonParser.intField(json, key);
        return value < 0 ? OptionalInt.empty() : OptionalInt.of(value);
    }

    private static String fieldString(String json, String key) {
        return hasField(json, key) ? NativeJsonParser.stringField(json, key) : "";
    }
}
