package stirling.software.jpdfium;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.exception.PdfCorruptException;
import stirling.software.jpdfium.text.PdfTextExtractor;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.Deflater;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Object-stream corruption classes beyond the rp01/rp05 cases: a lying
 * {@code /N} (either direction), a {@code /First} that lands inside the
 * first packed object, header triples carrying generation numbers, a PNG
 * predictor over multiple rows, and a Flate stream whose plaintext is intact
 * but whose tail (Adler-32) is not. MuPDF rejects the first three groups
 * outright; the salvage rebuild resynchronises on the header bytes, reverses
 * the predictor, and keeps the rescued plaintext. The {@code /N 2} case
 * additionally covers documents the native parser opens with a page count
 * whose first page object does not load.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class Sx03ObjStmCorruptTest {

    @TempDir Path dir;

    private static final String CONTENT =
            "BT /F1 24 Tf 100 700 Td (Hello PDF-world!) Tj ET\n";

    private enum HeaderMode {
        PAIRS,
        TRIPLE_GEN_0,
        TRIPLE_GEN_7
    }

    private record Options(
            int declaredN,
            int firstDelta,
            HeaderMode headerMode,
            boolean pngPredictorUp,
            boolean corruptAdler,
            boolean generationReference,
            String objStmExtra) {

        static Options base() {
            return new Options(3, 0, HeaderMode.PAIRS, false, false, false, "");
        }

        Options withN(int n) {
            return new Options(n, firstDelta, headerMode, pngPredictorUp, corruptAdler,
                    generationReference, objStmExtra);
        }

        Options withFirstDelta(int delta) {
            return new Options(declaredN, delta, headerMode, pngPredictorUp, corruptAdler,
                    generationReference, objStmExtra);
        }

        Options withHeaderMode(HeaderMode mode) {
            return new Options(declaredN, firstDelta, mode, pngPredictorUp, corruptAdler,
                    generationReference, objStmExtra);
        }

        Options withPredictor() {
            return new Options(declaredN, firstDelta, headerMode, true, corruptAdler,
                    generationReference, objStmExtra);
        }

        Options withCorruptAdler() {
            return new Options(declaredN, firstDelta, headerMode, pngPredictorUp, true,
                    generationReference, objStmExtra);
        }

        Options withGenerationReference() {
            return new Options(declaredN, firstDelta, headerMode, pngPredictorUp, corruptAdler,
                    true, objStmExtra);
        }

        Options withObjStmExtra(String extra) {
            return new Options(declaredN, firstDelta, headerMode, pngPredictorUp, corruptAdler,
                    generationReference, extra);
        }
    }

    private static String[] packedBodies(boolean generationReference) {
        String pagesRef = generationReference ? "3 3 R" : "3 0 R";
        return new String[] {
            "<< /Type /Catalog /Pages " + pagesRef + " >>",
            "<< /Type /Pages /Kids [4 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 3 0 R /MediaBox [0 0 612 792] "
                    + "/Resources << /Font << /F1 5 0 R >> >> /Contents 6 0 R >>",
        };
    }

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

    /** PNG "Up" rows of 32 bytes over the packed plaintext, final row space-padded. */
    private static byte[] pngUpEncode(byte[] data, int columns) {
        int paddedLength = ((data.length + columns - 1) / columns) * columns;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] previous = new byte[columns];
        for (int rowStart = 0; rowStart < paddedLength; rowStart += columns) {
            out.write(2);
            for (int i = 0; i < columns; i++) {
                int index = rowStart + i;
                int value = index < data.length ? data[index] & 0xFF : ' ';
                out.write((value - (previous[i] & 0xFF)) & 0xFF);
                previous[i] = (byte) value;
            }
        }
        return out.toByteArray();
    }

    private static byte[] buildPdf(Options options) {
        String[] packed = packedBodies(options.generationReference());
        int[] offsets = new int[packed.length];
        int at = 0;
        for (int i = 0; i < packed.length; i++) {
            offsets[i] = at;
            at += packed[i].getBytes(StandardCharsets.ISO_8859_1).length + 1;
        }
        StringBuilder header = new StringBuilder();
        for (int i = 0; i < packed.length; i++) {
            switch (options.headerMode()) {
                case PAIRS -> header.append(2 + i).append(' ').append(offsets[i]).append(' ');
                case TRIPLE_GEN_0 -> header.append(2 + i).append(" 0 ").append(offsets[i]).append(' ');
                case TRIPLE_GEN_7 -> header.append(2 + i).append(" 7 ").append(offsets[i]).append(' ');
            }
        }
        header.append('\n');
        int trueFirst = header.length();
        String plain = header + String.join("\n", packed);
        byte[] plainBytes = plain.getBytes(StandardCharsets.ISO_8859_1);
        byte[] forCompression = plainBytes;
        String parms = "";
        if (options.pngPredictorUp()) {
            forCompression = pngUpEncode(plainBytes, 32);
            parms = " /DecodeParms << /Predictor 12 /Columns 32 >>";
        }
        byte[] compressed = deflate(forCompression);
        if (options.corruptAdler()) {
            for (int i = 1; i <= 4 && i <= compressed.length; i++) {
                compressed[compressed.length - i] ^= (byte) 0xFF;
            }
        }
        int declaredFirst = trueFirst + options.firstDelta();
        String objStm = "<< /Type /ObjStm /N " + options.declaredN() + " /First " + declaredFirst
                + " /Length " + compressed.length + " /Filter /FlateDecode" + parms + " "
                + options.objStmExtra() + ">>";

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

    private void assertHello(Options options) throws Exception {
        Path file = dir.resolve("sx03.pdf");
        Files.write(file, buildPdf(options));
        try (PdfDocument doc = PdfDocument.open(file)) {
            String text = PdfTextExtractor.extractPage(doc, 0).plainText();
            assertTrue(text.contains("Hello PDF-world!"), text);
        }
    }

    @Test
    void anUndamagedObjectStreamDocumentOpens() throws Exception {
        assertHello(Options.base());
    }

    @Test
    void anNCountLargerThanThePairsIsSalvaged() throws Exception {
        assertHello(Options.base().withN(5));
    }

    @Test
    void anNCountSmallerThanThePairsByOneIsSalvaged() throws Exception {
        assertHello(Options.base().withN(1));
    }

    @Test
    void anNCountSmallerThanThePairsByTwoIsSalvaged() throws Exception {
        // /N 2 keeps the catalog and pages loadable for the native parser, so
        // it reports one page whose object is missing; salvage must still run.
        assertHello(Options.base().withN(2));
    }

    @Test
    void aZeroNCountIsSalvaged() throws Exception {
        assertHello(Options.base().withN(0));
    }

    @Test
    void aFirstInsideTheFirstObjectIsSalvaged() throws Exception {
        assertHello(Options.base().withFirstDelta(5));
    }

    @Test
    void headerTriplesWithZeroGenerationsAreSalvaged() throws Exception {
        assertHello(Options.base().withHeaderMode(HeaderMode.TRIPLE_GEN_0));
    }

    @Test
    void headerTriplesWithNonZeroGenerationsAreSalvaged() throws Exception {
        assertHello(Options.base().withHeaderMode(HeaderMode.TRIPLE_GEN_7));
    }

    @Test
    void aMultiRowPngPredictorWithAZeroFirstIsSalvaged() throws Exception {
        assertHello(Options.base().withPredictor().withFirstDelta(-15));
    }

    @Test
    void aMultiRowPngPredictorWithASmallerNIsSalvaged() throws Exception {
        assertHello(Options.base().withPredictor().withN(1));
    }

    @Test
    void aCorruptAdlerWithAZeroFirstIsSalvaged() throws Exception {
        // Zero /First forces the salvage path; the pairs header is 15 bytes.
        assertHello(Options.base().withCorruptAdler().withFirstDelta(-15));
    }

    @Test
    void anExtendsSelfCycleDoesNotHang() throws Exception {
        assertHello(Options.base().withObjStmExtra("/Extends 1 0 R "));
    }

    @Test
    void generationReferencesInsidePackedObjectsOpen() throws Exception {
        assertHello(Options.base().withGenerationReference());
    }

    @Test
    void aFlateHeadCorruptionThatDestroysThePageTreeStillFailsAsCorrupt() throws Exception {
        // Damage inside the first packed members: the rescued plaintext still
        // carries a catalog, but its page tree is garbage, so the rebuild
        // counts a page it cannot load and must not be handed back.
        byte[] pdf = buildPdf(Options.base());
        String text = new String(pdf, StandardCharsets.ISO_8859_1);
        int streamStart = text.indexOf("\nstream\n") + "\nstream\n".length();
        pdf[streamStart] ^= (byte) 0xFF;
        for (int i = 60; i < 100 && streamStart + i < pdf.length; i++) {
            pdf[streamStart + i] = (byte) 0xFF;
        }
        Path file = dir.resolve("sx03.pdf");
        Files.write(file, pdf);
        assertThrows(PdfCorruptException.class, () -> PdfDocument.open(file));
    }
}
