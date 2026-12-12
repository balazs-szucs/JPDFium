package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDSignatureField;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.exception.SignedSaveException;
import stirling.software.jpdfium.model.Rect;

/**
 * Incremental saves must not silently append a revision that changes objects
 * an existing signature covers: the signed prefix and its digest survive,
 * but viewers enforcing the certification/DocMDP permissions invalidate the
 * signature. A modified signed document is therefore refused, while an
 * unmodified one round-trips byte-for-byte and unsigned documents (including
 * unsigned signature fields, which have no {@code /ByteRange} yet) save
 * incrementally as before.
 *
 * <p>Integration-gated: requires the real PDFium native (the stub has no
 * signature model).
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class SignedIncrementalSaveTest {

    @TempDir Path tempDir;

    private static byte[] blankPdf() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    /** Sign-like incremental append via PDFBox: signature carries a true /ByteRange. */
    private static byte[] signedPdf(byte[] blank) throws Exception {
        try (PDDocument doc = Loader.loadPDF(blank)) {
            PDSignature signature = new PDSignature();
            signature.setFilter(PDSignature.FILTER_ADOBE_PPKLITE);
            signature.setSubFilter(PDSignature.SUBFILTER_ADBE_PKCS7_DETACHED);
            signature.setName("Signer One");
            doc.addSignature(signature, content -> new byte[] {1, 2, 3, 4});
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.saveIncremental(out);
            return out.toByteArray();
        }
    }

    private static byte[] twiceSignedPdf(byte[] blank) throws Exception {
        byte[] once = signedPdf(blank);
        try (PDDocument doc = Loader.loadPDF(once)) {
            PDSignature signature = new PDSignature();
            signature.setFilter(PDSignature.FILTER_ADOBE_PPKLITE);
            signature.setSubFilter(PDSignature.SUBFILTER_ADBE_PKCS7_DETACHED);
            signature.setName("Signer Two");
            doc.addSignature(signature, content -> new byte[] {5, 6, 7, 8});
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.saveIncremental(out);
            return out.toByteArray();
        }
    }

    private static Path unsignedSignatureFieldPdf(Path out) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            doc.addPage(page);
            PDAcroForm acro = new PDAcroForm(doc);
            doc.getDocumentCatalog().setAcroForm(acro);
            PDSignatureField field = new PDSignatureField(acro);
            field.setPartialName("Signature1");
            acro.getFields().add(field);
            PDAnnotationWidget widget = field.getWidgets().get(0);
            widget.setRectangle(new PDRectangle(72, 72, 200, 50));
            widget.setPage(page);
            page.getAnnotations().add(widget);
            doc.save(out.toFile());
        }
        return out;
    }

    @Test
    void modifiedSignedDocumentRefusesIncrementalSave() throws Exception {
        byte[] signed = signedPdf(blankPdf());
        // Metadata lives in an Info object written before signing
        // (an earlier object covered by the signature).
        try (PdfDocument doc = PdfDocument.open(signed)) {
            doc.setMetadata("Title", "Changed after signing");
            SignedSaveException error = assertThrows(SignedSaveException.class,
                    doc::saveBytesIncremental);
            assertTrue(error.getMessage().contains("signature"),
                    "refusal must name the signature: " + error.getMessage());
        }
        // Page geometry is another pre-signing object; the refusal is not
        // specific to metadata edits.
        try (PdfDocument doc = PdfDocument.open(signed)) {
            try (PdfPage page = doc.page(0)) {
                page.setMediaBox(Rect.of(0, 0, 300, 300));
            }
            assertThrows(SignedSaveException.class, doc::saveBytesIncremental);
        }
    }

    @Test
    void modifiedTwiceSignedDocumentRefusesIncrementalSave() throws Exception {
        byte[] signed = twiceSignedPdf(blankPdf());
        try (PdfDocument doc = PdfDocument.open(signed)) {
            assertEquals(2, doc.signatureCount(), "fixture must carry two signatures");
            doc.setMetadata("Title", "Changed after second signing");
            SignedSaveException error = assertThrows(SignedSaveException.class,
                    doc::saveBytesIncremental);
            assertTrue(error.getMessage().contains("signature"),
                    "refusal must name the signature: " + error.getMessage());
        }
    }

    @Test
    void modifiedRealWorldSignedFormRefusesIncrementalSave() throws Exception {
        URL url = SignedIncrementalSaveTest.class.getResource("/pdfs/general/irs_f1040.pdf");
        assertNotNull(url, "irs_f1040.pdf test resource missing");
        Path src = Path.of(url.toURI());
        // PDFium's enumeration can miss this form's signature (see
        // PdfCompressorGateTest), but the raw bytes carry a /ByteRange
        // array; the guard must still refuse via its byte-scan fallback.
        byte[] raw = Files.readAllBytes(src);
        assertTrue(new String(raw, java.nio.charset.StandardCharsets.ISO_8859_1)
                        .contains("/ByteRange["),
                "fixture must carry a /ByteRange array");
        try (PdfDocument doc = PdfDocument.open(src)) {
            doc.setMetadata("Title", "Changed after signing");
            assertThrows(SignedSaveException.class, doc::saveBytesIncremental);
        }
    }

    @Test
    void unmodifiedSignedDocumentIncrementalSaveIsByteIdentical() throws Exception {
        byte[] signed = signedPdf(blankPdf());
        try (PdfDocument doc = PdfDocument.open(signed)) {
            assertArrayEquals(signed, doc.saveBytesIncremental(),
                    "with no edits the incremental save must return the open-time bytes");
        }
    }

    @Test
    void modifiedUnsignedDocumentStillSavesIncrementally() throws Exception {
        byte[] blank = blankPdf();
        try (PdfDocument doc = PdfDocument.open(blank)) {
            doc.setMetadata("Title", "Unsigned edit");
            byte[] out = doc.saveBytesIncremental();
            assertTrue(out.length > 0);
            Path outPath = tempDir.resolve("unsigned-incremental.pdf");
            Files.write(outPath, out);
            try (PdfDocument reopened = PdfDocument.open(outPath)) {
                assertEquals("Unsigned edit", reopened.metadata("Title").orElse(null));
            }
        }
    }

    @Test
    void modifiedUnsignedSignatureFieldStillSavesIncrementally() throws Exception {
        Path pdf = unsignedSignatureFieldPdf(tempDir.resolve("unsigned-sig-field.pdf"));
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertFalse(doc.signatureDetails(0).signed());
            doc.setMetadata("Title", "Preparing to sign");
            assertTrue(doc.saveBytesIncremental().length > 0,
                    "an unsigned signature field has no /ByteRange to invalidate");
        }
    }
}
