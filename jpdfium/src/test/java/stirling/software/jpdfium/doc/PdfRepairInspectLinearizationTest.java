package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.panama.NativeLoader;

/**
 * {@link PdfRepair#inspect} must not report a linearized file clean when its
 * linearization dictionary or first-page xref section lies: qpdf's
 * {@code --check} warns on a wrong {@code /O}, a wrong hint-table {@code /H}
 * length, and on a damaged first-page xref entry, and the structural
 * inspector agrees. Repair inspection used to call none of that checking, so
 * it returned {@code warning_count:0} / {@code xref_valid:true} for all three.
 */
class PdfRepairInspectLinearizationTest {

    @TempDir Path tmp;

    private static byte[] cached;

    private byte[] linearized() throws Exception {
        if (cached != null) {
            return cached;
        }
        NativeLoader.ensureLoaded();
        assumeTrue(PdfRepair.isSupported(), "needs in-process qpdf");
        assumeTrue(PdfLinearizer.isSupported(), "needs in-process qpdf");
        Path plain = tmp.resolve("plain" + System.nanoTime() + ".pdf");
        Path lin = tmp.resolve("linearized" + System.nanoTime() + ".pdf");
        Files.write(plain, syntheticThreePages());
        // Classic xref tables (not xref streams) so the first-page xref
        // section exists as a table whose entries can be damaged.
        PdfOptimizer.optimize(plain, lin, PdfOptimizer.LINEARIZE, PdfOptimizer.DEFAULT,
                PdfOptimizer.OBJECT_STREAMS_DISABLE, PdfOptimizer.DEFAULT, PdfOptimizer.DEFAULT);
        cached = Files.readAllBytes(lin);
        assumeTrue(new String(cached, StandardCharsets.ISO_8859_1).contains("/Linearized"),
                "synthetic linearization produced no dictionary");
        return cached;
    }

    @Test
    void cleanLinearizedFileInspectsClean() throws Exception {
        String json = PdfRepair.inspect(linearized());
        assertTrue(json.contains("\"linearized\":true"), json);
        assertTrue(json.contains("\"linearization_valid\":true"), json);
        assertTrue(json.contains("\"warning_count\":0"), json);
    }

    @Test
    void wrongFirstPageObjectIsReported() throws Exception {
        String json = PdfRepair.inspect(mutateNumber(linearized(), Pattern.compile("/O (\\d+)"), false));
        assertTrue(json.contains("\"linearization_valid\":false"), json);
        assertFalse(json.contains("\"warning_count\":0"), json);
    }

    @Test
    void wrongHintTableLengthIsReported() throws Exception {
        String json = PdfRepair.inspect(
                mutateNumber(linearized(), Pattern.compile("/H \\[ \\d+ (\\d+) \\]"), true));
        assertTrue(json.contains("\"linearization_valid\":false"), json);
        assertFalse(json.contains("\"warning_count\":0"), json);
    }

    @Test
    void damagedFirstPageXrefEntryIsReported() throws Exception {
        String json = PdfRepair.inspect(damageFirstXrefEntry(linearized()));
        assertFalse(json.contains("\"warning_count\":0"), json);
        assertTrue(json.contains("\"xref_valid\":false"), json);
    }

    /**
     * Replace the captured digit run, preserving width: to all-nines when
     * {@code toNines}, otherwise value+1 (or value-1 when that would widen).
     */
    private static byte[] mutateNumber(byte[] pdf, Pattern pattern, boolean toNines) {
        String text = new String(pdf, StandardCharsets.ISO_8859_1);
        Matcher m = pattern.matcher(text);
        assertTrue(m.find(), "pattern not found: " + pattern);
        String digits = m.group(1);
        String replaced;
        if (toNines) {
            replaced = "9".repeat(digits.length());
            assumeTrue(!replaced.equals(digits), "hint length already all nines");
        } else {
            int value = Integer.parseInt(digits);
            int replacement = value + 1;
            if (String.valueOf(replacement).length() != digits.length()) {
                replacement = value - 1;
            }
            assertTrue(replacement >= 0 && String.valueOf(replacement).length() == digits.length(),
                    "cannot mutate same-width: " + digits);
            replaced = String.format("%0" + digits.length() + "d", replacement);
        }
        String out = text.substring(0, m.start(1)) + replaced + text.substring(m.end(1));
        byte[] bytes = out.getBytes(StandardCharsets.ISO_8859_1);
        assertTrue(bytes.length == pdf.length, "mutation must preserve length");
        return bytes;
    }

    /** Flip the last offset digit of the first-page object's entry in the first xref section. */
    private static byte[] damageFirstXrefEntry(byte[] pdf) {
        String text = new String(pdf, StandardCharsets.ISO_8859_1);
        int firstPage = Integer.parseInt(
                Pattern.compile("/O (\\d+)").matcher(text).results().findFirst().orElseThrow().group(1));
        Matcher xref = Pattern.compile("xref\\n(\\d+) (\\d+)\\n").matcher(text);
        assertTrue(xref.find(), "no xref section");
        int startObj = Integer.parseInt(xref.group(1));
        Matcher entry = Pattern.compile("\\d{10} 00000 n").matcher(text);
        entry.region(xref.end(), Math.min(text.length(), xref.end() + 4096));
        int index = 0;
        while (entry.find()) {
            if (startObj + index == firstPage) {
                int at = entry.start() + 9; // last offset digit
                char flipped = (char) ('0' + (text.charAt(at) - '0' + 1) % 10);
                String out = text.substring(0, at) + flipped + text.substring(at + 1);
                byte[] bytes = out.getBytes(StandardCharsets.ISO_8859_1);
                assertTrue(bytes.length == pdf.length);
                return bytes;
            }
            index++;
        }
        throw new AssertionError("first-page object " + firstPage + " not in first xref section");
    }

    /** Minimal 3-page synthetic PDF (no binary fixtures). */
    private static byte[] syntheticThreePages() {
        List<String> objects = new ArrayList<>();
        objects.add("<</Type/Catalog/Pages 2 0 R>>");
        objects.add("<</Type/Pages/Kids[3 0 R 5 0 R 7 0 R]/Count 3>>");
        for (int page = 1; page <= 3; page++) {
            objects.add("<</Type/Page/Parent 2 0 R/MediaBox[0 0 612 792]/Contents "
                    + (page * 2 + 2) + " 0 R/Resources<</Font<</F1 9 0 R>>>>>>");
            String stream = "BT /F1 24 Tf 72 720 Td (Page" + page + " FD40) Tj ET";
            objects.add("<</Length " + stream.length() + ">>\nstream\n" + stream + "\nendstream");
        }
        objects.add("<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>");
        StringBuilder sb = new StringBuilder("%PDF-1.4\n%\n");
        List<Integer> offsets = new ArrayList<>();
        for (int i = 0; i < objects.size(); i++) {
            offsets.add(sb.length());
            sb.append(i + 1).append(" 0 obj\n").append(objects.get(i)).append("\nendobj\n");
        }
        int xref = sb.length();
        sb.append("xref\n0 ").append(objects.size() + 1).append('\n');
        sb.append("0000000000 65535 f \n");
        for (int off : offsets) {
            sb.append(String.format("%010d 00000 n \n", off));
        }
        sb.append("trailer\n<</Size ").append(objects.size() + 1).append("/Root 1 0 R>>\n");
        sb.append("startxref\n").append(xref).append("\n%%EOF\n");
        return sb.toString().getBytes(StandardCharsets.ISO_8859_1);
    }
}
