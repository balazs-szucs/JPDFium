package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.SyntheticPdfFactory;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.OptionalInt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfConformancePreflightIntegrationTest {

    @BeforeAll
    static void requireFullNative() {
        assumeTrue(NativeRuntime.isFull(), "preflight integration requires real PDFium natives");
        assumeTrue(PdfStructuralInspector.isSupported(), "qpdf inspection unavailable");
    }

    private static Path fixtureInput() throws Exception {
        URL url = PdfConformancePreflightIntegrationTest.class
                .getResource("/synth/conformance-preflight/input.pdf");
        assertNotNull(url, "conformance fixture missing");
        return Path.of(url.toURI());
    }

    @Test
    void claimedA2bFilePassesStructuralChecksButStaysExternal() throws Exception {
        PdfConformancePreflight.Report report = PdfConformancePreflight.preflight(
                Files.readAllBytes(fixtureInput()), PdfConformancePreflight.Target.PDF_A_2B);
        assertEquals(OptionalInt.of(2), report.claim().part());
        assertTrue(report.claim().conformance().filter("B"::equals).isPresent());
        assertTrue(report.findings().stream().anyMatch(f -> f.ruleId().equals("CLAIM_MATCHES")));
        assertTrue(report.findings(PdfConformancePreflight.CheckStatus.FAIL_STRUCTURAL).isEmpty(),
                () -> report.findings().toString());
        assertEquals(PdfConformancePreflight.CheckStatus.NOT_EVALUATED_EXTERNAL, report.overall());
        assertTrue(report.findings().stream().anyMatch(
                f -> f.ruleId().equals("PDF_A_FULL_VALIDATION")
                        && f.status() == PdfConformancePreflight.CheckStatus.NOT_EVALUATED_EXTERNAL));
    }

    @Test
    void wrongTargetPartFailsClaimMismatch() throws Exception {
        PdfConformancePreflight.Report report = PdfConformancePreflight.preflight(
                Files.readAllBytes(fixtureInput()), PdfConformancePreflight.Target.PDF_A_1B);
        assertTrue(report.findings().stream().anyMatch(
                f -> f.ruleId().equals("CLAIM_MISMATCH")
                        && f.status() == PdfConformancePreflight.CheckStatus.FAIL_STRUCTURAL));
        assertEquals(PdfConformancePreflight.CheckStatus.FAIL_STRUCTURAL, report.overall());
    }

    @Test
    void unclaimedSyntheticFailsClaimMissing() throws Exception {
        byte[] plain = SyntheticPdfFactory.createDiverse(1);
        PdfConformancePreflight.Report report = PdfConformancePreflight.preflight(
                plain, PdfConformancePreflight.Target.PDF_A_2B);
        assertTrue(report.findings().stream().anyMatch(
                f -> f.ruleId().equals("CLAIM_MISSING")
                        || f.ruleId().equals("CLAIM_NOT_READABLE")));
        assertEquals(PdfConformancePreflight.CheckStatus.FAIL_STRUCTURAL, report.overall());
    }

    @Test
    void documentOverloadAddsFontAndTransparencyChecks() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixtureInput())) {
            PdfConformancePreflight.Report report = PdfConformancePreflight.preflight(
                    doc, PdfConformancePreflight.Target.PDF_A_2B);
            assertTrue(report.findings().stream().anyMatch(
                    f -> f.ruleId().equals("FONTS_EMBEDDED") || f.ruleId().equals("FONT_NOT_EMBEDDED")));
            assertTrue(report.findings().stream().anyMatch(
                    f -> f.ruleId().equals("TRANSPARENCY_ABSENT")
                            || f.ruleId().equals("TRANSPARENCY_FORBIDDEN")));
            assertTrue(report.findings().stream().anyMatch(
                    f -> f.ruleId().equals("PDF_A_FULL_VALIDATION")));
        }
    }

    @Test
    void encryptedBytesFailWithTypedFindings() throws Exception {
        byte[] plain = SyntheticPdfFactory.createDiverse(1);
        byte[] encrypted = PdfSecurity.encryptBytes(plain, "user", "owner", PdfSecurity.PERM_ALL);
        assertNotNull(encrypted);
        PdfConformancePreflight.Report locked = PdfConformancePreflight.preflight(
                encrypted, PdfConformancePreflight.Target.PDF_A_2B);
        assertTrue(locked.structural().requiresPassword());
        assertEquals(PdfConformancePreflight.CheckStatus.FAIL_STRUCTURAL, locked.overall());
    }
}
