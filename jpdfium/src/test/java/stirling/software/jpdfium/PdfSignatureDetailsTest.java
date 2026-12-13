package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSString;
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

    /**
     * A one-page PDF whose Sig field carries a fabricated /V dictionary (no
     * usable /ByteRange, a toy DER /Contents): enough for the /M, /SubFilter
     * and /Type readings, which do not depend on coverage.
     */
    private Path signedishPdf(String type, String subFilter, byte[] rawM) throws Exception {
        Path out = tempDir.resolve("signedish-" + subFilter + ".pdf");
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

            PDSignature sig = new PDSignature();
            sig.setFilter(PDSignature.FILTER_ADOBE_PPKLITE);
            sig.setSubFilter(COSName.getPDFName(subFilter));
            sig.getCOSObject().setItem(COSName.TYPE, COSName.getPDFName(type));
            sig.getCOSObject().setItem(COSName.getPDFName("M"), new COSString(rawM));
            sig.setContents(new byte[] {0x30, 0x03, 0x02, 0x01, 0x01});
            field.setValue(sig);

            doc.save(out.toFile());
        }
        return out;
    }

    @Test
    void cadesSigningTimeIsReadableAndParsesInBothApis() throws Exception {
        Path pdf = signedishPdf("Sig", "ETSI.CAdES.detached",
                "D:20261213120000+01'00'".getBytes(StandardCharsets.US_ASCII));
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            SignatureDetails details = doc.signatureDetails(0);
            assertTrue(details.signed());
            assertFalse(details.isDocumentTimestamp());
            assertEquals("ETSI.CAdES.detached", details.subFilter());
            assertEquals(OffsetDateTime.of(2026, 12, 13, 12, 0, 0, 0, ZoneOffset.ofHours(1)),
                    details.signingTimeOffsetDateTime().orElseThrow());

            var sig = doc.signatures().get(0);
            assertFalse(sig.isDocumentTimestamp());
            assertEquals(details.signingTimeOffsetDateTime(), sig.signingTimeOffsetDateTime());
        }
    }

    @Test
    void rfc3161DocTimeStampIsClassifiedInBothApis() throws Exception {
        Path pdf = signedishPdf("DocTimeStamp", "ETSI.RFC3161",
                "D:20261213120000Z".getBytes(StandardCharsets.US_ASCII));
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            SignatureDetails details = doc.signatureDetails(0);
            assertEquals(SignatureDetails.KIND_DOC_TIMESTAMP, details.kind());
            assertTrue(details.isDocumentTimestamp());
            assertEquals(ZoneOffset.UTC,
                    details.signingTimeOffsetDateTime().orElseThrow().getOffset());

            var sig = doc.signatures().get(0);
            assertEquals("ETSI.RFC3161", sig.subFilter().orElseThrow());
            assertTrue(sig.isDocumentTimestamp());
        }
    }

    @Test
    void utf16BeSigningTimeIsDecodedNotMojibake() throws Exception {
        String text = "D:20261213120000+01'00'";
        byte[] rawM = new byte[2 + text.length() * 2];
        rawM[0] = (byte) 0xFE;
        rawM[1] = (byte) 0xFF;
        for (int i = 0; i < text.length(); i++) {
            rawM[2 + i * 2] = 0;
            rawM[3 + i * 2] = (byte) text.charAt(i);
        }
        Path pdf = signedishPdf("Sig", "ETSI.CAdES.detached", rawM);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertEquals(text, doc.signatureDetails(0).signingTime());

            var sig = doc.signatures().get(0);
            assertEquals(text, sig.signingTime().orElseThrow(),
                    "PDFium returns /M as bytes; a UTF-16BE /M must not come back interleaved with NULs");
            assertEquals(OffsetDateTime.of(2026, 12, 13, 12, 0, 0, 0, ZoneOffset.ofHours(1)),
                    sig.signingTimeOffsetDateTime().orElseThrow());
        }
    }
}
