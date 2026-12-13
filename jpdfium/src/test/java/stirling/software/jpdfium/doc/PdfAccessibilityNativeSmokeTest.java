package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.PdfDocument;

/**
 * Native-backed test for {@link PdfAccessibilityChecker} over the synth trio
 * in {@code /synth/a11y-check/} (tagged fixture: title + element Lang present,
 * no outline, one Figure without Alt, non-embedded Helvetica). Gated on
 * {@code -Djpdfium.smoke=true} like the other real-native suites; the class
 * name matches the {@code nativeSmokeTest} task filter ({@code *NativeSmokeTest}).
 */
@EnabledIfSystemProperty(named = "jpdfium.smoke", matches = "true")
class PdfAccessibilityNativeSmokeTest {

    private Path copyFixture(Path tmp, String name) throws Exception {
        Path out = tmp.resolve(name);
        try (InputStream in = getClass().getResourceAsStream("/synth/a11y-check/" + name)) {
            assertNotNull(in, "synth fixture missing: /synth/a11y-check/" + name);
            Files.copy(in, out);
        }
        return out;
    }

    private String resourceText(String name) throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/synth/a11y-check/" + name)) {
            assertNotNull(in, "synth fixture missing: /synth/a11y-check/" + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void reportMatchesSynthExpectation(@TempDir Path tmp) throws Exception {
        Path pdf = copyFixture(tmp, "input.pdf");
        PdfAccessibilityChecker.Report report;
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            report = PdfAccessibilityChecker.check(doc);
        }
        assertEquals(resourceText("output.txt"), report.toText());
        assertTrue(report.tagged());
        assertTrue(report.titlePresent());
        assertTrue(report.langPresent());
        assertFalse(report.outlinePresent());
        assertEquals(1, report.altTextMissingCount());
        assertEquals(1, report.count(PdfAccessibilityChecker.Rule.FONT_NOT_EMBEDDED));
        assertEquals(1, report.count(PdfAccessibilityChecker.Rule.OUTLINE_MISSING));
        assertEquals(1, report.count(PdfAccessibilityChecker.Rule.ALT_TEXT_MISSING));
    }
}
