package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Form-field data export fidelity (XFDF/FDF): values, radio/checkbox
 * states, signature-field exclusion, and multi-select choice handling.
 * Fixtures are synthetic (see fd91 report): merged field+widget dicts,
 * separate field+widget dicts, and edge states (radio-none, /I-only
 * multi-select, empty text, literal-string escapes).
 */
class PdfAnnotationExchangeFormDataTest {

    @BeforeAll
    static void loadNative() {
        NativeLoader.ensureLoaded();
    }

    @Test
    void mergedControlExportsValuesAndExcludesSignature() throws Exception {
        Path input = loadResource("/pdfs/general/fd91_formdata_merged.pdf");
        try (PdfDocument doc = PdfDocument.open(input)) {
            String xfdf = PdfAnnotationExchange.exportFormXfdf(doc);
            assertTrue(xfdf.contains("<field name=\"mText\">\n"
                    + "      <value>merged &amp; &lt;text&gt;</value>"), xfdf);
            assertTrue(xfdf.contains("<field name=\"mCheck\">\n"
                    + "      <value>Yes</value>"), xfdf);
            assertTrue(xfdf.contains("<field name=\"mCheckOff\">\n"
                    + "      <value>Off</value>"), xfdf);
            assertTrue(xfdf.contains("<field name=\"mChoice\">\n"
                    + "      <value>Red</value>"), xfdf);
            assertFalse(xfdf.contains("mSig"), xfdf);

            String fdf = new String(PdfAnnotationExchange.exportFdf(doc), StandardCharsets.UTF_8);
            assertTrue(fdf.contains("/Fields ["), fdf);
            assertTrue(fdf.contains("<< /T (mText) /V (merged & <text>) >>"), fdf);
            assertTrue(fdf.contains("<< /T (mCheck) /V /Yes >>"), fdf);
            assertTrue(fdf.contains("<< /T (mCheckOff) /V /Off >>"), fdf);
            assertTrue(fdf.contains("<< /T (mChoice) /V (Red) /I [ 1 ] >>"), fdf);
            assertFalse(fdf.contains("(mSig)"), fdf);
        } finally {
            Files.deleteIfExists(input);
        }
    }

    @Test
    void separateFieldsExportRadioCheckboxAndMultiChoice() throws Exception {
        Path input = loadResource("/pdfs/general/fd91_formdata_separate.pdf");
        try (PdfDocument doc = PdfDocument.open(input)) {
            String xfdf = PdfAnnotationExchange.exportFormXfdf(doc);
            assertTrue(xfdf.contains("<field name=\"sText\">\n"
                    + "      <value>separate value</value>"), xfdf);
            assertTrue(xfdf.contains("<field name=\"sCheck\">\n"
                    + "      <value>Yes</value>"), xfdf);
            assertTrue(xfdf.contains("<field name=\"sCheckOff\">\n"
                    + "      <value>Off</value>"), xfdf);
            // Three radio widgets, one field entry with the checked export value.
            assertEquals(1, countOccurrences(xfdf, "name=\"sRadio\""), xfdf);
            assertTrue(xfdf.contains("<field name=\"sRadio\">\n"
                    + "      <value>OptB</value>"), xfdf);
            // Multi-select choice: both selected values, in /I order.
            assertTrue(xfdf.contains("<field name=\"sChoiceMulti\">\n"
                    + "      <value>Reading</value>\n"
                    + "      <value>Music</value>"), xfdf);
            assertTrue(xfdf.contains("<field name=\"sChoice\">\n"
                    + "      <value>Red</value>"), xfdf);
            assertFalse(xfdf.contains("sSig"), xfdf);

            String fdf = new String(PdfAnnotationExchange.exportFdf(doc), StandardCharsets.UTF_8);
            assertTrue(fdf.contains("<< /T (sText) /V (separate value) >>"), fdf);
            assertTrue(fdf.contains("<< /T (sRadio) /V /OptB >>"), fdf);
            assertTrue(fdf.contains("<< /T (sChoiceMulti) /V [ (Reading) (Music) ] /I [ 0 2 ] >>"), fdf);
            assertTrue(fdf.contains("<< /T (sChoice) /V (Red) /I [ 1 ] >>"), fdf);
            assertFalse(fdf.contains("(sSig)"), fdf);
        } finally {
            Files.deleteIfExists(input);
        }
    }

    @Test
    void edgeExportsRadioNoneOffAndMultiSelectByIndicesOnly() throws Exception {
        Path input = loadResource("/pdfs/general/fd91_formdata_edge.pdf");
        try (PdfDocument doc = PdfDocument.open(input)) {
            String xfdf = PdfAnnotationExchange.exportFormXfdf(doc);
            assertTrue(xfdf.contains("<field name=\"eText\">\n"
                    + "      <value>a(b)\\c</value>"), xfdf);
            assertEquals(1, countOccurrences(xfdf, "name=\"eRadioNone\""), xfdf);
            assertTrue(xfdf.contains("<field name=\"eRadioNone\">\n"
                    + "      <value>Off</value>"), xfdf);
            // /V absent: values come from /I [1 3] against /Opt.
            assertTrue(xfdf.contains("<field name=\"eMultiByI\">\n"
                    + "      <value>Sports</value>\n"
                    + "      <value>Art</value>"), xfdf);
            assertTrue(xfdf.contains("<field name=\"eEmpty\">\n"
                    + "      <value></value>"), xfdf);

            String fdf = new String(PdfAnnotationExchange.exportFdf(doc), StandardCharsets.UTF_8);
            assertTrue(fdf.contains("<< /T (eText) /V (a\\(b\\)\\\\c) >>"), fdf);
            assertTrue(fdf.contains("<< /T (eRadioNone) /V /Off >>"), fdf);
            assertTrue(fdf.contains("<< /T (eMultiByI) /V [ (Sports) (Art) ] /I [ 1 3 ] >>"), fdf);
        } finally {
            Files.deleteIfExists(input);
        }
    }

