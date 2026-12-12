package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JP04 unit probes for {@link SalvageScan} itself: the heap bound shared
 * with the file route, and the Standard-filter Encrypt fallback when no
 * trailer survives (mirroring PdfSalvage on the open route).
 */
class JP04SalvageScanTest {

    @Test
    void normalizeReturnsInputUnchangedAboveHeapBound() {
        byte[] oversize = new byte[(int) (SalvageScan.MAX_NORMALIZE_BYTES + 1)];
        assertSame(oversize, SalvageScan.normalize(oversize),
                "inputs above MAX_NORMALIZE_BYTES must pass to the native cascade untouched");
    }

    @Test
    void normalizeNamesEncryptDictionaryWhenNoTrailerSurvives() {
        Assumptions.assumeTrue(PdfSecurity.isSupported() && NativeRuntime.isFull(),
                "encrypted synth needs the full native bridge");
        NativeLoader.ensureLoaded();
        byte[] encrypted = PdfSecurity.encryptBytes(
                helloPdf(), "userPass", "ownerPass", PdfSecurity.PERM_ALL);
        assertTrue(encrypted != null && encrypted.length > 0, "encryption must produce bytes");
        String text = new String(encrypted, StandardCharsets.ISO_8859_1);
        int cut = text.lastIndexOf("\nxref\n");
        if (cut < 0) {
            int xrefStream = text.lastIndexOf("/XRef");
            int objectHeader = text.lastIndexOf(" obj", xrefStream);
            cut = text.lastIndexOf('\n', objectHeader) + 1;
        } else {
            cut = cut + 1;
        }
        byte[] truncated = Arrays.copyOf(encrypted, cut);

        byte[] normalized = SalvageScan.normalize(truncated);
        assertNotSame(truncated, normalized, "truncated encrypted input must be rebuilt");
        String rebuiltTrailer = new String(normalized, StandardCharsets.ISO_8859_1);
        int trailer = rebuiltTrailer.lastIndexOf("trailer");
        assertTrue(trailer > 0, "rebuilt tail must carry a trailer");
        assertTrue(rebuiltTrailer.substring(trailer).contains("/Encrypt"),
                "rebuilt trailer must name the scanned Standard encryption dictionary");
    }

    private static byte[] helloPdf() {
        String content = "BT /F1 24 Tf 100 700 Td (Hello PDF-world!) Tj ET\n";
        List<String> objs = new ArrayList<>();
        objs.add("<< /Type /Catalog /Pages 2 0 R >>");
        objs.add("<< /Type /Pages /Kids [3 0 R] /Count 1 >>");
        objs.add("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
                + "/Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>");
        objs.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>");
        objs.add("<< /Length " + content.getBytes(StandardCharsets.ISO_8859_1).length
                + " >>\nstream\n" + content + "\nendstream");
        StringBuilder sb = new StringBuilder("%PDF-1.4\n%\u00e2\u00e3\u00cf\u00d3\n");
        int[] offsets = new int[objs.size() + 1];
        for (int i = 0; i < objs.size(); i++) {
            offsets[i + 1] = sb.length();
            sb.append(i + 1).append(" 0 obj\n").append(objs.get(i)).append("\nendobj\n");
        }
        int xrefStart = sb.length();
        sb.append("xref\n0 ").append(objs.size() + 1).append('\n');
        sb.append("0000000000 65535 f \n");
        for (int i = 1; i <= objs.size(); i++) {
            sb.append(String.format("%010d 00000 n \n", offsets[i]));
        }
        sb.append("trailer\n<< /Size ").append(objs.size() + 1)
                .append(" /Root 1 0 R >>\nstartxref\n").append(xrefStart).append("\n%%EOF\n");
        return sb.toString().getBytes(StandardCharsets.ISO_8859_1);
    }
}
