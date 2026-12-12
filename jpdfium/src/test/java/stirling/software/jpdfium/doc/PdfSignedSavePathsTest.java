package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSInteger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.model.PdfVersion;
import stirling.software.jpdfium.redact.PdfRedactor;
import stirling.software.jpdfium.redact.RedactOptions;

/**
 * Signed-input honesty for the byte-level save paths: whole-file rewrites
 * (qpdf optimize/merge/version, redaction, PDF/X) must refuse typed instead
 * of silently invalidating the signature. Fixtures: the real signed
 * {@code irs_f1040.pdf} (PDFium's signature count misses its /Perms
 * signature, so the byte scan matters) plus a synthetic orphan-signature
 * document built with PDFBox (placeholder /Contents, real /ByteRange array).
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfSignedSavePathsTest {

    private static Path resource(String path) throws Exception {
        URL url = PdfSignedSavePathsTest.class.getResource(path);
        assertNotNull(url, path + " test resource missing");
        return Path.of(url.toURI());
    }

    private static byte[] signedBytes() throws Exception {
        return Files.readAllBytes(resource("/pdfs/general/irs_f1040.pdf"));
    }

    private static byte[] unsignedBytes() throws Exception {
        return Files.readAllBytes(resource("/pdfs/general/minimal.pdf"));
    }

    /**
     * Hand-built one-page PDF whose catalog references an orphan /Type/Sig
     * dictionary (no AcroForm field points at it, so PDFium's signature
     * enumeration cannot see it). Hand-built so the /ByteRange marker is in
     * the bytes verbatim, and referenced from the catalog so a PDFium
     * re-save keeps it for the document-form raw scan.
     */
    private static byte[] orphanSignatureBytes() {
        String[] objects = {
            "<< /Type /Catalog /Pages 2 0 R /MockSig 4 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>",
            "<< /Type /Sig /ByteRange [0 100 200 50] /Contents (deadbeef) >>",
        };
        StringBuilder out = new StringBuilder("%PDF-1.4\n");
        int[] offsets = new int[objects.length + 1];
        for (int i = 0; i < objects.length; i++) {
            offsets[i + 1] = out.length();
            out.append(i + 1).append(" 0 obj\n").append(objects[i]).append("\nendobj\n");
        }
        int xrefPos = out.length();
        out.append("xref\n0 ").append(offsets.length).append("\n0000000000 65535 f \n");
        for (int i = 1; i < offsets.length; i++) {
            out.append(String.format("%010d 00000 n \n", offsets[i]));
        }
        out.append("trailer\n<< /Size ").append(offsets.length)
                .append(" /Root 1 0 R >>\nstartxref\n").append(xrefPos).append("\n%%EOF\n");
        return out.toString().getBytes(StandardCharsets.US_ASCII);
    }

    private static void assertSignatureRefusal(Runnable action, String what) {
        JPDFiumException e = assertThrows(JPDFiumException.class, action::run,
                what + " must refuse signed input");
        assertTrue(e.getMessage().contains("signature"),
                what + " refusal must name the signature: " + e.getMessage());
    }

    @Test
    void optimizerByteRoutesRefuseSigned() throws Exception {
        assumeTrue(PdfOptimizer.isSupported(), "qpdf native unavailable");
        byte[] signed = signedBytes();
        assertSignatureRefusal(() -> PdfOptimizer.optimize(signed,
                PdfOptimizer.RECOMPRESS_FLATE | PdfOptimizer.COMPRESS_STREAMS, 9,
                PdfOptimizer.OBJECT_STREAMS_GENERATE, PdfOptimizer.STREAM_DATA_COMPRESS,
                PdfOptimizer.DECODE_LEVEL_GENERALIZED), "optimize(byte[])");
        assertSignatureRefusal(() -> PdfOptimizer.compress(signed, 9, false, false),
                "compress(byte[])");
        assertSignatureRefusal(() -> PdfOptimizer.repair(signed), "repair(byte[])");
        assertSignatureRefusal(() -> PdfOptimizer.normalizeContent(signed),
                "normalizeContent(byte[])");
        // Unsigned control still optimizes.
        assertNotNull(PdfOptimizer.optimize(unsignedBytes(),
                PdfOptimizer.RECOMPRESS_FLATE, 9, PdfOptimizer.OBJECT_STREAMS_PRESERVE,
                PdfOptimizer.STREAM_DATA_COMPRESS, PdfOptimizer.DECODE_LEVEL_GENERALIZED));
    }

    @Test
    void optimizerFileRoutesRefuseSigned(@TempDir Path dir) throws Exception {
        assumeTrue(PdfOptimizer.isSupported(), "qpdf native unavailable");
        Path in = dir.resolve("signed.pdf");
        Files.write(in, signedBytes());
        Path out = dir.resolve("out.pdf");
        assertSignatureRefusal(() -> {
            try {
                PdfOptimizer.optimize(in, out, PdfOptimizer.RECOMPRESS_FLATE, 9,
                        PdfOptimizer.OBJECT_STREAMS_GENERATE, PdfOptimizer.STREAM_DATA_COMPRESS,
                        PdfOptimizer.DECODE_LEVEL_GENERALIZED);
            } catch (java.io.IOException e) {
                throw new JPDFiumException(e.getMessage(), e);
            }
        }, "optimize(Path,Path)");
        assertFalse(Files.exists(out), "refused optimization must not write output");
        assertSignatureRefusal(() -> PdfStreamOptimizer.optimize(in, dir.resolve("stream.pdf")),
                "PdfStreamOptimizer.optimize");
        assertSignatureRefusal(() -> PdfStreamOptimizer.compact(in, dir.resolve("compact.pdf")),
                "PdfStreamOptimizer.compact");
        assertSignatureRefusal(() -> PdfLinearizer.linearize(in, dir.resolve("lin.pdf")),
                "PdfLinearizer.linearize");
    }

    @Test
    void mergerRefusesAnySignedInput(@TempDir Path dir) throws Exception {
        assumeTrue(PdfMerger.isSupported(), "qpdf merge unavailable");
        byte[] signed = signedBytes();
        byte[] unsigned = unsignedBytes();
        assertSignatureRefusal(() -> PdfMerger.mergeBytes(List.of(unsigned, signed)),
                "mergeBytes");
        Path signedPath = dir.resolve("signed.pdf");
        Files.write(signedPath, signed);
        Path unsignedPath = dir.resolve("unsigned.pdf");
        Files.write(unsignedPath, unsigned);
        Path out = dir.resolve("merged.pdf");
        assertSignatureRefusal(() -> {
            try {
                PdfMerger.merge(List.of(unsignedPath, signedPath), out);
            } catch (java.io.IOException e) {
                throw new JPDFiumException(e.getMessage(), e);
            }
        }, "merge(Path...)");
        assertFalse(Files.exists(out), "refused merge must not write output");
        try (PdfDocument signedDoc = PdfDocument.open(signedPath);
             PdfDocument unsignedDoc = PdfDocument.open(unsignedPath)) {
            assertSignatureRefusal(() -> PdfMerger.mergeDocuments(unsignedDoc, signedDoc),
                    "mergeDocuments");
        }
        // Unsigned control still merges.
        assertNotNull(PdfMerger.mergeBytes(List.of(unsigned, unsigned)));
    }

    @Test
    void redactorRefusesSignedOnEveryEntryPoint(@TempDir Path dir) throws Exception {
        byte[] signed = signedBytes();
        RedactOptions options = RedactOptions.builder().addWord("Signature1").build();
        assertSignatureRefusal(() -> PdfRedactor.redact(signed, options), "redact(byte[])");
        Path signedPath = dir.resolve("signed.pdf");
        Files.write(signedPath, signed);
        assertSignatureRefusal(() -> PdfRedactor.redact(signedPath, options), "redact(Path)");
        try (PdfDocument doc = PdfDocument.open(signedPath)) {
            assertSignatureRefusal(() -> PdfRedactor.redact(doc, options), "redact(PdfDocument)");
        }
    }

    @Test
    void versionRewriteRefusesSigned(@TempDir Path dir) throws Exception {
        assumeTrue(PdfOptimizer.isSupported(), "qpdf native unavailable");
        byte[] signed = signedBytes();
        assertSignatureRefusal(() -> PdfVersionConverter.forceVersion(signed, PdfVersion.V1_4),
                "forceVersion(byte[])");
        Path in = dir.resolve("signed.pdf");
        Files.write(in, signedBytes());
        assertSignatureRefusal(() -> PdfVersionConverter.forceVersion(
                in, dir.resolve("v14.pdf"), PdfVersion.V1_4), "forceVersion(Path,Path)");
    }

    @Test
    void pdfXRefusesOrphanSignatureOnPathAndDocumentForms(@TempDir Path dir) throws Exception {
        assumeTrue(PdfXConverter.isSupported(), "PDF/X native pipeline unavailable");
        PdfXOptions options = PdfXOptions.builder()
                .standard(PdfXStandard.PDF_X_4)
                .useCompactCmyk()
                .title("Orphan Sig")
                .build();
        Path in = dir.resolve("orphan.pdf");
        Files.write(in, orphanSignatureBytes());
        assertSignatureRefusal(() -> {
            try {
                PdfXConverter.applyMetadata(in, dir.resolve("out.pdf"), options);
            } catch (java.io.IOException e) {
                throw new JPDFiumException(e.getMessage(), e);
            }
        }, "PdfXConverter.applyMetadata(Path,Path)");
        try (PdfDocument doc = PdfDocument.open(in)) {
            assertSignatureRefusal(() -> PdfXConverter.applyMetadata(doc, options),
                    "PdfXConverter.applyMetadata(PdfDocument)");
        }
    }

    @Test
    void compressorStillPreservesSignedUnchanged() throws Exception {
        byte[] original = signedBytes();
        try (PdfDocument doc = PdfDocument.open(original)) {
            var out = PdfCompressor.compress(doc,
                    CompressOptions.builder().preset(CompressPreset.LOSSLESS).build());
            assertArrayEquals(original, out.bytes());
            assertTrue(out.result().warnings().stream().anyMatch(w -> w.contains("signature")));
        }
    }

    @Test
    void synthOrphanBytesCarryByteRangeMarker() throws Exception {
        byte[] synth = orphanSignatureBytes();
        assertTrue(PdfSignatureGuard.inspect(synth).signed(),
                "synthetic fixture must carry a real /ByteRange array: "
                        + new String(synth, StandardCharsets.ISO_8859_1).contains("/ByteRange"));
    }

}