    @Test
    void xfdfRoundTripSeparateIntoBlank() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "XFDF import requires full PDFium");
        String xfdf;
        Path source = loadResource("/pdfs/general/fd91_formdata_separate.pdf");
        try (PdfDocument doc = PdfDocument.open(source)) {
            xfdf = PdfAnnotationExchange.exportFormXfdf(doc);
        } finally {
            Files.deleteIfExists(source);
        }

        Path target = loadResource("/pdfs/general/fd91_formdata_separate_blank.pdf");
        try (PdfDocument doc = PdfDocument.open(target)) {
            PdfAnnotationExchange.ImportResult result =
                    PdfAnnotationExchange.importFormXfdf(doc, xfdf);
            assertEquals(6, result.fieldsImported(),
                    "text/check/radio/choice fields should fill: " + result.warnings());
            String after = PdfAnnotationExchange.exportFormXfdf(doc);
            assertTrue(after.contains("<value>separate value</value>"), after);
            assertTrue(after.contains("<field name=\"sCheck\">\n"
                    + "      <value>Yes</value>"), after);
            assertTrue(after.contains("<field name=\"sRadio\">\n"
                    + "      <value>OptB</value>"), after);
            assertTrue(after.contains("<field name=\"sChoiceMulti\">\n"
                    + "      <value>Reading</value>\n"
                    + "      <value>Music</value>"), after);
        } finally {
            Files.deleteIfExists(target);
        }
    }

    @Test
    void fdfRoundTripSeparateIntoBlank() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "FDF import requires full PDFium");
        byte[] fdf;
        Path source = loadResource("/pdfs/general/fd91_formdata_separate.pdf");
        try (PdfDocument doc = PdfDocument.open(source)) {
            fdf = PdfAnnotationExchange.exportFdf(doc);
        } finally {
            Files.deleteIfExists(source);
        }

        Path target = loadResource("/pdfs/general/fd91_formdata_separate_blank.pdf");
        try (PdfDocument doc = PdfDocument.open(target)) {
            PdfAnnotationExchange.ImportResult result =
                    PdfAnnotationExchange.importFdf(doc, fdf);
            assertEquals(6, result.fieldsImported(),
                    "FDF /Fields should fill: " + result.warnings());
            String after = PdfAnnotationExchange.exportFormXfdf(doc);
            assertTrue(after.contains("<value>separate value</value>"), after);
            assertTrue(after.contains("<field name=\"sRadio\">\n"
                    + "      <value>OptB</value>"), after);
            assertTrue(after.contains("<field name=\"sChoiceMulti\">\n"
                    + "      <value>Reading</value>\n"
                    + "      <value>Music</value>"), after);
        } finally {
            Files.deleteIfExists(target);
        }
    }

    @Test
    void fdfImportHonoursIndicesOnlyAndEscapedLiterals() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "FDF import requires full PDFium");
        String fdf = """
                %FDF-1.2
                1 0 obj
                << /FDF << /Fields [
                  << /T (sText) /V (via \\(fdf\\)) >>
                  << /T (sChoiceMulti) /I [ 1 3 ] >>
                ] >> >>
                endobj
                trailer
                << /Root 1 0 R >>
                %%EOF
                """;
        Path target = loadResource("/pdfs/general/fd91_formdata_separate_blank.pdf");
        try (PdfDocument doc = PdfDocument.open(target)) {
            PdfAnnotationExchange.ImportResult result = PdfAnnotationExchange.importFdf(
                    doc, fdf.getBytes(StandardCharsets.UTF_8));
            assertEquals(2, result.fieldsImported(), "warnings: " + result.warnings());
            String after = PdfAnnotationExchange.exportFormXfdf(doc);
            assertTrue(after.contains("<value>via (fdf)</value>"), after);
            assertTrue(after.contains("<field name=\"sChoiceMulti\">\n"
                    + "      <value>Sports</value>\n"
                    + "      <value>Art</value>"), after);
        } finally {
            Files.deleteIfExists(target);
        }
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    private Path loadResource(String resourcePath) throws Exception {
        try (InputStream is = getClass().getResourceAsStream(resourcePath)) {
            assertNotNull(is, resourcePath + " not found in test resources");
            Path tmp = Files.createTempFile("formdata-test-", ".pdf");
            Files.write(tmp, is.readAllBytes());
            return tmp;
        }
    }
}
