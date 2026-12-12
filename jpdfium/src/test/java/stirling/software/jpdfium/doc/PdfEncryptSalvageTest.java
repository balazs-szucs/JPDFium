package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.exception.PdfPasswordException;
import stirling.software.jpdfium.panama.NativeRuntime;

/**
 * A defective Standard {@code /Encrypt} dictionary must not make a correctly
 * passworded document unopenable when the missing or mismatched entry is
 * determined by the document itself (the {@code /V}&harr;{@code /R} table, a
 * sole defined crypt filter). MuPDF and qpdf both recover the
 * {@code /StrF}-missing/identity and V=2 {@code /Length}-missing fixtures;
 * the native parser rejects all of these as password errors, so
 * {@code PdfDocument.open} retries with an incrementally corrected copy.
 * Every fixture carries the text {@code SX02HELLO} and user password
 * {@code userpw}.
 */
class PdfEncryptSalvageTest {

    private static final String USER_PASSWORD = "userpw";

    @TempDir
    Path directory;

    @BeforeEach
    void requireRealBundle() {
        assumeTrue(NativeRuntime.isFull(), "Encryption salvage requires real natives");
    }

    private static byte[] fixture(String name) throws Exception {
        try (InputStream in = PdfEncryptSalvageTest.class.getResourceAsStream("/pdfs/repair/" + name)) {
            assertNotNull(in, "fixture must be on the test classpath: " + name);
            return in.readAllBytes();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "encrypt-missing-revision.pdf",
        "encrypt-missing-version.pdf",
        "encrypt-missing-length.pdf",
        "encrypt-strf-missing.pdf",
        "encrypt-strf-identity.pdf",
        "encrypt-stmf-missing.pdf"
    })
    void defectiveEncryptDictionaryOpensWithUserPassword(String name) throws Exception {
        byte[] data = fixture(name);
        try (PdfDocument doc = PdfDocument.open(data, USER_PASSWORD)) {
            assertEquals(1, doc.pageCount(), name);
            try (var page = doc.page(0)) {
                assertTrue(page.extractText().contains("SX02HELLO"),
                        name + " must decrypt to the known text");
            }
        }
    }

    @Test
    void defectiveEncryptDictionaryOpensFromPath() throws Exception {
        Path path = directory.resolve("encrypt-missing-revision.pdf");
        Files.write(path, fixture("encrypt-missing-revision.pdf"));
        try (PdfDocument doc = PdfDocument.open(path, USER_PASSWORD)) {
            assertEquals(1, doc.pageCount());
        }
    }

    @Test
    void salvageDoesNotBypassAuthentication() throws Exception {
        byte[] data = fixture("encrypt-missing-revision.pdf");
        assertThrows(PdfPasswordException.class, () -> {
            try (PdfDocument doc = PdfDocument.open(data, "wrongpw")) {
                doc.pageCount();
            }
        });
        assertThrows(PdfPasswordException.class, () -> {
            try (PdfDocument doc = PdfDocument.open(data)) {
                doc.pageCount();
            }
        });
    }
}
