package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.SyntheticPdfFactory;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.model.SaveOptions;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * {@code SaveOptions.linearized} end to end: PDFium's save has no linearization
 * flag, so the option runs a qpdf post-pass over the staged output. The result
 * must actually be linearized (the {@code /L} dictionary entry matches the file
 * length, agreeing with {@code qpdf --check-linearization}), the plain save of
 * the same document must not be, and every save route (file, temp file, stream,
 * bytes) must honour the option.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfLinearizedSaveTest {

    @BeforeAll
    static void requireFullNative() {
        assumeTrue(NativeRuntime.isFull(), "requires a full native build");
        assumeTrue(PdfLinearizer.isSupported(), "requires in-process qpdf");
    }

    @Test
    void linearizedFileSaveIsLinearizedAndValid(@TempDir Path tmp) throws Exception {
        byte[] synth = SyntheticPdfFactory.createDiverse(3);
        Path dest = tmp.resolve("linearized.pdf");
        try (PdfDocument doc = PdfDocument.open(synth)) {
            doc.saveTo(dest, SaveOptions.builder().linearized(true).build());
            // Control: a plain save of the same document is not linearized.
            Path plain = tmp.resolve("plain.pdf");
            doc.saveTo(plain);
            assertFalse(PdfLinearizer.isLinearized(Files.readAllBytes(plain)),
                    "plain save must not be linearized");
        }
        byte[] linearized = Files.readAllBytes(dest);
        assertTrue(PdfLinearizer.isLinearized(linearized),
                "linearized save must report linearized");
        String report = PdfStructuralInspector.inspect(linearized);
        assertNotNull(report);
        assertTrue(report.contains("\"linearized\":true"), report);
        assertTrue(report.contains("\"linearization_valid\":true"), report);
        try (PdfDocument doc = PdfDocument.open(linearized)) {
            assertEquals(3, doc.pageCount());
        }
    }

    @Test
    void linearizedTempStreamAndBytesRoutes(@TempDir Path tmp) throws Exception {
        byte[] synth = SyntheticPdfFactory.createDiverse(2);
        try (PdfDocument doc = PdfDocument.open(synth)) {
            Path temp = doc.saveToTempFile(SaveOptions.builder().linearized(true).build());
            try {
                assertTrue(PdfLinearizer.isLinearized(Files.readAllBytes(temp)),
                        "saveToTempFile(linearized) must be linearized");
            } finally {
                Files.deleteIfExists(temp);
            }

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.saveTo(out, SaveOptions.builder().linearized(true).verifyReopen(true).build());
            assertTrue(PdfLinearizer.isLinearized(out.toByteArray()),
                    "saveTo(stream, linearized) must be linearized");

            assertTrue(PdfLinearizer.isLinearized(doc.saveBytes(
                    SaveOptions.builder().linearized(true).build())),
                    "saveBytes(linearized) must be linearized");
            assertFalse(PdfLinearizer.isLinearized(doc.saveBytes()),
                    "saveBytes() must not be linearized");
        }
    }

    @Test
    void linearizedSaveHonoursByteBudget(@TempDir Path tmp) throws Exception {
        byte[] synth = SyntheticPdfFactory.createDiverse(3);
        Path dest = tmp.resolve("budget.pdf");
        Files.write(dest, new byte[] {1, 2, 3});
        try (PdfDocument doc = PdfDocument.open(synth)) {
            assertThrows(JPDFiumException.class, () -> doc.saveTo(dest,
                    SaveOptions.builder().linearized(true).maxOutputBytes(1024).build()));
        }
        assertEquals(3, Files.size(dest), "a refused save must leave the destination untouched");
    }

    @Test
    void pagelessLinearizedSaveFailsWithoutPublishing(@TempDir Path tmp) throws Exception {
        Path dest = tmp.resolve("empty-linearized.pdf");
        try (PdfDocument doc = PdfDocument.createEmpty()) {
            // qpdf cannot linearize a document with no pages; the save must
            // fail rather than silently publish unlinearized output.
            assertThrows(JPDFiumException.class,
                    () -> doc.saveTo(dest, SaveOptions.builder().linearized(true).build()));
        }
        assertFalse(Files.exists(dest), "a failed linearized save must not publish");
    }

    @Test
    void detectionRejectsStaleLengthAfterIncrementalSave(@TempDir Path tmp) throws Exception {
        assertFalse(PdfLinearizer.isLinearized(null));
        assertFalse(PdfLinearizer.isLinearized(new byte[0]));

        byte[] synth = SyntheticPdfFactory.createDiverse(1);
        Path plain = tmp.resolve("plain.pdf");
        Path linearizedPath = tmp.resolve("linearized.pdf");
        Files.write(plain, synth);
        PdfLinearizer.linearize(plain, linearizedPath);
        byte[] linearized = Files.readAllBytes(linearizedPath);
        assertTrue(PdfLinearizer.isLinearized(linearized));

        byte[] incremental;
        try (PdfDocument doc = PdfDocument.open(linearized)) {
            doc.setMetadata("Title", "fd544-detection-probe");
            incremental = doc.saveBytesIncremental();
        }
        assertFalse(PdfLinearizer.isLinearized(incremental),
                "an appended revision leaves a stale /L and is not linearized");
    }
}
