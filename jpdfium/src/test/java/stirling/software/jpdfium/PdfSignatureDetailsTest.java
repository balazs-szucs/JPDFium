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

    // Syntheses: hand-written PDFs (fixed-width /ByteRange placeholder so
    // the correct whole-file range is stable across the two assembly passes).
    // 9-sentinel placeholder: distinct from the all-zero degenerate range under test.
    private static final String PH_BR = "[9999999999 9999999999 9999999999 9999999999]";
    // SEQUENCE { INTEGER 1, NULL } padded with zero bytes to 64, as a signer
    // placeholder would carry (real contents are DER plus zero padding).
    private static final String DER64 =
            HexFormat.of().formatHex(new byte[] {0x30, 0x05, 0x02, 0x01, 0x01, 0x05, 0x00, 0, 0, 0})
                    + "00".repeat(54);

    private Path signedPdf(String name, String sigBody) throws Exception {
        String[] objs = {
            "<< /Type/Catalog /Pages 2 0 R /AcroForm 5 0 R >>",
            "<< /Type/Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type/Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources <<>> /Annots [4 0 R] >>",
            "<< /Type/Annot /Subtype/Widget /FT/Sig /T(Signature1) /V 6 0 R /Rect [0 0 10 10] /F 4 >>",
            "<< /Fields [4 0 R] /SigFlags 3 >>",
            sigBody,
            "<< /Title(FD49) >>",
        };
        byte[] data = assemble(objs, PH_BR);
        int lt = indexOf(data, "/Contents<".getBytes(StandardCharsets.ISO_8859_1));
        if (lt >= 0 && sigBody.contains(PH_BR)) {
            lt += "/Contents".length();
            int gt = indexOf(data, ">".getBytes(StandardCharsets.ISO_8859_1), lt);
            String br = "[%010d %010d %010d %010d]".formatted(0L, (long) lt, (long) gt + 1,
                    (long) (data.length - gt - 1));
            data = assemble(objs, br);
        }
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

    private String sigBody(String byteRangeSlot) {
        return "<< /Type/Sig /Filter/Adobe.PPKLite /SubFilter/adbe.pkcs7.detached"
                + " /ByteRange" + byteRangeSlot + " /Contents<" + DER64 + ">"
                + " /M(D:20260101000000Z)>>";
    }

    @Test
    void wholeRevisionByteRangeStillDigests() throws Exception {
        try (PdfDocument doc = PdfDocument.open(signedPdf("valid.pdf", sigBody(PH_BR)))) {
            SignatureDetails d = doc.signatureDetails(0);
            assertTrue(d.signed());
            assertTrue(d.coversWholeRevision());
            assertEquals(32, doc.signatureDigest(0, 1).length);
        }
    }

    @Test
    void degenerateZeroByteRangeIsReportedButNotDigested() throws Exception {
        String sig = sigBody("[0000000000 0000000000 0000000000 0000000000]");
        try (PdfDocument doc = PdfDocument.open(signedPdf("zero.pdf", sig))) {
            SignatureDetails d = doc.signatureDetails(0);
            assertTrue(d.signed());
            assertFalse(d.coversWholeRevision(),
                    "an all-zero /ByteRange cannot cover a whole revision");
            assertThrows(JPDFiumException.class, () -> doc.signatureDigest(0, 1),
                    "a degenerate /ByteRange must not produce a digest of nothing");
        }
    }

    @Test
    void emptyHoleByteRangeIsNotDigested() throws Exception {
        // Second pass in signedPdf only fires for PH_BR, so build the empty-hole
        // range by measuring a placeholder assembly first.
        Path placeholder = signedPdf("empty-hole.pdf", sigBody(PH_BR));
        byte[] data = Files.readAllBytes(placeholder);
        int lt = indexOf(data, "/Contents<".getBytes(StandardCharsets.ISO_8859_1)) + "/Contents".length();
        String emptyHole = "[%010d %010d %010d %010d]".formatted(0L, (long) lt, (long) lt,
                (long) (data.length - lt));
        try (PdfDocument doc = PdfDocument.open(signedPdf("empty-hole.pdf", sigBody(emptyHole)))) {
            SignatureDetails d = doc.signatureDetails(0);
            assertFalse(d.coversWholeRevision());
            assertThrows(JPDFiumException.class, () -> doc.signatureDigest(0, 1),
                    "an empty /Contents hole must not produce a digest");
        }
    }
}
