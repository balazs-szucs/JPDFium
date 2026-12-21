package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.panama.NativeRuntime;

class JpdfiumCliTextStreamingTest {

    @Test
    void cliTextStreamsAndPreservesExistingTmpOnEarlyFailure(@TempDir Path dir) throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires real PDFium native library");
        Path pdf = dir.resolve("sample.pdf");
        Files.write(pdf, SyntheticPdfFactory.createDiverse(2));

        Path existingOut = dir.resolve("out.txt");
        Path existingTmp = dir.resolve("out.txt.tmp");
        Files.writeString(existingOut, "keep-out");
        Files.writeString(existingTmp, "keep-tmp");
        int rc = JpdfiumCli.run(new String[] {"text", pdf.toString(), existingOut.toString(), "--quiet"});
        assertNotEquals(0, rc, "existing output without --force must fail");
        assertEquals("keep-out", Files.readString(existingOut));
        assertEquals("keep-tmp", Files.readString(existingTmp));

        Path missingPdf = dir.resolve("missing.pdf");
        assertThrows(JPDFiumException.class, () -> JpdfiumCli.run(
                new String[] {"text", missingPdf.toString(), existingOut.toString(), "--force", "--quiet"}));
        assertEquals("keep-tmp", Files.readString(existingTmp));

        Path freshOut = dir.resolve("fresh.txt");
        int rcOk = JpdfiumCli.run(new String[] {"text", pdf.toString(), freshOut.toString(), "--quiet"});
        assertEquals(0, rcOk);
        assertTrue(Files.readString(freshOut).contains("----- Page 1 -----"));
        assertFalse(Files.exists(dir.resolve("fresh.txt.tmp")));
    }
}
