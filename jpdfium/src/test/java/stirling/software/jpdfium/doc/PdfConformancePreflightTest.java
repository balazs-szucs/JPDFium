package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PdfConformancePreflightTest {

    private static final String OK_JSON = """
            {"status":"ok","qpdf_version":"12.0.0","pdf_version":"1.7","pages":2,\
            "page_tree_valid":true,"object_count":9,"linearized":false,\
            "linearization_valid":false,"encrypted":false,"requires_password":false,\
            "encryption_revision":0,"encryption_version":0,"permissions":-1,\
            "owner_password_matched":false,"user_password_matched":false,\
            "page_labels":true,"attachments":-1,"form_fields":0,"signatures":-1,\
            "warning_count":1,"warnings":[{"message":"first \\"quoted\\" warning"}]}""";

    @Test
    void parsesOkReportWithSentinelsAndWarnings() {
        PdfConformancePreflight.StructuralReport report =
                PdfConformancePreflight.parseStructural(OK_JSON);
        assertTrue(report.ok());
        assertEquals("12.0.0", report.qpdfVersion());
        assertEquals(Optional.of("1.7"), report.pdfVersion());
        assertEquals(OptionalInt.of(2), report.pages());
        assertTrue(report.pageTreeValid());
        assertEquals(OptionalInt.empty(), report.attachments(), "-1 must not become a count");
        assertEquals(OptionalInt.empty(), report.permissions());
        assertEquals(OptionalInt.of(0), report.formFields());
        assertEquals(List.of("first \"quoted\" warning"), report.warnings());
        assertEquals(OK_JSON, report.rawJson());
    }

    @Test
    void parsesPasswordRequiredReport() {
        String json = "{\"status\":\"password_required\",\"qpdf_version\":\"12.0.0\","
                + "\"encrypted\":true,\"requires_password\":true,"
                + "\"error_code\":2,\"error\":\"password required\",\"warnings\":[]}";
        PdfConformancePreflight.StructuralReport report =
                PdfConformancePreflight.parseStructural(json);
        assertFalse(report.ok());
        assertTrue(report.encrypted());
        assertTrue(report.requiresPassword());
        assertEquals(OptionalInt.empty(), report.pages());
        assertTrue(report.pdfVersion().isEmpty());
    }

    @Test
    void nullReportBecomesUnsupportedStub() {
        PdfConformancePreflight.StructuralReport report =
                PdfConformancePreflight.parseStructural(null);
        assertEquals("unsupported", report.status());
        assertFalse(report.ok());
        assertEquals(OptionalInt.empty(), report.pages());
        assertEquals(List.of(), report.warnings());
    }

    @Test
    void readsClaimFromAttributeAndElementForms() {
        byte[] attribute = ("<rdf:Description pdfaid:part=\"4\" "
                + "pdfaid:conformance=\"B\"/> /Metadata").getBytes(StandardCharsets.ISO_8859_1);
        PdfConformancePreflight.Claim attributeClaim = PdfConformancePreflight.readClaim(attribute);
        assertEquals(OptionalInt.of(4), attributeClaim.part());
        assertEquals(Optional.of("B"), attributeClaim.conformance());
        assertTrue(attributeClaim.xmpPresent());

        byte[] element = ("<pdfaid:part>2</pdfaid:part><pdfaid:conformance>U</pdfaid:conformance>"
                .getBytes(StandardCharsets.ISO_8859_1));
        PdfConformancePreflight.Claim elementClaim = PdfConformancePreflight.readClaim(element);
        assertEquals(OptionalInt.of(2), elementClaim.part());
        assertEquals(Optional.of("U"), elementClaim.conformance());
        assertFalse(elementClaim.xmpPresent());
    }

    @Test
    void overallNeverReportsPlainPassWhenExternalFindingPresent() {
        PdfConformancePreflight.StructuralReport structural =
                PdfConformancePreflight.parseStructural(OK_JSON);
        PdfConformancePreflight.Claim claim = new PdfConformancePreflight.Claim(
                OptionalInt.of(2), Optional.of("B"), true);
        var pass = PdfConformancePreflight.Finding.document("CLAIM_MATCHES",
                PdfConformancePreflight.CheckStatus.PASS_STRUCTURAL,
                PdfConformancePreflight.Severity.WARNING, "matches");
        var fail = PdfConformancePreflight.Finding.document("ENCRYPTED",
                PdfConformancePreflight.CheckStatus.FAIL_STRUCTURAL,
                PdfConformancePreflight.Severity.ERROR, "encrypted");
        var external = PdfConformancePreflight.Finding.document("PDF_A_FULL_VALIDATION",
                PdfConformancePreflight.CheckStatus.NOT_EVALUATED_EXTERNAL,
                PdfConformancePreflight.Severity.WARNING, "run veraPDF");

        var reportPass = new PdfConformancePreflight.Report(
                PdfConformancePreflight.Target.PDF_A_2B, claim, structural, List.of(pass, external));
        assertEquals(PdfConformancePreflight.CheckStatus.NOT_EVALUATED_EXTERNAL, reportPass.overall());

        var reportFail = new PdfConformancePreflight.Report(
                PdfConformancePreflight.Target.PDF_A_2B, claim, structural, List.of(pass, fail, external));
        assertEquals(PdfConformancePreflight.CheckStatus.FAIL_STRUCTURAL, reportFail.overall());
        assertEquals(1, reportFail.findings(PdfConformancePreflight.CheckStatus.FAIL_STRUCTURAL).size());
    }

    @Test
    void targetLettersAndParts() {
        assertEquals(1, PdfConformancePreflight.Target.PDF_A_1B.part());
        assertEquals(Optional.of("U"), PdfConformancePreflight.Target.PDF_A_2U.conformance());
        assertTrue(PdfConformancePreflight.Target.PDF_A_4.conformance().isEmpty());
        assertTrue(PdfConformancePreflight.Target.PDF_UA_1.isUa());
        assertFalse(PdfConformancePreflight.Target.PDF_A_2B.isUa());
    }
}
