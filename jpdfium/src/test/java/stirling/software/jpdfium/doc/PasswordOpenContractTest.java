package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.SyntheticPdfFactory;
import stirling.software.jpdfium.TestResources;
import stirling.software.jpdfium.exception.PdfPasswordException;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Empty-user (owner-only) and owner-password opens across the qpdf-written AES revisions.
 * Permissions semantics pinned here are PDFium's effective-permissions model: a user/empty
 * open reports the raw {@code /P} word, an owner open reports every permission bit granted
 * ({@code -4}: all bits set except the two reserved low bits), and an unencrypted document
 * reports {@code -1}. Repair must never turn a password-protected input into an unencrypted
 * output unless the input opens with no password at all.
 */
class PasswordOpenContractTest {

    private static byte[] encrypted(byte[] pdf, String user, int keyLength) {
        byte[] out = PdfSecurity.encryptBytes(pdf, user, "ownerpw", 0, keyLength);
        assertNotNull(out, "qpdf encryptBytes must succeed on real natives");
        return out;
    }

    private static String text(PdfDocument doc) throws Exception {
        try (PdfPage page = doc.page(0)) {
            return page.extractText();
        }
    }

    @Test
    void emptyUserOpensPlainAndOwnerOpenReportsEffectivePermissions() throws Exception {
        assumeTrue(PdfSecurity.isSupported() && NativeRuntime.isFull(),
                "requires real PDFium native library with qpdf security support");
        byte[] pdf = SyntheticPdfFactory.singlePageWithText("FD34 potato");

        byte[] ownerOnly = encrypted(pdf, "", 256);
        try (PdfDocument doc = PdfDocument.open(ownerOnly)) {
            assertEquals(6, doc.securityHandlerRevision());
            assertFalse(PdfEncryption.isOwnerUnlocked(doc.rawHandleForRead()));
            assertTrue(text(doc).contains("FD34 potato"), text(doc));
            long rawPermissions = doc.permissions();
            // Raw /P with every permission denied: never the owner-effective -4.
            assertTrue(rawPermissions != -4, "empty-user open must report raw /P, got " + rawPermissions);
            try (PdfDocument owner = PdfDocument.open(ownerOnly, "ownerpw")) {
                assertEquals(-4, owner.permissions(),
                        "owner open must report effective (all-granted) permissions");
                assertTrue(PdfEncryption.isOwnerUnlocked(owner.rawHandleForRead()));
            }
            // The same /P word surfaces for a user-password open of the same settings.
            byte[] userLocked = encrypted(pdf, "userpw", 256);
            try (PdfDocument user = PdfDocument.open(userLocked, "userpw")) {
                assertEquals(rawPermissions, user.permissions());
                assertFalse(PdfEncryption.isOwnerUnlocked(user.rawHandleForRead()));
            }
        }
    }

    @Test
    void missingAndWrongPasswordsRefuseTypedOnAes128AndAes256() throws Exception {
        assumeTrue(PdfSecurity.isSupported() && NativeRuntime.isFull(),
                "requires real PDFium native library with qpdf security support");
        byte[] pdf = SyntheticPdfFactory.singlePageWithText("FD34 potato");
        for (int keyLength : new int[] {128, 256}) {
            byte[] locked = encrypted(pdf, "userpw", keyLength);
            assertThrows(PdfPasswordException.class, () -> PdfDocument.open(locked).close(),
                    "keyLength=" + keyLength);
            assertThrows(PdfPasswordException.class, () -> PdfDocument.open(locked, "").close(),
                    "keyLength=" + keyLength);
            assertThrows(PdfPasswordException.class, () -> PdfDocument.open(locked, "wrongpw").close(),
                    "keyLength=" + keyLength);
            try (PdfDocument doc = PdfDocument.open(locked, "userpw")) {
                // Native applyEncryption maps 256 -> R6 and every other value -> R5
                // (still AES-256); AES-128/R4 is not produced by this entry point.
                assertEquals(keyLength == 256 ? 6 : 5, doc.securityHandlerRevision(),
                        "keyLength=" + keyLength);
            }
            try (PdfDocument doc = PdfDocument.open(locked, "ownerpw")) {
                assertTrue(PdfEncryption.isOwnerUnlocked(doc.rawHandleForRead()));
            }
        }
        try (PdfDocument plain = PdfDocument.open(pdf)) {
            assertEquals(-1, plain.permissions(), "unencrypted permissions sentinel");
            assertEquals(-1, plain.securityHandlerRevision(), "unencrypted revision sentinel");
        }
    }

    @Test
    void repairNeverStripsProtectionTheInputDidNotPubliclyOpenWith() throws Exception {
        assumeTrue(PdfSecurity.isSupported() && NativeRuntime.isFull(),
                "requires real PDFium native library with qpdf security support");
        // Classic-trailer file truncated right after the /Encrypt key (see the README in
        // pdfs/security): reconstruction loses the reference, so repair stages would
        // otherwise present ciphertext streams as an unencrypted document.
        byte[] truncated = TestResources.read(PasswordOpenContractTest.class,
                "/pdfs/security/fd34-r6-userpw-trunctrailer.pdf");
        RepairResult stripped = PdfRepair.builder().input(truncated).all().build().execute();
        assertFalse(stripped.isUsable(),
                "repair must not present a password-stripped reconstruction as usable: " + stripped.status());

        // Repair of an intact protected file may stay usable only while it keeps the protection.
        byte[] pdf = SyntheticPdfFactory.singlePageWithText("FD34 potato");
        byte[] locked = encrypted(pdf, "userpw", 256);
        RepairResult intact = PdfRepair.builder().input(locked).all().build().execute();
        if (intact.isUsable()) {
            String repaired = new String(intact.repairedPdf(), StandardCharsets.ISO_8859_1);
            assertTrue(repaired.contains("/Encrypt"),
                    "usable repair of a protected input must retain its encryption dictionary");
        }
    }
}
