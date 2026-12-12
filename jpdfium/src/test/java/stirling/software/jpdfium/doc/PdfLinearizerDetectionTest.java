package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.SyntheticPdfFactory;
import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.NativeRuntime;

/**
 * {@link PdfLinearizer#isLinearized} must agree with qpdf: a linearized file
 * whose {@code /L} entry no longer matches its length (because an incremental
 * update was appended) is delinearized, even though the stale dictionary
 * bytes are still present in the first bytes.
 */
class PdfLinearizerDetectionTest {

    /** Bytes whose declared {@code /L} equals their real length (fixpoint over digit count). */
    private static byte[] linearizedBytes() {
        int declared = 0;
        byte[] out;
        do {
            String head = "%PDF-1.4\n%\n"
                    + "86 0 obj\n<< /Linearized 1 /L " + declared + " /H [ 100 10 ] /O 9 /E 50 /N 1 /T 60 >>\nendobj\n";
            byte[] headBytes = head.getBytes(StandardCharsets.US_ASCII);
            out = Arrays.copyOf(headBytes, Math.max(headBytes.length, declared));
            Arrays.fill(out, headBytes.length, out.length, (byte) ' ');
            declared = out.length;
        } while (Integer.parseInt(declaredLengthOf(out)) != out.length);
        return out;
    }

    private static String declaredLengthOf(byte[] pdf) {
        String text = new String(pdf, StandardCharsets.US_ASCII);
        int at = text.indexOf("/L ") + 3;
        int end = at;
        while (end < text.length() && Character.isDigit(text.charAt(end))) {
            end++;
        }
        return text.substring(at, end);
    }

    @Test
    void matchingLengthIsLinearized() {
        assertTrue(PdfLinearizer.isLinearized(linearizedBytes()));
    }

    @Test
    void appendedRevisionIsNotLinearized() {
        byte[] pdf = linearizedBytes();
        byte[] appended = Arrays.copyOf(pdf, pdf.length + 128);
        assertFalse(PdfLinearizer.isLinearized(appended),
                "stale /Linearized dictionary with a mismatched /L must not report linearized");
    }

    @Test
    void plainTruncatedAndNullInputsAreNotLinearized() {
        assertFalse(PdfLinearizer.isLinearized(null));
        assertFalse(PdfLinearizer.isLinearized(new byte[0]));
        assertFalse(PdfLinearizer.isLinearized(
                "%PDF-1.4\n1 0 obj\n<< /Type /Catalog >>\nendobj\n".getBytes(StandardCharsets.US_ASCII)));
        byte[] pdf = linearizedBytes();
        assertFalse(PdfLinearizer.isLinearized(Arrays.copyOf(pdf, pdf.length - 1)),
                "a truncated file no longer matches its declared /L");
    }

    @Test
    void lengthEntryAfterOtherKeysStillMatches(@TempDir Path tmp) throws Exception {
        // qpdf writes /Linearized 1 /L ...; other writers may order keys
        // differently, and /Length must not shadow /L.
        String head = "%PDF-1.4\n%\n7 0 obj\n<< /Type /Metadata /Length 12 /Linearized 1 /L PLACEHOLDER >>\nendobj\n";
        int total = head.length() - "PLACEHOLDER".length() + 3 + 64;
        byte[] pdf = head.replace("PLACEHOLDER", Integer.toString(total)).getBytes(StandardCharsets.US_ASCII);
        assertTrue(pdf.length == total - 64, "fixture length drift");
        byte[] padded = Arrays.copyOf(pdf, total);
        Arrays.fill(padded, pdf.length, total, (byte) ' ');
        assertTrue(PdfLinearizer.isLinearized(padded));
    }

    /** End to end: JP's own incremental metadata edit delinearizes its output. */
    @Test
    void incrementalSaveOfLinearizedInputReportsNotLinearized(@TempDir Path tmp) throws Exception {
        assumeTrue(fullNative(), "needs full natives");
        assumeTrue(PdfLinearizer.isSupported(), "needs in-process qpdf");

        Path plain = tmp.resolve("plain.pdf");
        Path linearized = tmp.resolve("linearized.pdf");
        Files.write(plain, SyntheticPdfFactory.createDiverse(1));
        PdfLinearizer.linearize(plain, linearized);
        byte[] linearizedBytes = Files.readAllBytes(linearized);
        assertTrue(PdfLinearizer.isLinearized(linearizedBytes),
                "qpdf-linearized file must report linearized");

        byte[] incremental;
        try (PdfDocument doc = PdfDocument.open(linearizedBytes)) {
            doc.setMetadata("Title", "lx03-probe");
            incremental = doc.saveBytesIncremental();
        }
        assertFalse(PdfLinearizer.isLinearized(incremental),
                "incremental append delinearizes: /L no longer matches the file length");
        try (PdfDocument reopened = PdfDocument.open(incremental)) {
            assertTrue("lx03-probe".equals(reopened.metadata().get("Title")),
                    "metadata edit must survive the incremental save");
        }
    }

    private static boolean fullNative() {
        try {
            NativeLoader.ensureLoaded();
            return !NativeRuntime.isStub();
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return false;
        }
    }
}
