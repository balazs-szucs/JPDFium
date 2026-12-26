package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.util.Calendar;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.ExternalSigningSupport;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.SignatureOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import stirling.software.jpdfium.PdfDocument;

@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfSignaturesContentsTest {

    @Test
    void returnsExactContentsBelowAndAboveScratchSize() throws Exception {
        byte[] smallSig = patternBytes(512, 0x31);
        byte[] largeSig = patternBytes(1536, 0x5A);
        byte[] pdf = buildSignedPdf(largeSig);
        byte[] smallPdf = buildSignedPdf(smallSig);

        try (PdfDocument docSmall = PdfDocument.open(smallPdf);
                PdfDocument docLarge = PdfDocument.open(pdf)) {
            assertEquals(1, PdfSignatures.count(docSmall.rawHandle()));
            assertEquals(1, PdfSignatures.count(docLarge.rawHandle()));

            // Read large first to populate any reused scratch, then read small.
            byte[] largeActual = PdfSignatures.get(docLarge.rawHandle(), 0).contents();
            byte[] smallActual = PdfSignatures.get(docSmall.rawHandle(), 0).contents();
            assertArrayEquals(largeSig, largeActual);
            assertArrayEquals(smallSig, smallActual);
        }
    }

    private static byte[] patternBytes(int length, int seed) {
        byte[] out = new byte[length];
        for (int i = 0; i < length; i++) {
            out[i] = (byte) ((seed + i * 7) & 0xFF);
        }
        return out;
    }

    private static byte[] buildSignedPdf(byte[] signatureBytes) throws Exception {
        byte[] basePdf;
        try (PDDocument empty = new PDDocument();
                ByteArrayOutputStream baseOut = new ByteArrayOutputStream()) {
            empty.addPage(new PDPage());
            empty.save(baseOut);
            basePdf = baseOut.toByteArray();
        }
        try (PDDocument doc = Loader.loadPDF(basePdf);
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDSignature sig = new PDSignature();
            sig.setFilter(PDSignature.FILTER_ADOBE_PPKLITE);
            sig.setSubFilter(PDSignature.SUBFILTER_ADBE_PKCS7_DETACHED);
            sig.setName("Test Signer");
            sig.setSignDate(Calendar.getInstance());
            try (SignatureOptions options = new SignatureOptions()) {
                options.setPreferredSignatureSize(signatureBytes.length);
                doc.addSignature(sig, options);
                ExternalSigningSupport external = doc.saveIncrementalForExternalSigning(out);
                external.getContent().readAllBytes();
                external.setSignature(signatureBytes);
            }
            return out.toByteArray();
        }
    }
}
