package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.SyntheticPdfFactory;
import stirling.software.jpdfium.exception.PdfPasswordException;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Encryption/permissions API honesty: decoded permission flags, the
 * security-handler revision sentinel, missing-vs-incorrect password messages,
 * and the actual R5/R6 state of each key-length choice. Fixtures are produced
 * by this library's qpdf backend and by PDFBox, and every expected value was
 * probed against the files those tools write (qpdf --show-encryption).
 */
class PdfPermissionsHonestyTest {
    private static final String USER = "userSecret";
    private static final String OWNER = "ownerSecret";

    @TempDir Path directory;

    @BeforeEach
    void requireRealBundle() {
        assumeTrue(NativeRuntime.isFull(), "encryption honesty requires real natives");
        assumeTrue(PdfSecurity.isSupported(), "needs the qpdf encrypt/decrypt backend");
    }

    private byte[] encrypt(int permissions, int keyLength) throws Exception {
        byte[] enc = PdfSecurity.encryptBytes(
                SyntheticPdfFactory.singlePageWithText("permission probe"),
                USER, OWNER, permissions, keyLength);
        assertNotNull(enc, "fixture encryption must succeed");
        return enc;
    }

    @Test
    void unencryptedDocumentReportsRevisionZeroAndNoRestrictions() throws Exception {
        Path plain = directory.resolve("plain.pdf");
        Files.write(plain, SyntheticPdfFactory.singlePageWithText("plain"));

        try (PdfDocument doc = PdfDocument.open(plain)) {
            assertEquals(0, doc.securityHandlerRevision(),
                    "PDFium reports -1 for unencrypted documents; the API normalises it to the documented 0");
            assertFalse(doc.isEncrypted());
            assertEquals(-1L, doc.permissions(), "raw PDFium value for an unencrypted document");
            assertTrue(doc.canPrint());
            assertTrue(doc.canCopy());
            assertTrue(doc.canModify());
            assertTrue(doc.canAnnotate());
            assertTrue(doc.canFillForms());
            assertTrue(doc.canAssemble());
            assertFalse(doc.isOwnerUnlocked());
        }

        try (PdfDocument doc = PdfDocument.open(plain)) {
            DocInfo info = DocInfo.analyze(doc);
            assertFalse(info.isEncrypted());
            assertTrue(info.canPrint());
            assertTrue(info.canCopy());
            assertTrue(info.canModify());
        }
    }

    @Test
    void restrictedUserSessionDecodesCopyPrintEditFlags() throws Exception {
        byte[] enc = encrypt(PdfSecurity.PERM_EXTRACT, 256);

        try (PdfDocument doc = PdfDocument.open(enc, USER)) {
            assertTrue(doc.isEncrypted());
            assertEquals(6, doc.securityHandlerRevision(), "256-bit fixtures are R6");
            assertTrue(doc.canCopy(), "PERM_EXTRACT was granted");
            assertFalse(doc.canPrint(), "no print flag was granted");
            assertFalse(doc.canModify(), "PERM_MODIFY was not granted");
            assertFalse(doc.canAnnotate());
            assertFalse(doc.canFillForms());
            assertFalse(doc.canAssemble());
            assertTrue(doc.canExtractForAccessibility(),
                    "the R6 writer always sets the extract-for-accessibility bit");
            assertFalse(doc.isOwnerUnlocked());
        }

        try (PdfDocument doc = PdfDocument.open(enc, USER)) {
            DocInfo info = DocInfo.analyze(doc);
            assertTrue(info.isEncrypted());
            assertTrue(info.canCopy());
            assertFalse(info.canPrint());
            assertFalse(info.canModify());
        }
    }

    @Test
    void ownerSessionIsUnrestrictedAndUnlockable() throws Exception {
        byte[] enc = encrypt(0, 256);

        try (PdfDocument doc = PdfDocument.open(enc, OWNER)) {
            assertTrue(doc.isOwnerUnlocked(), "opened with the owner password");
            assertTrue(doc.canPrint());
            assertTrue(doc.canCopy());
            assertTrue(doc.canModify());
        }

        try (PdfDocument doc = PdfDocument.open(enc, USER)) {
            assertFalse(doc.canCopy());
            assertFalse(doc.unlockOwnerPermissions("wrong-owner"),
                    "a wrong owner password reports false, not an exception");
            assertFalse(doc.isOwnerUnlocked());
            assertFalse(doc.canCopy(), "failed unlock must not change effective permissions");
            assertTrue(doc.unlockOwnerPermissions(OWNER));
            assertTrue(doc.isOwnerUnlocked());
            assertTrue(doc.canCopy());
            assertTrue(doc.canModify());
            assertTrue(doc.canPrint());
        }
    }

    @Test
    void printLowOnlyCollapsesToFullPrintingInWrittenFiles() throws Exception {
        // Pins the probed behaviour the PERM_* javadoc now states: the qpdf
        // writer knows print=full/none only, so PERM_PRINT_LOW alone yields a
        // /P with the high-resolution bit set as well.
        byte[] enc = encrypt(PdfSecurity.PERM_PRINT_LOW, 256);
        try (PdfDocument doc = PdfDocument.open(enc, USER)) {
            assertTrue(doc.canPrint());
            assertTrue(doc.canPrintHighResolution(),
                    "PRINT_LOW-only requests currently grant high-resolution printing too");
        }
    }

