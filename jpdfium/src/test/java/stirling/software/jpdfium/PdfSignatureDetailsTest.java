package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDSignatureField;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.doc.SignatureDetails;
import stirling.software.jpdfium.exception.JPDFiumException;

/**
 * Signature model coverage: an unsigned signature field must be reported with
 * its field name, MALFORMED coverage and no digest.
 *
 * <p>Integration-gated: requires the real PDFium native (the stub has no
 * signature model).
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfSignatureDetailsTest {

    @TempDir Path tempDir;

    /** A one-page PDF with a single unsigned /FT /Sig field named Signature1. */
    private Path unsignedSignatureFieldPdf() throws Exception {
        Path out = tempDir.resolve("sig-field.pdf");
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
    void reportsUnsignedSignatureFieldWithoutDigest() throws Exception {
        Path pdf = unsignedSignatureFieldPdf();
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertTrue(doc.signatureRevisionCount() >= 1, "fresh PDF has at least one revision");

            SignatureDetails details = doc.signatureDetails(0);
            assertEquals("Signature1", details.fieldName());
            assertFalse(details.signed(), "the field is unsigned");
            assertEquals(SignatureDetails.COVERAGE_MALFORMED, details.coverage());
            assertNull(details.byteRange(), "unsigned fields carry no /ByteRange");
            assertTrue(details.revisionChainValid(), "PDFBox writes a valid revision chain");

            assertThrows(JPDFiumException.class, () -> doc.signatureDigest(0, 1),
                    "an unsigned field has no byte range to digest");
        }
    }

    // Hand-written one-revision PDFs with a fixed-width /ByteRange placeholder
    // (SG07 syntheses), so the correct whole-file range is stable across the
    // two assembly passes. /Contents is a 64-byte signer placeholder carrying
    // a 7-byte DER object (SEQUENCE { INTEGER 1, NULL }): 30 05 02 01 01 05 00.
    private static final String PH_BR = "[0000000000 0000000000 0000000000 0000000000]";
    private static final String DER7_HEX =
            HexFormat.of().formatHex(new byte[] {0x30, 0x05, 0x02, 0x01, 0x01, 0x05, 0x00});
    private static final int DER7_LEN = 7;
    private static final int CONTENTS_LEN = 64;

    private Path signedPdf(String name, String contentsHex) throws Exception {
        String sigBody = "<< /Type/Sig /Filter/Adobe.PPKLite"
                + " /SubFilter/adbe.pkcs7.detached"
                + " /ByteRange" + PH_BR + " /Contents<" + contentsHex + ">"
                + " /M(D:20261212000000Z)>>";
        String[] objs = {
            "<< /Type/Catalog /Pages 2 0 R /AcroForm 5 0 R >>",
            "<< /Type/Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type/Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources <<>> /Annots [4 0 R] >>",
            "<< /Type/Annot /Subtype/Widget /FT/Sig /T(Signature1) /V 6 0 R /Rect [0 0 0 0] /F 4 >>",
            "<< /Fields [4 0 R] /SigFlags 3 >>",
            sigBody,
            "<< /Title(SG07) >>",
        };
        byte[] data = assemble(objs, PH_BR);
        int lt = indexOf(data, "/Contents<".getBytes(StandardCharsets.ISO_8859_1));
        assertTrue(lt >= 0, "fixture carries a /Contents placeholder");
        lt += "/Contents".length();
        int gt = indexOf(data, ">".getBytes(StandardCharsets.ISO_8859_1), lt);
        String br = "[%010d %010d %010d %010d]".formatted(0L, (long) lt, (long) gt + 1,
                (long) (data.length - gt - 1));
        data = assemble(objs, br);
        Path out = tempDir.resolve(name);
        Files.write(out, data);
        return out;
    }

    private static byte[] assemble(String[] objs, String byteRange) {
        StringBuilder head = new StringBuilder("%PDF-1.7\n");
        StringBuilder body = new StringBuilder();
        int[] offsets = new int[objs.length];
        for (int i = 0; i < objs.length; i++) {
            offsets[i] = head.length() + body.length();
            body.append(i + 1).append(" 0 obj\n")
                    .append(objs[i].replace(PH_BR, byteRange)).append("\nendobj\n");
        }
        int xref = head.length() + body.length();
        StringBuilder tail = new StringBuilder();
        tail.append("xref\n0 ").append(objs.length + 1).append("\n0000000000 65535 f\r\n");
        for (int off : offsets) {
            tail.append("%010d 00000 n\r\n".formatted(off));
        }
        tail.append("trailer\n<< /Size ").append(objs.length + 1)
                .append(" /Root 1 0 R /Info 7 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        return (head.toString() + body + tail).getBytes(StandardCharsets.ISO_8859_1);
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        return indexOf(haystack, needle, 0);
    }

    private static int indexOf(byte[] haystack, byte[] needle, int from) {
        outer:
        for (int i = from; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    /**
     * SG07 shape 04: a really-signed document whose oversized /Contents
     * placeholder is padded with 0xFF bytes after the DER object (the SG07
     * synth verifies with OpenSSL CMS; BouncyCastle/DSS single-object reads
     * accept it). The DER parses and the digest is valid, so the signature
     * must not be reported MALFORMED with the DER suppressed: zero padding
     * stays WHOLE, non-zero padding demotes to PARTIAL with the DER exposed.
     */
    @Test
    void nonZeroContentsPaddingIsPartialWithDerExposed() throws Exception {
        String zeroPadded = DER7_HEX + "00".repeat(CONTENTS_LEN - DER7_LEN);
        try (PdfDocument doc = PdfDocument.open(signedPdf("sig-zero-pad.pdf", zeroPadded))) {
            SignatureDetails d = doc.signatureDetails(0);
            assertTrue(d.signed());
            assertEquals(SignatureDetails.COVERAGE_WHOLE_REVISION, d.coverage());
            assertEquals(0, d.revisionIndex());
            assertEquals(DER7_LEN, d.contentsLength());
        }

        String ffPadded = DER7_HEX + "FF".repeat(CONTENTS_LEN - DER7_LEN);
        try (PdfDocument doc = PdfDocument.open(signedPdf("sig-ff-pad.pdf", ffPadded))) {
            SignatureDetails d = doc.signatureDetails(0);
            assertTrue(d.signed());
            assertEquals(SignatureDetails.COVERAGE_PARTIAL, d.coverage(),
                    "0xFF padding after a valid DER object demotes to PARTIAL, not MALFORMED");
            assertEquals(-1, d.revisionIndex(), "PARTIAL carries no sealed revision");
            assertEquals(DER7_LEN, d.contentsLength(),
                    "the parseable DER object must be exposed despite non-zero padding");
            assertEquals(32, doc.signatureDigest(0, 1).length,
                    "the /ByteRange is well-formed, so its digest still computes");
        }
    }
}
