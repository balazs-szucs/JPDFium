package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.doc.ActionType;
import stirling.software.jpdfium.doc.Bookmark;
import stirling.software.jpdfium.doc.CompressOptions;
import stirling.software.jpdfium.doc.PdfBookmarkEditor;
import stirling.software.jpdfium.doc.PdfCompressor;

/**
 * A signed revision must survive JP edits append-only: the original bytes are
 * an exact prefix of the output, the signature dictionary (including
 * {@code /Contents}) is byte-identical, and every byte the {@code /ByteRange}
 * seals still matches. The fixture is a synthetic signed-ish PDF - a fake
 * signature dictionary whose {@code /ByteRange} genuinely covers every byte
 * except the {@code /Contents} hex string - which is sufficient for these
 * byte-range checks without a real PKCS#7 signature.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class IncrementalSignaturePreservationTest {

    @TempDir Path tempDir;

    private static byte[] signedSynth() {
        String contentsHex = "DEADBEEF".repeat(8);
        String[] objects = {
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << >> >>",
            "<< /Type /Sig /Filter /Adobe.PPKLite /SubFilter /adbe.pkcs7.detached "
                    + "/ByteRange [0000000000 0000000000 0000000000 0000000000] "
                    + "/Contents <" + contentsHex + "> /Reason (fd486-probe) >>",
        };
        StringBuilder out = new StringBuilder("%PDF-1.7\n%\u00e2\u00e3\u00cf\u00d3\n");
        int[] offsets = new int[objects.length + 1];
        for (int i = 0; i < objects.length; i++) {
            offsets[i + 1] = out.length();
            out.append(i + 1).append(" 0 obj\n").append(objects[i]).append("\nendobj\n");
        }
        int xrefPos = out.length();
        out.append("xref\n0 ").append(offsets.length).append("\n0000000000 65535 f \n");
        for (int i = 1; i < offsets.length; i++) {
            out.append(String.format("%010d 00000 n \n", offsets[i]));
        }
        out.append("trailer\n<< /Size ").append(offsets.length)
                .append(" /Root 1 0 R /ID [<00112233445566778899AABBCCDDEEFF><FFEEDDCCBBAA99887766554433221100>] >>\nstartxref\n")
                .append(xrefPos).append("\n%%EOF\n");
        String pdf = out.toString();
        int hexStart = pdf.indexOf("/Contents <") + "/Contents ".length();
        int hexEnd = pdf.indexOf('>', hexStart);
        String byteRange = String.format("[%010d %010d %010d %010d]",
                0, hexStart, hexEnd + 1, pdf.length() - (hexEnd + 1));
        pdf = pdf.replace("[0000000000 0000000000 0000000000 0000000000]", byteRange);
        return pdf.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static long[] byteRange(byte[] pdf) {
        String s = new String(pdf, StandardCharsets.ISO_8859_1);
        int i = s.indexOf("/ByteRange [");
        int j = s.indexOf(']', i);
        String[] parts = s.substring(i + "/ByteRange [".length(), j).trim().split("\\s+");
        long[] range = new long[4];
        for (int k = 0; k < 4; k++) range[k] = Long.parseLong(parts[k]);
        return range;
    }

    private static String signatureDict(byte[] pdf) {
        String s = new String(pdf, StandardCharsets.ISO_8859_1);
        int i = s.indexOf("/Type /Sig");
        int j = i < 0 ? -1 : s.indexOf(">>", i);
        return (i < 0 || j < 0) ? "<absent>" : s.substring(i, j + 2);
    }

    /** The signed revision is an append-only prefix with its dictionary untouched. */
    private static void assertSignedRevisionPreserved(byte[] original, byte[] out) {
        assertTrue(out.length > original.length, "an edit must append a new revision");
        assertArrayEquals(original, java.util.Arrays.copyOf(out, original.length),
                "output must start with the signed bytes verbatim (append-only)");
        assertEquals(signatureDict(original), signatureDict(out),
                "signature dictionary (incl. /Contents and /ByteRange) must be unchanged");
        long[] range = byteRange(original);
        for (int seg = 0; seg < 2; seg++) {
            long off = seg == 0 ? range[0] : range[2];
            long len = seg == 0 ? range[1] : range[3];
            assertArrayEquals(
                    java.util.Arrays.copyOfRange(original, (int) off, (int) (off + len)),
                    java.util.Arrays.copyOfRange(out, (int) off, (int) (off + len)),
                    "bytes sealed by /ByteRange segment " + seg + " must be unchanged");
        }
    }

    @Test
    void incrementalSaveKeepsSignedRevisionByteIdentical() throws Exception {
        byte[] original = signedSynth();
        try (PdfDocument doc = PdfDocument.open(original)) {
            assertTrue(doc.isSigned(), "fake /ByteRange signature must be detected");
            doc.setMetadata("Title", "FD486 incremental");
            assertSignedRevisionPreserved(original, doc.saveBytesIncremental());
        }
    }

    @Test
    void defaultSavesKeepSignedRevisionByteIdentical() throws Exception {
        byte[] original = signedSynth();

        try (PdfDocument doc = PdfDocument.open(original)) {
            doc.setMetadata("Title", "FD486 saveBytes");
            assertSignedRevisionPreserved(original, doc.saveBytes());
        }

        Path dest = tempDir.resolve("signed-save-to-path.pdf");
        try (PdfDocument doc = PdfDocument.open(original)) {
            doc.setMetadata("Title", "FD486 saveToPath");
            doc.saveTo(dest);
            assertSignedRevisionPreserved(original, Files.readAllBytes(dest));
        }

        ByteArrayOutputStream streamOut = new ByteArrayOutputStream();
        try (PdfDocument doc = PdfDocument.open(original)) {
            doc.setMetadata("Title", "FD486 saveToStream");
            doc.saveTo(streamOut);
            assertSignedRevisionPreserved(original, streamOut.toByteArray());
        }

        try (PdfDocument doc = PdfDocument.open(original)) {
            doc.setMetadata("Title", "FD486 temp file");
            Path tmp = doc.saveToTempFile();
            try {
                assertSignedRevisionPreserved(original, Files.readAllBytes(tmp));
            } finally {
                Files.deleteIfExists(tmp);
            }
        }
    }

    @Test
    void bookmarkEditorKeepsSignedRevisionAndCarriesTrailerId() throws Exception {
        byte[] original = signedSynth();
        List<Bookmark> bookmarks = List.of(new Bookmark(
                "Chapter 1", 0, new ArrayList<>(), ActionType.GOTO, Optional.empty(), Optional.empty()));
        byte[] out = PdfBookmarkEditor.setBookmarks(original, bookmarks);
        assertSignedRevisionPreserved(original, out);

        String tail = new String(out, StandardCharsets.ISO_8859_1);
        String lastTrailer = tail.substring(tail.lastIndexOf("trailer"));
        assertTrue(lastTrailer.contains("/ID [<00112233445566778899AABBCCDDEEFF>"),
                "appended trailer must carry the base /ID: " + lastTrailer.trim());
        try (PdfDocument doc = PdfDocument.open(out)) {
            assertEquals(1, doc.pageCount());
            assertEquals(List.of("Chapter 1"),
                    doc.bookmarks().stream().map(Bookmark::title).toList());
        }
    }

    @Test
    void compressorAppendsEditsToSignedDocumentInsteadOfRewriting() throws Exception {
        byte[] original = signedSynth();
        try (PdfDocument doc = PdfDocument.open(original)) {
            doc.setMetadata("Title", "FD486 compressor");
            var result = PdfCompressor.compress(doc, CompressOptions.builder().build());
            assertSignedRevisionPreserved(original, result.bytes());
            assertTrue(result.result().warnings().stream()
                            .anyMatch(w -> w.contains("modified after it was opened")),
                    "warning must explain the signed edit: " + result.result().warnings());
        }
        byte[] appended;
        try (PdfDocument doc = PdfDocument.open(original)) {
            doc.setMetadata("Title", "FD486 compressor");
            appended = PdfCompressor.compress(doc, CompressOptions.builder().build()).bytes();
        }
        try (PdfDocument reopened = PdfDocument.open(appended)) {
            assertEquals(1, reopened.pageCount());
            assertEquals(Optional.of("FD486 compressor"), reopened.metadata("Title"));
        }
    }

    @Test
    void unsignedDocumentStillSavesAndReopensWithEdits() throws Exception {
        byte[] input = Files.readAllBytes(
                Path.of(getClass().getResource("/pdfs/general/minimal.pdf").toURI()));
        try (PdfDocument doc = PdfDocument.open(input)) {
            doc.setMetadata("Title", "FD486 unsigned");
            byte[] out = doc.saveBytes();
            try (PdfDocument reopened = PdfDocument.open(out)) {
                assertEquals(Optional.of("FD486 unsigned"), reopened.metadata("Title"));
            }
        }
    }
}
