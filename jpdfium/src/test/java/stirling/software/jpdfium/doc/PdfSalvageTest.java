package stirling.software.jpdfium.doc;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.Deflater;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Non-native tests for {@link PdfSalvage}: rebuilt bytes are reopened with
 * PDFBox, which shares no code with the salvage path. No native library is
 * loaded (the Flate object-stream cases included).
 */
class PdfSalvageTest {

    private static String textOf(byte[] pdf) throws Exception {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            assertTrue(doc.getNumberOfPages() >= 1, "rebuilt PDF must have pages");
            return new PDFTextStripper().getText(doc);
        }
    }

    private static void assertRebuildRecoversText(byte[] damaged, String marker) throws Exception {
        byte[] rebuilt = PdfSalvage.rebuild(damaged);
        assertNotNull(rebuilt, "salvage must produce a rebuild");
        String text = textOf(rebuilt);
        assertTrue(text.contains(marker),
                "rebuilt text must contain '" + marker + "', got: " + text);
    }

    @Test
    void zeroedXrefRecovers() throws Exception {
        assertRebuildRecoversText(
                RepairCorpus.zeroXref(RepairCorpus.validMultiPage()), "Repair test page 1");
    }

    @Test
    void wrongStartxrefRecovers() throws Exception {
        assertRebuildRecoversText(
                RepairCorpus.wrongStartxref(RepairCorpus.validMultiPage()), "Repair test page 1");
    }

    @Test
    void destroyedHeaderRecovers() throws Exception {
        byte[] valid = RepairCorpus.validMultiPage();
        byte[] damaged = valid.clone();
        // Same-length replacement: every offset stays valid, only the magic is gone.
        System.arraycopy("GARBAGE!".getBytes(StandardCharsets.ISO_8859_1), 0, damaged, 0, 8);
        assertRebuildRecoversText(damaged, "Repair test page 1");
    }

    @Test
    void garbagePrefixRecovers() throws Exception {
        assertRebuildRecoversText(
                RepairCorpus.garbageHeader(RepairCorpus.validMultiPage()), "Repair test page 1");
    }

    @Test
    void streamLengthLieLargeRecovers() throws Exception {
        // RepairCorpus.wrongStreamLength rewrites the first /Length to 99999.
        assertRebuildRecoversText(
                RepairCorpus.wrongStreamLength(RepairCorpus.validMultiPage()), "Repair test page 1");
    }

    @Test
    void streamLengthLieSmallRecovers() throws Exception {
        String s = new String(RepairCorpus.validMultiPage(), StandardCharsets.ISO_8859_1);
        int pos = s.indexOf("/Length ");
        int numStart = pos + 8;
        int numEnd = numStart;
        while (numEnd < s.length() && Character.isDigit(s.charAt(numEnd))) numEnd++;
        String damaged = s.substring(0, numStart) + "00003" + s.substring(numEnd);
        assertRebuildRecoversText(damaged.getBytes(StandardCharsets.ISO_8859_1), "Repair test page 1");
    }

    /**
     * Index where the xref section starts: the xref-stream object when the
     * file uses one (PDFBox does), otherwise the classic xref keyword.
     */
    private static int xrefIndex(String s) {
        int x = s.lastIndexOf("/XRef");
        if (x >= 0) {
            // Search backwards a bounded window for the object header (a
            // forward [^>]*? scan breaks on '>' inside the /ID hex strings).
            int from = Math.max(0, x - 1024);
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(\\d+)\\s+(\\d+)\\s+obj\\b").matcher(s.substring(from, x));
            int last = -1;
            while (m.find()) {
                last = m.start();
            }
            if (last >= 0) {
                return from + last;
            }
        }
        int startxref = s.lastIndexOf("startxref");
        String head = startxref >= 0 ? s.substring(0, startxref) : s;
        return head.lastIndexOf("xref");
    }

    @Test
    void truncatedBeforeXrefRecovers() throws Exception {
        byte[] valid = RepairCorpus.validMultiPage();
        String s = new String(valid, StandardCharsets.ISO_8859_1);
        int xref = xrefIndex(s);
        assertTrue(xref > 0);
        byte[] damaged = Arrays.copyOf(valid, xref + 1);
        assertRebuildRecoversText(damaged, "Repair test page 1");
    }

    @Test
    void objStmFirstLieRecovers() throws Exception {
        assertRebuildRecoversText(buildObjStmPdf(0, 2), "Hello JP01");
        assertRebuildRecoversText(buildObjStmPdf(999, 2), "Hello JP01");
    }

    @Test
    void objStmNLieRecovers() throws Exception {
        assertRebuildRecoversText(buildObjStmPdf(-1, 1), "Hello JP01");
        assertRebuildRecoversText(buildObjStmPdf(-1, 99), "Hello JP01");
    }

    @Test
    void encryptDictSurvivesTrailerLoss() throws Exception {
        // A surviving /Filter /Standard dictionary must still be referenced, so
        // readers fail closed instead of presenting ciphertext as content.
        byte[] valid = RepairCorpus.validMultiPage();
        String s = new String(valid, StandardCharsets.ISO_8859_1);
        int xref = xrefIndex(s);
        String body = s.substring(0, xref);
        String withEncrypt = body
                + "\n99 0 obj\n<< /Filter /Standard /V 4 /R 4 /P -4 /O (x) /U (y) >>\nendobj\n";
        byte[] rebuilt = PdfSalvage.rebuild(withEncrypt.getBytes(StandardCharsets.ISO_8859_1));
        assertNotNull(rebuilt);
        assertTrue(new String(rebuilt, StandardCharsets.ISO_8859_1).contains("/Encrypt 99 0 R"),
                "rebuilt trailer must carry the surviving encryption dictionary");
    }

    @Test
    void garbageInputReturnsNull() {
        assertNull(PdfSalvage.rebuild(null));
        assertNull(PdfSalvage.rebuild(new byte[0]));
        assertNull(PdfSalvage.rebuild(
                "not a pdf at all, no objects here".getBytes(StandardCharsets.ISO_8859_1)));
    }

    /**
     * Minimal hybrid file: page (3) and font (4) live inside object stream 6,
     * referenced by type-2 entries in xref stream 8. {@code first} &lt; 0 keeps
     * the honest /First; {@code n} is the declared /N (may lie).
     */
    static byte[] buildObjStmPdf(int first, int n) throws Exception {
        String page = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
                + "/Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>";
        String font = "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>";
        String header = "3 0 4 " + (page.length() + 1) + " ";
        String decoded = header + page + " " + font;
        int declaredFirst = first < 0 ? header.length() : first;
        byte[] stmData = deflate(decoded.getBytes(StandardCharsets.ISO_8859_1));
        String content = "BT /F1 24 Tf 72 700 Td (Hello JP01) Tj ET";
        String objStm = "<< /Type /ObjStm /N " + n + " /First " + declaredFirst
                + " /Length " + stmData.length + " /Filter /FlateDecode >>\nstream\n";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("%PDF-1.5\n".getBytes(StandardCharsets.ISO_8859_1));
        int[] off = new int[9];
        writeObj(out, off, 1, "<< /Type /Catalog /Pages 2 0 R >>");
        writeObj(out, off, 2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>");
        off[5] = out.size();
        out.write(("5 0 obj\n<< /Length " + content.length() + " >>\nstream\n" + content
                + "\nendstream\nendobj\n").getBytes(StandardCharsets.ISO_8859_1));
        off[6] = out.size();
        out.write(("6 0 obj\n" + objStm).getBytes(StandardCharsets.ISO_8859_1));
        out.write(stmData);
        out.write("\nendstream\nendobj\n".getBytes(StandardCharsets.ISO_8859_1));
        off[8] = out.size();
        byte[] xrefData = xrefStreamEntries(off);
        byte[] xrefComp = deflate(xrefData);
        out.write(("8 0 obj\n<< /Type /XRef /Size 9 /W [1 4 2] /Root 1 0 R "
                + "/Filter /FlateDecode /Length " + xrefComp.length + " >>\nstream\n")
                .getBytes(StandardCharsets.ISO_8859_1));
        out.write(xrefComp);
        out.write(("\nendstream\nendobj\nstartxref\n" + off[8] + "\n%%EOF\n")
                .getBytes(StandardCharsets.ISO_8859_1));
        return out.toByteArray();
    }

    private static void writeObj(ByteArrayOutputStream out, int[] off, int num, String body)
            throws Exception {
        off[num] = out.size();
        out.write(("%d 0 obj\n%s\nendobj\n".formatted(num, body)).getBytes(StandardCharsets.ISO_8859_1));
    }

    private static byte[] xrefStreamEntries(int[] off) {
        ByteArrayOutputStream e = new ByteArrayOutputStream();
        for (int n = 0; n < 9; n++) {
            if (n == 0 || (off[n] == 0 && n != 8)) {
                e.write(0); writeU32(e, 0); writeU16(e, 65535);
            } else if (n == 3 || n == 4) {
                e.write(2); writeU32(e, off[6]); writeU16(e, n - 3);
            } else {
                e.write(1); writeU32(e, off[n]); writeU16(e, 0);
            }
        }
        return e.toByteArray();
    }

    private static void writeU32(ByteArrayOutputStream out, int v) {
        out.write((v >>> 24) & 0xff); out.write((v >>> 16) & 0xff);
        out.write((v >>> 8) & 0xff); out.write(v & 0xff);
    }

    private static void writeU16(ByteArrayOutputStream out, int v) {
        out.write((v >>> 8) & 0xff); out.write(v & 0xff);
    }

    private static byte[] deflate(byte[] data) {
        Deflater deflater = new Deflater();
        deflater.setInput(data);
        deflater.finish();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[512];
        while (!deflater.finished()) {
            int n = deflater.deflate(buf);
            bos.write(buf, 0, n);
        }
        deflater.end();
        return bos.toByteArray();
    }
}
