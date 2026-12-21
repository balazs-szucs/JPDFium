package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.model.PdfVersion;
import stirling.software.jpdfium.model.SaveOptions;

class SignedRewriteGuardTest {

    private static byte[] syntheticSignedPdf() {
        return """
                %PDF-1.7
                1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj
                2 0 obj<</Type/Pages/Count 0/Kids[]>>endobj
                3 0 obj<</Type/Sig/SubFilter/adbe.pkcs7.detached/ByteRange[0 100 200 50]/Contents<00>>>endobj
                %%EOF
                """
                .getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] unsignedPdf() {
        return """
                %PDF-1.7
                1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj
                2 0 obj<</Type/Pages/Count 0/Kids[]>>endobj
                %%EOF
                """
                .getBytes(StandardCharsets.US_ASCII);
    }

    @Test
    void detectsEmbeddedSignatureAcrossChunkBoundary(@TempDir Path dir) throws Exception {
        byte[] signed = syntheticSignedPdf();
        assertTrue(PdfSignatures.hasEmbeddedSignature(signed));
        assertFalse(PdfSignatures.hasEmbeddedSignature(unsignedPdf()));

        Path boundaryFile = dir.resolve("boundary.pdf");
        byte[] pad = new byte[64 * 1024 - 4];
        java.util.Arrays.fill(pad, (byte) ' ');
        byte[] combined = new byte[pad.length + signed.length];
        System.arraycopy(pad, 0, combined, 0, pad.length);
        System.arraycopy(signed, 0, combined, pad.length, signed.length);
        Files.write(boundaryFile, combined);
        assertTrue(PdfSignatures.hasEmbeddedSignature(boundaryFile));
    }

    @Test
    void fullRewriteRoutesRefuseSignedDocuments(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("signed.pdf");
        Path out = dir.resolve("out.pdf");
        byte[] signed = syntheticSignedPdf();
        Files.write(in, signed);

        assertRefuses(() -> PdfLinearizer.linearize(in, out));
        assertRefuses(() -> PdfOptimizer.optimize(signed, 0, PdfOptimizer.DEFAULT,
                PdfOptimizer.DEFAULT, PdfOptimizer.DEFAULT, PdfOptimizer.DEFAULT));
        assertRefuses(() -> PdfOptimizer.optimize(in, out, 0, PdfOptimizer.DEFAULT,
                PdfOptimizer.DEFAULT, PdfOptimizer.DEFAULT, PdfOptimizer.DEFAULT));
        assertRefuses(() -> PdfStreamOptimizer.optimize(in, out));
        assertRefuses(() -> PdfStreamOptimizer.compact(in, out));
        assertRefuses(() -> PdfSecurity.encrypt(in, out, "u", "o", 0, 256));
        assertRefuses(() -> PdfSecurity.encryptBytes(signed, "u", "o", 0, 256));
        assertRefuses(() -> PdfSecurity.decrypt(in, out, "u"));
        assertRefuses(() -> PdfSecurity.decryptBytes(signed, "u"));
        assertRefuses(() -> PdfSecurity.copyEncryption(in, out, in, "u",
                SaveOptions.fast()));
        assertRefuses(() -> PdfVersionConverter.forceVersion(signed, PdfVersion.V1_7));
        assertRefuses(() -> PdfVersionConverter.forceVersion(in, out, PdfVersion.V1_7));
        assertRefuses(() -> PdfOutputIntent.apply(signed, new byte[] {1, 2, 3}, null));
        assertRefuses(() -> PdfOutputIntent.applyPdfxMetadata(signed, new byte[] {1, 2, 3}, null,
                "PDF/X-4", ""));
        if (PdfOutputIntent.isSupported()) {
            assertRefuses(() -> PdfOutputIntent.apply(in, out, new byte[] {1, 2, 3}, null));
        }
        if (PdfOutputIntent.pdfxSupported()) {
            assertRefuses(() -> PdfOutputIntent.applyPdfxMetadata(in, out, new byte[] {1, 2, 3}, null,
                    "PDF/X-4", ""));
        }
        assertFalse(Files.exists(out));
    }

    private static void assertRefuses(Executable action) {
        JPDFiumException ex = assertThrows(JPDFiumException.class, action::run);
        assertTrue(ex.getMessage().contains(PdfSignatures.REFUSAL_MARKER), ex.getMessage());
    }

    @FunctionalInterface
    private interface Executable {
        void run() throws Exception;
    }
}
