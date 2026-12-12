package stirling.software.jpdfium.doc;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.util.DateConverter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.exception.JPDFiumException;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Calendar;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Signature-guard contract: byte-level detection of signature material and
 * refusal of whole-file rewrites that would silently invalidate a signature.
 * The synthetic signed bytes carry a placeholder /Contents; they are
 * structurally honest (real /ByteRange array, /Perms /DocMDP, /DSS) without
 * pretending to be a cryptographically valid PKCS#7.
 */
class PdfSignatureGuardTest {

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            out.writeBytes(p);
        }
        return out.toByteArray();
    }

    /** Minimal structurally-real signed-bytes stand-in (placeholder /Contents). */
    private static byte[] signedBytes() {
        return ascii("%PDF-1.7\n"
                + "1 0 obj<</Type/Catalog/Perms<</DocMDP 5 0 R>>/DSS<</Type/DSS>>"
                + "/AcroForm<</SigFlags 3/Fields[2 0 R]>>>>endobj\n"
                + "2 0 obj<</FT/Sig/T(Signature1)/V 3 0 R/Rect[0 0 0 0]>>endobj\n"
                + "3 0 obj<</Type/Sig/Filter/Adobe.PPKLite/SubFilter/adbe.pkcs7.detached"
                + "/ByteRange[0 0000000100 0000000200 0000000100]/Contents<0000>"
                + "/Reference[5 0 R]>>endobj\n"
                + "5 0 obj<</Type/SigRef/TransformMethod/DocMDP"
                + "/TransformParams<</Type/TransformParams/P 1/V/1.2>>>>endobj\n"
                + "trailer<</Root 1 0 R>>\n%%EOF\n");
    }

    @Test
    void emptyAndNullHaveNoSignatureMaterial() {
        assertEquals(PdfSignatureGuard.Presence.NONE, PdfSignatureGuard.inspect((byte[]) null));
        assertEquals(PdfSignatureGuard.Presence.NONE, PdfSignatureGuard.inspect(new byte[0]));
        assertEquals(PdfSignatureGuard.Presence.NONE,
                PdfSignatureGuard.inspect(ascii("%PDF-1.7\nplain document, no signatures\n")));
    }

    @Test
    void byteRangeArrayMarksSigned() {
        assertTrue(PdfSignatureGuard.inspect(ascii("/ByteRange[0 10 20 10]")).signed());
        assertTrue(PdfSignatureGuard.inspect(ascii("/ByteRange [\n0 10\n20 10 ]")).signed());
        assertFalse(PdfSignatureGuard.inspect(ascii("/ByteRange[0 10 20]")).signed(),
                "three integers are not a signature /ByteRange");
        assertFalse(PdfSignatureGuard.inspect(ascii("/ByteRange 4 0 R")).signed(),
                "an indirect /ByteRange is not a direct signature array");
        assertFalse(PdfSignatureGuard.inspect(ascii("/ByteRange[0 10 20 9999999999]")).signed(),
                "an overflowing integer is malformed, not a signature");
    }

    @Test
    void typeSigAndDocTimeStampMarkSigned() {
        assertTrue(PdfSignatureGuard.inspect(ascii("<</Type/Sig>>")).signed());
        assertTrue(PdfSignatureGuard.inspect(ascii("<</Type /Sig>>")).signed());
        assertTrue(PdfSignatureGuard.inspect(ascii("<</Type/DocTimeStamp>>")).signed());
        assertFalse(PdfSignatureGuard.inspect(ascii("/DocTimeStampFoo")).signed());
        assertFalse(PdfSignatureGuard.inspect(ascii("<</Type/Signet>>")).signed());
    }

    @Test
    void dssAndDocMdpAreNameTokens() {
        PdfSignatureGuard.Presence dss =
                PdfSignatureGuard.inspect(ascii("<</DSS 6 0 R>>"));
        assertTrue(dss.hasDss());
        assertFalse(dss.signed(), "/DSS alone is LTV data, not a signature");
        assertFalse(PdfSignatureGuard.inspect(ascii("/DSSFoo")).hasDss());
        assertFalse(PdfSignatureGuard.inspect(ascii("/DS")).hasDss());

        PdfSignatureGuard.Presence mdp =
                PdfSignatureGuard.inspect(ascii("<</Perms<</DocMDP 5 0 R>>>>"));
        assertTrue(mdp.hasDocMdp());
        assertFalse(PdfSignatureGuard.inspect(ascii("/DocMDPx")).hasDocMdp());
    }

    @Test
    void fullSignedStandInReportsEverything() {
        PdfSignatureGuard.Presence p = PdfSignatureGuard.inspect(signedBytes());
        assertTrue(p.signed());
        assertTrue(p.hasDss());
        assertTrue(p.hasDocMdp());
        assertTrue(p.any());
    }

    @Test
    void pathScanFindsMarkerStraddlingChunkBoundary(@TempDir Path dir) throws Exception {
        // Place /ByteRange so the token starts 5 bytes before a chunk boundary:
        // only the tail-overlap window can see the whole array.
        int markerAt = PdfSignatureGuard.PATH_CHUNK - 5;
        byte[] head = concat(ascii("%PDF-1.7\n%"), new byte[0]);
        byte[] pad = new byte[markerAt - head.length];
        java.util.Arrays.fill(pad, (byte) 'a');
        byte[] tail = ascii("\n/ByteRange[0 10 20 10]/Contents<00>\n%%EOF\n");
        Path file = dir.resolve("straddle.pdf");
        Files.write(file, concat(head, pad, tail));
        assertTrue(PdfSignatureGuard.inspect(file).signed(),
                "streaming scan must catch a /ByteRange straddling the chunk boundary");
    }

    @Test
    void requireUnsignedRefusesSignedBytesWithReason() {
        JPDFiumException e = assertThrows(JPDFiumException.class,
                () -> PdfSignatureGuard.requireUnsigned(signedBytes(), "metadata update"));
        assertTrue(e.getMessage().contains("metadata update"), e.getMessage());
        assertTrue(e.getMessage().contains("signature"), e.getMessage());
        assertTrue(e.getMessage().contains("DocMDP"), e.getMessage());
        assertTrue(e.getMessage().contains("DSS"), e.getMessage());
        // Unsigned bytes pass.
        PdfSignatureGuard.requireUnsigned(ascii("%PDF-1.7\nunsigned\n"), "metadata update");
    }

    /** Native availability probes can fail with an initializer Error, not false. */
    private static boolean supported(java.util.function.BooleanSupplier probe) {
        try {
            return probe.getAsBoolean();
        } catch (Throwable t) {
            return false;
        }
    }

    @Test
    void metadataEditorAndSanitizerRefuseSignedInput() {
        byte[] signed = signedBytes();
        assertThrows(JPDFiumException.class,
                () -> PdfMetadataEditor.update(signed, Map.of(PdfMetadataEditor.TITLE, "x")));
        assertThrows(JPDFiumException.class,
                () -> PdfSanitizer.sanitize(signed, PdfSanitizer.METADATA));
        // ACROFORM is the deliberate form-drop: the guard must not fire there.
        if (supported(PdfSanitizer::isSupported)) {
            try {
                PdfSanitizer.sanitize(signed, PdfSanitizer.ACROFORM);
            } catch (JPDFiumException e) {
                assertFalse(e.getMessage().contains("invalidate"),
                        "ACROFORM bypass must not be the signature guard: " + e.getMessage());
            }
        }
    }

    /** Metadata torture document: odd dates, unicode title, full /Info set. */
    private static byte[] torturePdf() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage());
            var info = doc.getDocumentInformation();
            info.setTitle("Torture \u00e9\u00e8 \u4e2d\u6587");
            info.setAuthor("A U Thor");
            info.setSubject("Subject line");
            info.setKeywords("alpha; beta");
            info.setCreator("TortureGen");
            info.setProducer("TortureGen 1.0");
            COSDictionary cos = info.getCOSObject();
            cos.setItem(COSName.CREATION_DATE, new COSString("D:19990102030405+05'30'"));
            cos.setItem(COSName.MOD_DATE, new COSString("D:20200102030405Z"));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    @Test
    void metadataEditOnUnsignedTortureKeepsOtherInfo(@TempDir Path dir) throws Exception {
        assumeTrue(supported(PdfMetadataEditor::isSupported),
                "metadata torture survival needs the qpdf native backend");
        byte[] input = torturePdf();
        assertFalse(PdfSignatureGuard.inspect(input).signed());

        byte[] output = PdfMetadataEditor.update(input, Map.of(PdfMetadataEditor.TITLE, "New Title"));
        assertNotNull(output);

        String synthOut = System.getProperty("ghfeat.synthOut");
        if (synthOut != null && !synthOut.isBlank()) {
            Files.write(Path.of(synthOut), output);
        }

        try (PDDocument doc = Loader.loadPDF(output)) {
            var info = doc.getDocumentInformation();
            assertEquals("New Title", info.getTitle());
            assertEquals("A U Thor", info.getAuthor());
            assertEquals("Subject line", info.getSubject());
            assertEquals("alpha; beta", info.getKeywords());
            Calendar created = info.getCreationDate();
            assertNotNull(created, "CreationDate must survive a Title-only edit");
            // 1999-01-02 03:04:05 at +05:30 == 1999-01-01 21:34:05 UTC
            assertEquals(DateConverter.toCalendar("D:19990102030405+05'30'").getTimeInMillis(),
                    created.getTimeInMillis(), "CreationDate instant mangled by metadata edit");
            Calendar modified = info.getModificationDate();
            assertNotNull(modified, "ModDate must survive a Title-only edit");
            assertEquals(DateConverter.toCalendar("D:20200102030405Z").getTimeInMillis(),
                    modified.getTimeInMillis(), "ModDate instant mangled by metadata edit");
        }

        // File-to-file path is guarded too.
        Path in = dir.resolve("signed.pdf");
        Files.write(in, signedBytes());
        assertThrows(JPDFiumException.class,
                () -> PdfMetadataEditor.update(in, dir.resolve("out.pdf"),
                        Map.of(PdfMetadataEditor.TITLE, "x")));
    }
}