    @Test
    void keyLength128ProducesR5NotAes128() throws Exception {
        try (PdfDocument doc = PdfDocument.open(encrypt(PdfSecurity.PERM_ALL, 128), USER)) {
            assertEquals(5, doc.securityHandlerRevision(),
                    "the 128 branch is the deprecated R5 handler (V5, 256-bit key length)");
        }
        assertThrows(IllegalArgumentException.class,
                () -> PdfSecurity.encryptBytes(new byte[]{1}, USER, OWNER, PdfSecurity.PERM_ALL, 999));
        assertThrows(IllegalArgumentException.class,
                () -> PdfSecurity.encrypt(directory.resolve("in.pdf"), directory.resolve("out.pdf"),
                        USER, OWNER, PdfSecurity.PERM_ALL, 40));
    }

    @Test
    void missingAndIncorrectPasswordMessagesAreDistinct() throws Exception {
        byte[] enc = encrypt(PdfSecurity.PERM_ALL, 256);
        Path encPath = directory.resolve("protected.pdf");
        Files.write(encPath, enc);

        PdfPasswordException missingBytes = assertThrows(PdfPasswordException.class,
                () -> PdfDocument.open(enc));
        assertTrue(missingBytes.getMessage().contains("Password required"), missingBytes.getMessage());
        assertFalse(missingBytes.getMessage().contains("Incorrect password"), missingBytes.getMessage());

        PdfPasswordException missingFile = assertThrows(PdfPasswordException.class,
                () -> PdfDocument.open(encPath));
        assertTrue(missingFile.getMessage().contains("Password required"), missingFile.getMessage());

        PdfPasswordException wrongBytes = assertThrows(PdfPasswordException.class,
                () -> PdfDocument.open(enc, "wrong"));
        assertTrue(wrongBytes.getMessage().contains("Incorrect password"), wrongBytes.getMessage());
        assertTrue(wrongBytes.getMessage().contains("neither the user nor"), wrongBytes.getMessage());
        assertFalse(wrongBytes.getMessage().contains("Password required:"), wrongBytes.getMessage());

        PdfPasswordException wrongFile = assertThrows(PdfPasswordException.class,
                () -> PdfDocument.open(encPath, "wrong"));
        assertTrue(wrongFile.getMessage().contains("Incorrect password"), wrongFile.getMessage());
        assertTrue(wrongFile.getMessage().contains("neither the user nor"), wrongFile.getMessage());
    }

    @Test
    void decryptAndCopyReportWrongPasswordAsPasswordFailure() throws Exception {
        byte[] enc = encrypt(PdfSecurity.PERM_ALL, 256);
        Path encPath = directory.resolve("protected.pdf");
        Files.write(encPath, enc);
        Path plain = directory.resolve("plain.pdf");
        Files.write(plain, SyntheticPdfFactory.singlePageWithText("plain"));

        PdfPasswordException decryptWrong = assertThrows(PdfPasswordException.class,
                () -> PdfSecurity.decrypt(encPath, directory.resolve("dec.pdf"), "wrong"));
        assertTrue(decryptWrong.getMessage().contains("Incorrect password"), decryptWrong.getMessage());
        assertTrue(decryptWrong.getMessage().contains("neither the user nor"), decryptWrong.getMessage());

        assertThrows(PdfPasswordException.class,
                () -> PdfSecurity.copyEncryption(plain, directory.resolve("copy.pdf"), encPath, "wrong"));

        // Either credential still decrypts, owner included.
        Path dec = directory.resolve("dec-owner.pdf");
        PdfSecurity.decrypt(encPath, dec, OWNER);
        try (PdfDocument doc = PdfDocument.open(dec)) {
            assertFalse(doc.isEncrypted());
            assertEquals(0, doc.securityHandlerRevision());
        }
    }

    @Test
    void pdfBoxRestrictedFileDecodesTheSameWay() throws Exception {
        Path pdfbox = directory.resolve("pdfbox.pdf");
        try (var doc = new org.apache.pdfbox.pdmodel.PDDocument()) {
            doc.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            var perms = new org.apache.pdfbox.pdmodel.encryption.AccessPermission();
            perms.setCanExtractContent(false);
            perms.setCanModify(false);
            var policy = new org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy(
                    OWNER, USER, perms);
            policy.setEncryptionKeyLength(256);
            policy.setPreferAES(true);
            doc.protect(policy);
            doc.save(pdfbox.toFile());
        }

        try (PdfDocument doc = PdfDocument.open(pdfbox, USER)) {
            assertEquals(6, doc.securityHandlerRevision());
            assertFalse(doc.canCopy());
            assertFalse(doc.canModify());
            assertTrue(doc.canPrint(), "PDFBox leaves printing granted by default here");
        }
        try (PdfDocument doc = PdfDocument.open(pdfbox, OWNER)) {
            assertTrue(doc.canCopy(), "owner session is unrestricted");
            assertTrue(doc.isOwnerUnlocked());
        }
    }
}
