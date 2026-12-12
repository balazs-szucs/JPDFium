package stirling.software.jpdfium;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.text.PdfTextExtractor;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.Deflater;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Recovery for documents whose catalog lives in an object stream when that
 * stream's dictionary is damaged: a lying {@code /First} shifts every member
 * pointer, and a mistyped {@code /ObjStm} type makes the native parser skip
 * the stream entirely. MuPDF recovers both by resynchronising on the stream
 * header pairs; the Java salvage rebuild now unpacks matched streams the
 * same way (the native parser never sees the damaged dictionary).
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class CorruptObjStmSalvageTest {

    @TempDir Path dir;

    private static final String CONTENT =
            "BT /F1 24 Tf 100 700 Td (Hello PDF-world!) Tj ET\n";

    private static final String[] PACKED = {
        "<< /Type /Catalog /Pages 3 0 R >>",
        "<< /Type /Pages /Kids [4 0 R] /Count 1 >>",
        "<< /Type /Page /Parent 3 0 R /MediaBox [0 0 612 792] "
                + "/Resources << /Font << /F1 5 0 R >> >> /Contents 6 0 R >>",
    };

    private static byte[] deflate(byte[] data) {
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION);
        deflater.setInput(data);
        deflater.finish();
        byte[] buffer = new byte[4096];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (!deflater.finished()) {
            int got = deflater.deflate(buffer);
            out.write(buffer, 0, got);
        }
        deflater.end();
        return out.toByteArray();
    }

    /** One-page document whose catalog, page tree and page live in object 1. */
    private static byte[] objStmPdf() {
        int[] offsets = new int[PACKED.length];
        int at = 0;
        for (int i = 0; i < PACKED.length; i++) {
            offsets[i] = at;
            at += PACKED[i].getBytes(StandardCharsets.ISO_8859_1).length + 1;
        }
        StringBuilder header = new StringBuilder();
        for (int i = 0; i < PACKED.length; i++) {
            header.append(2 + i).append(' ').append(offsets[i]).append(' ');
        }
        header.append('\n');
        String packed = header + String.join("\n", PACKED);
        byte[] compressed = deflate(packed.getBytes(StandardCharsets.ISO_8859_1));
        String objStm = "<< /Type /ObjStm /N 3 /First " + header.length()
                + " /Length " + compressed.length + " /Filter /FlateDecode >>";

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, "%PDF-1.5\n%\u00e2\u00e3\u00cf\u00d3\n");
        int objStmAt = out.size();
        write(out, "1 0 obj\n" + objStm + "\nstream\n");
        out.writeBytes(compressed);
        write(out, "\nendstream\nendobj\n");
        int fontAt = out.size();
        write(out, "5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n");
        int contentAt = out.size();
        write(out, "6 0 obj\n<< /Length "
                + CONTENT.getBytes(StandardCharsets.ISO_8859_1).length + " >>\nstream\n"
                + CONTENT + "endstream\nendobj\n");
        int xrefAt = out.size();
        int[][] entries = {
            {0, 0, 65535},
            {1, objStmAt, 0},
            {2, 1, 0},
            {2, 1, 1},
            {2, 1, 2},
            {1, fontAt, 0},
            {1, contentAt, 0},
            {1, xrefAt, 0},
        };
        ByteArrayOutputStream rows = new ByteArrayOutputStream();
        for (int[] entry : entries) {
            rows.write(entry[0]);
            writeInt(rows, entry[1], 4);
            writeInt(rows, entry[2], 2);
        }
        byte[] rowBytes = deflate(rows.toByteArray());
        write(out, "7 0 obj\n<< /Type /XRef /Size 8 /Root 2 0 R /W [1 4 2] /Index [0 8] /Length "
                + rowBytes.length + " /Filter /FlateDecode >>\nstream\n");
        out.writeBytes(rowBytes);
        write(out, "\nendstream\nendobj\nstartxref\n" + xrefAt + "\n%%EOF\n");
        return out.toByteArray();
    }

    private static void writeInt(ByteArrayOutputStream out, int value, int width) {
        for (int shift = (width - 1) * 8; shift >= 0; shift -= 8) {
            out.write((value >>> shift) & 0xFF);
        }
    }

    private static void write(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.ISO_8859_1));
    }

    private Path writePdf(byte[] data) throws Exception {
        Path file = dir.resolve("damaged-objstm.pdf");
        Files.write(file, data);
        return file;
    }

    private static void assertHello(Path file) throws Exception {
        try (PdfDocument doc = PdfDocument.open(file)) {
            String text = PdfTextExtractor.extractPage(doc, 0).plainText();
            assertTrue(text.contains("Hello PDF-world!"), text);
        }
    }

    @Test
    void anUndamagedObjectStreamDocumentOpens() throws Exception {
        assertHello(writePdf(objStmPdf()));
    }

    @Test
    void aZeroFirstObjectStreamIsSalvaged() throws Exception {
        String text = new String(objStmPdf(), StandardCharsets.ISO_8859_1);
        String damaged = text.replaceAll("/First \\d+", "/First 00");
        assertTrue(!damaged.equals(text));
        assertHello(writePdf(damaged.getBytes(StandardCharsets.ISO_8859_1)));
    }

    @Test
    void aMistypedObjStmTypeIsSalvaged() throws Exception {
        String text = new String(objStmPdf(), StandardCharsets.ISO_8859_1);
        String damaged = text.replace("/ObjStm", "/ObjStX");
        assertTrue(!damaged.equals(text));
        assertHello(writePdf(damaged.getBytes(StandardCharsets.ISO_8859_1)));
    }
}
