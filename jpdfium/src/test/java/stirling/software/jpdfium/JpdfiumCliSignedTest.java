package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.exception.JPDFiumException;

/**
 * CLI honesty for signed input: {@code compress} copies a signed PDF
 * byte-for-byte and must say so via the compressor warnings; {@code redact-*}
 * and {@code sanitize} refuse typed instead of rewriting the signed bytes.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class JpdfiumCliSignedTest {

    private static Path signedFixture(@TempDir Path dir) throws Exception {
        URL url = JpdfiumCliSignedTest.class.getResource("/pdfs/general/irs_f1040.pdf");
        assertNotNull(url, "signed fixture missing");
        Path in = dir.resolve("signed.pdf");
        Files.copy(Path.of(url.toURI()), in);
        return in;
    }

    @Test
    void cliCompressSurfacesSignedWarningAndCopiesUnchanged(@TempDir Path dir) throws Exception {
        Path in = signedFixture(dir);
        Path out = dir.resolve("compressed.pdf");
        PrintStream originalErr = System.err;
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int rc;
        try {
            System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
            rc = JpdfiumCli.run(new String[] {"compress", in.toString(), out.toString()});
        } finally {
            System.setErr(originalErr);
        }
        assertEquals(0, rc);
        assertArrayEquals(Files.readAllBytes(in), Files.readAllBytes(out),
                "CLI compress of a signed PDF must copy it byte-for-byte");
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("signature"),
                "CLI must surface the signed warning: " + err);
    }

    @Test
    void cliRedactRefusesSigned(@TempDir Path dir) throws Exception {
        Path in = signedFixture(dir);
        Path out = dir.resolve("redacted.pdf");
        JPDFiumException e = assertThrows(JPDFiumException.class,
                () -> JpdfiumCli.run(new String[] {
                    "redact-words", in.toString(), out.toString(), "--words", "Signature"}));
        assertTrue(e.getMessage().contains("signature"), e.getMessage());
        assertFalse(Files.exists(out), "refused redaction must not write output");
    }

    @Test
    void cliSanitizeRefusesSigned(@TempDir Path dir) throws Exception {
        Path in = signedFixture(dir);
        Path out = dir.resolve("sanitized.pdf");
        JPDFiumException e = assertThrows(JPDFiumException.class,
                () -> JpdfiumCli.run(new String[] {"sanitize", in.toString(), out.toString()}));
        assertTrue(e.getMessage().contains("signature"), e.getMessage());
        assertFalse(Files.exists(out), "refused sanitization must not write output");
    }

    @Test
    void cliMergeRefusesSignedInput(@TempDir Path dir) throws Exception {
        Path in = signedFixture(dir);
        Path out = dir.resolve("merged.pdf");
        JPDFiumException e = assertThrows(JPDFiumException.class,
                () -> JpdfiumCli.run(new String[] {"merge", out.toString(),
                    in.toString(), in.toString()}));
        assertTrue(e.getMessage().contains("signature"), e.getMessage());
        assertFalse(Files.exists(out), "refused merge must not write output");
    }
}
