package stirling.software.jpdfium.doc;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.SyntheticPdfFactory;
import stirling.software.jpdfium.exception.PdfPasswordException;
import stirling.software.jpdfium.panama.EmbedPdfDocumentBindings;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Password open/deny matrix and permission-flag truth table */
class PasswordPermissionsTest {

    private static final String USER = "synth-user-pw";
    private static final String OWNER = "synth-owner-pw";
    private static final String WRONG = "wrong-synth-pw";

    private static void assumeRealNatives() {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium/qpdf natives (integrationTest)");
    }

    private static AccessPermission distinctPermissions() {
        AccessPermission perms = new AccessPermission();
        perms.setCanPrint(true);
        perms.setCanPrintFaithful(false);
        perms.setCanModify(false);
        perms.setCanExtractContent(false);
        perms.setCanModifyAnnotations(true);
        perms.setCanFillInForm(false);
        perms.setCanExtractForAccessibility(true);
        perms.setCanAssembleDocument(false);
        return perms;
    }

    private static byte[] protectedPdf(String userPassword, String ownerPassword, int keyLength,
                                       AccessPermission perms) throws IOException {
        try (PDDocument doc = new PDDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(72, 700);
                content.showText("OpenEnchiridion potato");
                content.endText();
            }
            doc.addPage(page);
            StandardProtectionPolicy policy =
                    new StandardProtectionPolicy(ownerPassword, userPassword, perms);
            policy.setEncryptionKeyLength(keyLength);
            policy.setPreferAES(true);
            doc.protect(policy);
            doc.save(out);
            return out.toByteArray();
        }
    }

    @Test
    void ownerOnlyEmptyUserPasswordOpensTransparently() throws IOException {
        assumeRealNatives();
        for (int keyLength : new int[]{128, 256}) {
            byte[] pdf = protectedPdf("", OWNER, keyLength, distinctPermissions());
            try (PdfDocument doc = PdfDocument.open(pdf)) {
                assertEquals(1, doc.pageCount(), "keyLength=" + keyLength);
                assertTrue(doc.securityHandlerRevision() > 0);
            }
            try (PdfDocument doc = PdfDocument.open(pdf, "")) {
                assertEquals(1, doc.pageCount());
                long perms = doc.permissions();
                assertTrue((perms & PdfSecurity.PERM_PRINT_LOW) != 0, "print granted");
                assertEquals(0, perms & PdfSecurity.PERM_PRINT_HIGH, "faithful print denied");
                assertEquals(0, perms & PdfSecurity.PERM_EXTRACT, "extract denied");
            }
            assertThrows(PdfPasswordException.class, () -> PdfDocument.open(pdf, USER));
            try (PdfDocument doc = PdfDocument.open(pdf, OWNER)) {
                assertEquals(PdfSecurity.PERM_ALL, doc.permissions() & PdfSecurity.PERM_ALL);
            }
        }
    }

    @Test
    void userAndOwnerPasswordsOpenWrongOnesAreTypedDenials() throws IOException {
        assumeRealNatives();
        byte[] pdf = protectedPdf(USER, OWNER, 128, distinctPermissions());
        try (PdfDocument doc = PdfDocument.open(pdf, USER)) {
            assertEquals(1, doc.pageCount());
        }
        try (PdfDocument doc = PdfDocument.open(pdf, OWNER)) {
            assertEquals(1, doc.pageCount());
        }
        assertThrows(PdfPasswordException.class, () -> PdfDocument.open(pdf));
        assertThrows(PdfPasswordException.class, () -> PdfDocument.open(pdf, ""));
        assertThrows(PdfPasswordException.class, () -> PdfDocument.open(pdf, WRONG));
        try (PdfDocument doc = PdfDocument.open(pdf, USER)) {
            assertTrue(doc.securityHandlerRevision() > 0);
        }
    }

    @Test
    void permissionFlagsMatchStoredTruthPerFlag() throws IOException {
        assumeRealNatives();
        byte[] pdf = protectedPdf(USER, OWNER, 128, distinctPermissions());
        try (PdfDocument doc = PdfDocument.open(pdf, USER)) {
            long perms = doc.permissions();
            assertTrue((perms & PdfSecurity.PERM_PRINT_LOW) != 0, "print");
            assertEquals(0, perms & PdfSecurity.PERM_PRINT_HIGH, "print faithful");
            assertEquals(0, perms & PdfSecurity.PERM_MODIFY, "modify");
            assertEquals(0, perms & PdfSecurity.PERM_EXTRACT, "copy/extract");
            assertTrue((perms & PdfSecurity.PERM_ANNOTATE) != 0, "annotate");
            assertEquals(0, perms & PdfSecurity.PERM_FILL_FORMS, "fill forms");
            assertTrue((perms & PdfSecurity.PERM_ACCESSIBILITY) != 0, "accessibility extract");
            assertEquals(0, perms & PdfSecurity.PERM_ASSEMBLE, "assemble");
        }
        try (PdfDocument doc = PdfDocument.open(pdf, OWNER)) {
            assertEquals(PdfSecurity.PERM_ALL, doc.permissions() & PdfSecurity.PERM_ALL,
                    "owner open reports effective all-granted permissions");
        }
        try (PdfDocument doc = PdfDocument.open(SyntheticPdfFactory.singlePageWithText("plain"))) {
            assertEquals(-1L, doc.permissions(), "unencrypted reports all bits (-1)");
            assertEquals(0, doc.securityHandlerRevision(), "unencrypted revision normalized to 0");
            assertEquals(0, PdfEncryption.securityRevision(doc.rawHandle()));
        }
    }

    @Test
    void saveSideEncryptionReopensWithRightAndWrongPasswords(@TempDir Path tmp) throws Exception {
        assumeRealNatives();
        assumeTrue(PdfSecurity.isSupported(), "needs qpdf encrypt/decrypt");
        Path plain = tmp.resolve("plain.pdf");
        Files.write(plain, SyntheticPdfFactory.singlePageWithText("save-side"));

        Path enc128 = tmp.resolve("enc128.pdf");
        PdfSecurity.encrypt(plain, enc128, USER, OWNER,
                PdfSecurity.PERM_ALL & ~PdfSecurity.PERM_EXTRACT, 128);
        try (PdfDocument doc = PdfDocument.open(enc128, USER)) {
            assertEquals(4, doc.securityHandlerRevision(), "128-bit encrypt must produce R4");
            assertEquals(0, doc.permissions() & PdfSecurity.PERM_EXTRACT);
        }
        assertThrows(PdfPasswordException.class, () -> PdfDocument.open(enc128, WRONG));
        assertThrows(PdfPasswordException.class, () -> PdfDocument.open(enc128));

        Path enc256 = tmp.resolve("enc256.pdf");
        PdfSecurity.encrypt(plain, enc256, USER, OWNER, PdfSecurity.PERM_ALL, 256);
        try (PdfDocument doc = PdfDocument.open(enc256, OWNER)) {
            assertEquals(6, doc.securityHandlerRevision(), "256-bit encrypt must produce R6");
        }

        Path nativeEnc = tmp.resolve("native-enc.pdf");
        try (PdfDocument doc = PdfDocument.open(plain)) {
            PdfEncryption.setEncryption(doc.rawHandle(), USER, OWNER,
                    EmbedPdfDocumentBindings.EPDF_PERM_PRINT
                            | EmbedPdfDocumentBindings.EPDF_PERM_COPY);
            doc.save(nativeEnc);
        }
        try (PdfDocument doc = PdfDocument.open(nativeEnc, USER)) {
            assertEquals(6, doc.securityHandlerRevision());
            assertTrue((doc.permissions() & PdfSecurity.PERM_EXTRACT) != 0);
            assertEquals(0, doc.permissions() & PdfSecurity.PERM_MODIFY);
        }
        assertThrows(PdfPasswordException.class, () -> PdfDocument.open(nativeEnc, WRONG));

        Path nativeOwnerOnly = tmp.resolve("native-owner-only.pdf");
        try (PdfDocument doc = PdfDocument.open(plain)) {
            PdfEncryption.setEncryption(doc.rawHandle(), "", OWNER,
                    EmbedPdfDocumentBindings.EPDF_PERM_PRINT);
            doc.save(nativeOwnerOnly);
        }
        try (PdfDocument doc = PdfDocument.open(nativeOwnerOnly)) {
            assertEquals(6, doc.securityHandlerRevision());
        }
    }

    @Test
    void decryptWrongPasswordIsTypedNotGeneric(@TempDir Path tmp) throws Exception {
        assumeRealNatives();
        assumeTrue(PdfSecurity.isSupported(), "needs qpdf encrypt/decrypt");
        Path plain = tmp.resolve("plain.pdf");
        Files.write(plain, SyntheticPdfFactory.singlePageWithText("decrypt-side"));
        Path enc = tmp.resolve("enc.pdf");
        PdfSecurity.encrypt(plain, enc, USER, OWNER, PdfSecurity.PERM_ALL, 256);

        Path out = tmp.resolve("dec-wrong.pdf");
        assertThrows(PdfPasswordException.class,
                () -> PdfSecurity.decrypt(enc, out, WRONG),
                "wrong decrypt password must surface as PdfPasswordException");
        assertFalse(Files.exists(out), "failed decrypt must not publish output");

        Path dec = tmp.resolve("dec.pdf");
        PdfSecurity.decrypt(enc, dec, OWNER);
        try (PdfDocument doc = PdfDocument.open(dec)) {
            assertEquals(0, doc.securityHandlerRevision());
            assertTrue(doc.pageCount() > 0);
        }
        assertNull(PdfSecurity.decryptBytes(Files.readAllBytes(enc), WRONG));
    }

    @Test
    void pubSecIsRefusedCleanlyForEveryPassword() throws IOException {
        assumeRealNatives();
        byte[] pubsec = purePubSecPdf();
        assertThrows(PdfPasswordException.class, () -> PdfDocument.open(pubsec));
        assertThrows(PdfPasswordException.class, () -> PdfDocument.open(pubsec, ""));
        assertThrows(PdfPasswordException.class, () -> PdfDocument.open(pubsec, USER));
        assertThrows(PdfPasswordException.class, () -> PdfDocument.open(pubsec, OWNER));
    }

    private static byte[] purePubSecPdf() {
        String base =
                "%PDF-1.3\n"
                        + "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n"
                        + "2 0 obj\n<< /Type /Pages /Count 1 /Kids [3 0 R] >>\nendobj\n"
                        + "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>\nendobj\n";
        StringBuilder xref = new StringBuilder("xref\n0 4\n0000000000 65535 f \n");
        int[] offsets = {9, 58, 115};
        offsets[0] = base.indexOf("1 0 obj");
        offsets[1] = base.indexOf("2 0 obj");
        offsets[2] = base.indexOf("3 0 obj");
        for (int off : offsets) {
            xref.append(String.format("%010d 00000 n %n", off));
        }
        String trailer = "trailer\n<< /Size 4 /Root 1 0 R "
                + "/ID [<00112233445566778899aabbccddeeff><00112233445566778899aabbccddeeff>] >>\n";
        int xrefPos = base.length();
        String full = base + xref + trailer + "startxref\n" + xrefPos + "\n%%EOF\n";
        byte[] baseBytes = full.getBytes(StandardCharsets.US_ASCII);

        StringBuilder garbageO = new StringBuilder();
        StringBuilder garbageU = new StringBuilder();
        for (int i = 0; i < 32; i++) {
            garbageO.append(String.format("%02x", i));
            garbageU.append(String.format("%02x", i + 32));
        }
        String recipients = "synthetic-pkcs7-recipient-bytes";
        StringBuilder recipientHex = new StringBuilder();
        for (byte b : recipients.getBytes(StandardCharsets.US_ASCII)) {
            recipientHex.append(String.format("%02x", b));
        }
        String obj99 = "99 0 obj\n"
                + "<< /Filter /Standard /SubFilter /PubSecV1 /V 4 /R 4 /Length 128 /P -3904 "
                + "/O <" + garbageO + "> /U <" + garbageU + "> "
                + "/CF << /StdCF << /CFM /AESV2 /AuthEvent /DocOpen /Length 16 >> >> "
                + "/StmF /StdCF /StrF /StdCF /Recipients [<" + recipientHex + ">] >>\n"
                + "endobj\n";
        long objOffset = baseBytes.length;
        long xrefOffset = objOffset + obj99.length();
        String update = obj99
                + "xref\n99 1\n" + String.format("%010d 00000 n %n", objOffset)
                + "trailer\n<< /Size 100 /Root 1 0 R /Encrypt 99 0 R "
                + "/ID [<00112233445566778899aabbccddeeff><00112233445566778899aabbccddeeff>] "
                + "/Prev " + xrefPos + " >>\n"
                + "startxref\n" + xrefOffset + "\n%%EOF\n";
        byte[] updateBytes = update.getBytes(StandardCharsets.US_ASCII);
        byte[] out = new byte[baseBytes.length + updateBytes.length];
        System.arraycopy(baseBytes, 0, out, 0, baseBytes.length);
        System.arraycopy(updateBytes, 0, out, baseBytes.length, updateBytes.length);
        return out;
    }
}
