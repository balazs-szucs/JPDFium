package stirling.software.jpdfium.audit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.doc.NUpLayout;
import stirling.software.jpdfium.exception.JPDFiumException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression test for the libFuzzer crash class in
 * {@code FPDF_ImportNPagesToOne}: a malformed page tree must be rejected by the
 * bridge instead of aborting the process in {@code CPDF_Page}.
 */
class NUpMalformedPageTreeTest {

    private static final Path ARTIFACT =
            Path.of("src/test/resources/pdfs/malformed/minimized-nup-crash.pdf");

    @Test
    void malformedPageTreeDoesNotAbortNUp() {
        assertTrue(Files.exists(ARTIFACT), "crash artifact missing: " + ARTIFACT);
        try (PdfDocument doc = PdfDocument.open(ARTIFACT)) {
            assertThrows(JPDFiumException.class,
                    () -> NUpLayout.from(doc).grid(2, 2).build().toBytes(),
                    "malformed page tree should be rejected, not crash the JVM");
        }
    }

    @Test
    void malformedPageTreeDoesNotAbortNUpSave(@TempDir Path tmp) throws IOException {
        assertTrue(Files.exists(ARTIFACT), "crash artifact missing: " + ARTIFACT);
        Path out = tmp.resolve("nup.pdf");
        try (PdfDocument doc = PdfDocument.open(ARTIFACT)) {
            assertThrows(JPDFiumException.class,
                    () -> NUpLayout.from(doc).grid(2, 2).build().save(out),
                    "save() must validate the page tree before the direct-FFM import");
        }
    }
}
