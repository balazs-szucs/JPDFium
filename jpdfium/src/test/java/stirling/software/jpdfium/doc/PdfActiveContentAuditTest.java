package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.Deflater;

import stirling.software.jpdfium.doc.PdfActiveContentAudit.FindingKind;
import stirling.software.jpdfium.doc.PdfActiveContentAudit.RiskFinding;
import stirling.software.jpdfium.doc.PdfActiveContentAudit.RiskLevel;
import stirling.software.jpdfium.doc.PdfActiveContentAudit.RiskReport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class PdfActiveContentAuditTest {

    @TempDir Path tempDirectory;

    @Test
    void benignMinimalPdfReportsNoRisk() {
        RiskReport report = PdfActiveContentAudit.scan(minimalPdf());

        assertEquals(RiskLevel.NONE, report.overallRisk());
        assertFalse(report.hasActiveContent());
        assertFalse(report.encrypted());
        assertEquals(1, report.revisionCount());
        assertTrue(report.findings().isEmpty());
    }

    @Test
    void detectsHexObfuscatedJavaScriptAndOpenAction() {
        byte[] pdf = pdf("""
                1 0 obj
                << /Type /Catalog /#4fa#70enAction << /S /J#61vaScript /JS (app.alert(1)) >> >>
                endobj
                """);

        RiskReport report = PdfActiveContentAudit.scan(pdf);

        assertHasKind(report, FindingKind.JAVASCRIPT);
        assertHasKind(report, FindingKind.OPEN_ACTION);
        long obfuscated = report.findings().stream()
                .filter(f -> f.kind() == FindingKind.NAME_OBFUSCATION)
                .count();
        assertTrue(obfuscated >= 2, "both obfuscated names should be flagged");
        assertTrue(report.hasActiveContent());
        assertTrue(report.overallRisk().compareTo(RiskLevel.HIGH) >= 0);
    }

    @Test
    void detectsLaunchActionAndDangerousJavaScriptUri() {
        byte[] pdf = pdf("<< /S /Launch /F (x) /URI (javascript:alert(1)) >>");

        RiskReport report = PdfActiveContentAudit.scan(pdf);

        assertHasKind(report, FindingKind.LAUNCH_ACTION);
        assertHasKind(report, FindingKind.DANGEROUS_URI);
        assertTrue(report.findings().stream()
                .anyMatch(f -> f.kind() == FindingKind.DANGEROUS_URI
                        && (f.severity() == RiskLevel.HIGH || f.severity() == RiskLevel.CRITICAL)));
    }

    @Test
    void dangerousUriSchemesIgnoreCaseAndLeadingControls() {
        String[] uris = {
            "javascript:alert(1)",
            "VBSCRIPT:msgbox(1)",
            "file:///etc/passwd",
            "data:text/html,<script>",
            "smb://host/share",
            "ftp://host/file"
        };
        for (String uri : uris) {
            byte[] pdf = pdf("<< /S /URI /URI (\\r\\n\\t " + uri + ") >>");
            RiskReport report = PdfActiveContentAudit.scan(pdf);
            assertHasKind(report, FindingKind.DANGEROUS_URI);
        }
    }

    @Test
    void benignHttpAndMailtoUrisAreNotDangerous() {
        String[] uris = {
            "https://example.com/path",
            "http://example.com",
            "mailto:user@example.com"
        };
        for (String uri : uris) {
            RiskReport report = PdfActiveContentAudit.scan(pdf("<< /S /URI /URI (" + uri + ") >>"));
            assertFalse(report.findings().stream()
                    .anyMatch(f -> f.kind() == FindingKind.DANGEROUS_URI), uri);
            assertEquals(RiskLevel.NONE, report.overallRisk(), uri);
        }
    }

    @Test
    void flagsRiskyEmbeddedFilenameWithDoubleExtension() {
        byte[] pdf = pdf("""
                << /EmbeddedFiles << /Names [(inv) << /Type /Filespec
                   /F (invoice.pdf.exe) /UF (invoice.pdf.exe) >>] >> >>
                """);

        RiskReport report = PdfActiveContentAudit.scan(pdf);

        assertHasKind(report, FindingKind.EMBEDDED_FILE);
        assertTrue(report.findings().stream()
                .anyMatch(f -> f.kind() == FindingKind.RISKY_EMBEDDED_FILE
                        && f.severity() == RiskLevel.CRITICAL));
        assertEquals(RiskLevel.CRITICAL, report.overallRisk());
    }

    @Test
    void flagsRiskyEmbeddedFilenameFromUtf16BeHexString() {
        String hexUtf16 = "FEFF0069006E0076006F006900630065002E007000640066002E006500780065";
        byte[] pdf = pdf("<< /EmbeddedFiles << /Names [(inv) << /Type /Filespec /UF <"
                + hexUtf16 + "> >>] >> >>");

        RiskReport report = PdfActiveContentAudit.scan(pdf);

        assertTrue(report.findings().stream()
                .anyMatch(f -> f.kind() == FindingKind.RISKY_EMBEDDED_FILE
                        && f.severity() == RiskLevel.CRITICAL
                        && f.detail().contains("invoice.pdf.exe")));
    }

    @Test
    void detectsJavaScriptInsideFlateCompressedObjectStream() throws IOException {
        byte[] objectStream = ascii(
                "1 0 << /Type /Catalog /OpenAction << /S /JavaScript /JS (app.alert(1)) >> >>");
        byte[] compressed = flate(objectStream);
        byte[] pdf = concat(
                ascii("%PDF-1.7\n1 0 obj\n<< /Type /ObjStm /N 1 /First 4 "
                        + "/Filter /FlateDecode /Length " + compressed.length + " >>\nstream\n"),
                compressed,
                ascii("\nendstream\nendobj\n%%EOF\n"));

        RiskReport report = PdfActiveContentAudit.scan(pdf);

        assertHasKind(report, FindingKind.OBJSTM_PRESENT);
        assertHasKind(report, FindingKind.JAVASCRIPT);
        assertTrue(report.hasActiveContent());
    }

    @Test
    void decodesFilterArrayWithAscii85ThenFlate() throws IOException {
        byte[] content = ascii("<< /OpenAction << /S /JavaScript /JS (app.alert(1)) >> >>");
        byte[] encoded = ascii85(flate(content));
        byte[] pdf = concat(
                ascii("%PDF-1.7\n1 0 obj\n<< /Filter [/ASCII85Decode /FlateDecode] "
                        + "/Length " + encoded.length + " >>\nstream\n"),
                encoded,
                ascii("\nendstream\nendobj\n%%EOF\n"));

        RiskReport report = PdfActiveContentAudit.scan(pdf);

        assertHasKind(report, FindingKind.JAVASCRIPT);
        assertHasKind(report, FindingKind.OPEN_ACTION);
    }

    @Test
    void decodesAsciiHexStream() {
        byte[] encoded = ascii("2F4C61756E6368>");
        byte[] pdf = concat(
                ascii("%PDF-1.7\n1 0 obj\n<< /Filter /ASCIIHexDecode /Length "
                        + encoded.length + " >>\nstream\n"),
                encoded,
                ascii("\nendstream\nendobj\n%%EOF\n"));

        RiskReport report = PdfActiveContentAudit.scan(pdf);

        assertHasKind(report, FindingKind.LAUNCH_ACTION);
    }

    @Test
    void highRatioFlateStreamIsBoundedBombRisk() throws IOException {
        byte[] zeros = new byte[2 * 1024 * 1024];
        byte[] compressed = flate(zeros);
        byte[] pdf = concat(
                ascii("%PDF-1.7\n1 0 obj\n<< /Filter /FlateDecode /Length "
                        + compressed.length + " >>\nstream\n"),
                compressed,
                ascii("\nendstream\nendobj\n%%EOF\n"));

        RiskReport report = PdfActiveContentAudit.scan(pdf);

        assertHasKind(report, FindingKind.DECOMPRESSION_BOMB_RISK);
        assertFalse(report.hasActiveContent());
    }

    @Test
    void detectsPolyglotRevisionsAndTrailingBytes() {
        byte[] body = minimalPdf();
        byte[] polyglot = concat(
                new byte[] {0x50, 0x4B, 0x03, 0x04},
                body,
                ascii("%%EOF\nTRAILING_PAYLOAD\n"));

        RiskReport report = PdfActiveContentAudit.scan(polyglot);

        assertEquals(2, report.revisionCount());
        assertHasKind(report, FindingKind.POLYGLOT_HEADER);
        assertHasKind(report, FindingKind.MULTIPLE_REVISIONS);
        assertHasKind(report, FindingKind.TRAILING_BYTES_AFTER_EOF);
    }

    @Test
    void detectsWeakStandardEncryption() {
        byte[] direct = pdf("trailer << /Encrypt << /Filter /Standard /V 1 /Length 40 >> >>");
        RiskReport directReport = PdfActiveContentAudit.scan(direct);

        assertTrue(directReport.encrypted());
        assertHasKind(directReport, FindingKind.ENCRYPTED);
        assertHasKind(directReport, FindingKind.WEAK_ENCRYPTION);

        byte[] indirect = pdf("""
                6 0 obj
                << /Filter /Standard /V 1 /Length 40 /R 2 /O (x) /U (y) >>
                endobj
                trailer << /Encrypt 6 0 R >>
                """);
        RiskReport indirectReport = PdfActiveContentAudit.scan(indirect);

        assertTrue(indirectReport.encrypted());
        assertHasKind(indirectReport, FindingKind.WEAK_ENCRYPTION);

        byte[] strong = pdf("trailer << /Encrypt << /Filter /Standard /V 4 /Length 128 >> >>");
        assertFalse(PdfActiveContentAudit.scan(strong).findings().stream()
                .anyMatch(f -> f.kind() == FindingKind.WEAK_ENCRYPTION));
    }

    @Test
    void ignoresCommentsAndLiteralStrings() {
        RiskReport report = PdfActiveContentAudit.scan(pdf("""
                % /JavaScript /Launch /OpenAction
                1 0 obj
                << /Type /Catalog /Title ( /JavaScript /Launch ) >>
                endobj
                """));

        assertEquals(RiskLevel.NONE, report.overallRisk());
        assertTrue(report.findings().isEmpty());
    }

    @Test
    void findingsHelperReturnsFindingsAtOrAboveSeverity() {
        RiskReport report = PdfActiveContentAudit.scan(
                pdf("<< /S /Launch /URI (javascript:alert(1)) >>"));

        assertTrue(report.findings(RiskLevel.CRITICAL).stream()
                .anyMatch(f -> f.kind() == FindingKind.DANGEROUS_URI));
        assertTrue(report.findings(RiskLevel.HIGH).stream()
                .anyMatch(f -> f.kind() == FindingKind.LAUNCH_ACTION));
        assertTrue(report.findings(RiskLevel.HIGH).stream()
                .anyMatch(f -> f.kind() == FindingKind.DANGEROUS_URI));
        assertTrue(report.findings(RiskLevel.CRITICAL).stream()
                .noneMatch(f -> f.kind() == FindingKind.LAUNCH_ACTION));
    }

    @Test
    void xrefStreamAndTruncatedStreamAreReported() {
        RiskReport xref = PdfActiveContentAudit.scan(
                pdf("1 0 obj\n<< /Type /XRef /Length 0 >>\nendobj"));
        assertHasKind(xref, FindingKind.OBJSTM_PRESENT);

        RiskReport truncated = PdfActiveContentAudit.scan(
                pdf("1 0 obj\n<< /Length 5 >>\nstream\nabc"));
        assertHasKind(truncated, FindingKind.TRUNCATED_OR_CORRUPT_STREAM);
    }

    @Test
    void scanPathMatchesByteScan() throws IOException {
        byte[] bytes = minimalPdf();
        Path input = tempDirectory.resolve("minimal.pdf");
        Files.write(input, bytes);

        assertEquals(PdfActiveContentAudit.scan(bytes), PdfActiveContentAudit.scan(input));
    }

    @Test
    void syntheticFixtureMatchesExpectedReport() throws Exception {
        byte[] pdfBytes;
        try (InputStream input = PdfActiveContentAuditTest.class.getResourceAsStream(
                "/synth/pdf-active-content-audit/input.pdf")) {
            assertNotNull(input, "fixture input.pdf is missing");
            pdfBytes = input.readAllBytes();
        }
        String expectedText;
        try (InputStream expected = PdfActiveContentAuditTest.class.getResourceAsStream(
                "/synth/pdf-active-content-audit/expected.txt")) {
            assertNotNull(expected, "fixture expected.txt is missing");
            expectedText = new String(expected.readAllBytes(), StandardCharsets.UTF_8);
        }

        RiskReport report = PdfActiveContentAudit.scan(pdfBytes);
        RiskLevel expectedRisk = null;
        int expectedRevisions = -1;
        boolean expectedActive = false;
        boolean expectedEncrypted = false;
        Set<String> expectedFindings = new HashSet<>();
        for (String rawLine : expectedText.split("\n")) {
            String line = rawLine.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int separator = line.indexOf('=');
            assertTrue(separator > 0, "malformed expected line: " + line);
            String key = line.substring(0, separator);
            String value = line.substring(separator + 1);
            switch (key) {
                case "overallRisk" -> expectedRisk = RiskLevel.valueOf(value);
                case "revisionCount" -> expectedRevisions = Integer.parseInt(value);
                case "hasActiveContent" -> expectedActive = Boolean.parseBoolean(value);
                case "encrypted" -> expectedEncrypted = Boolean.parseBoolean(value);
                case "finding" -> expectedFindings.add(value);
                default -> fail("unexpected expected.txt key: " + key);
            }
        }
        assertNotNull(expectedRisk, "expected.txt missing overallRisk");
        assertEquals(expectedRisk, report.overallRisk());
        assertEquals(expectedRevisions, report.revisionCount());
        assertEquals(expectedActive, report.hasActiveContent());
        assertEquals(expectedEncrypted, report.encrypted());

        Set<String> actualFindings = new HashSet<>();
        for (RiskFinding finding : report.findings()) {
            actualFindings.add(finding.kind().name() + ":" + finding.severity().name());
        }
        assertEquals(expectedFindings, actualFindings);
        assertHasKind(report, FindingKind.JAVASCRIPT);
        assertHasKind(report, FindingKind.OPEN_ACTION);
        assertHasKind(report, FindingKind.NAME_OBFUSCATION);
    }

    private static void assertHasKind(RiskReport report, FindingKind kind) {
        assertTrue(report.findings().stream().anyMatch(f -> f.kind() == kind),
                "expected finding kind " + kind);
    }

    private static byte[] minimalPdf() {
        return pdf("""
                1 0 obj
                << /Type /Catalog /Pages 2 0 R >>
                endobj
                2 0 obj
                << /Type /Pages /Kids [] /Count 0 >>
                endobj
                """);
    }

    private static byte[] pdf(String body) {
        return ascii("%PDF-1.7\n" + body + "%%EOF\n");
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] part : parts) {
            total += part.length;
        }
        byte[] result = new byte[total];
        int position = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, result, position, part.length);
            position += part.length;
        }
        return result;
    }

    private static byte[] flate(byte[] input) throws IOException {
        Deflater deflater = new Deflater();
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            deflater.setInput(input);
            deflater.finish();
            byte[] chunk = new byte[8192];
            while (!deflater.finished()) {
                int written = deflater.deflate(chunk);
                if (written > 0) {
                    out.write(chunk, 0, written);
                }
            }
            return out.toByteArray();
        } finally {
            deflater.end();
        }
    }

    private static byte[] ascii85(byte[] data) throws IOException {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            int i = 0;
            while (i + 4 <= data.length) {
                long value = ((long) (data[i] & 0xFF) << 24)
                        | ((long) (data[i + 1] & 0xFF) << 16)
                        | ((long) (data[i + 2] & 0xFF) << 8)
                        | (long) (data[i + 3] & 0xFF);
                if (value == 0L) {
                    out.write('z');
                } else {
                    char[] encoded = new char[5];
                    for (int k = 4; k >= 0; k--) {
                        encoded[k] = (char) (33 + (value % 85));
                        value /= 85;
                    }
                    for (char c : encoded) {
                        out.write(c);
                    }
                }
                i += 4;
            }
            int remaining = data.length - i;
            if (remaining > 0) {
                long value = 0L;
                for (int j = 0; j < 4; j++) {
                    long b = j < remaining ? (data[i + j] & 0xFFL) : 0L;
                    value = (value << 8) | b;
                }
                char[] encoded = new char[5];
                for (int k = 4; k >= 0; k--) {
                    encoded[k] = (char) (33 + (value % 85));
                    value /= 85;
                }
                for (int k = 0; k <= remaining; k++) {
                    out.write(encoded[k]);
                }
            }
            out.write('~');
            out.write('>');
            return out.toByteArray();
        }
    }
}
