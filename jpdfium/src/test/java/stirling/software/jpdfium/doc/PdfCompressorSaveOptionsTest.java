package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.PdfDocument;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.Deflater;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Save-option plumbing for the qpdf pass behind compression: the PDF/A-1
 * branch must run (not die on an all-bits-set flags value), the
 * preserve-unreferenced flag must actually control garbage collection, and
 * object-stream generation must be selectable. Synthetic documents only.
 */
class PdfCompressorSaveOptionsTest {

    private static byte[] synth(int pages, String content, int orphans, boolean pdfa1)
            throws IOException {
        return synth(pages, content, orphans, pdfa1, false);
    }

    private static byte[] synth(int pages, String content, int orphans, boolean pdfa1,
            boolean flateLevel1) throws IOException {
        int font = 3;
        int cur = 4;
        List<int[]> pageObjs = new ArrayList<>();
        for (int i = 0; i < pages; i++) {
            pageObjs.add(new int[] {cur++, cur++});
        }
        int metaNum = pdfa1 ? cur++ : -1;
        int orphanStart = cur;
        cur += orphans;
        int total = cur - 1;
        List<byte[]> objs = new ArrayList<>();
        for (int i = 0; i < total; i++) {
            objs.add(null);
        }
        StringBuilder kids = new StringBuilder();
        for (int[] pc : pageObjs) {
            kids.append(pc[0]).append(" 0 R ");
        }
        String metaRef = pdfa1 ? "/Metadata " + metaNum + " 0 R" : "";
        objs.set(0, ("<</Type/Catalog/Pages 2 0 R" + metaRef + ">>")
                .getBytes(StandardCharsets.ISO_8859_1));
        objs.set(1, ("<</Type/Pages/Kids[" + kids + "]/Count " + pages + ">>")
                .getBytes(StandardCharsets.ISO_8859_1));
        objs.set(font - 1, ("<</Type/Font/Subtype/Type1/BaseFont/Helvetica"
                + "/Encoding/WinAnsiEncoding>>").getBytes(StandardCharsets.ISO_8859_1));
        byte[] contentBytes = content.getBytes(StandardCharsets.ISO_8859_1);
        String streamFilter = "";
        if (flateLevel1) {
            Deflater deflater = new Deflater(Deflater.BEST_SPEED);
            deflater.setInput(contentBytes);
            deflater.finish();
            byte[] buf = new byte[contentBytes.length + 1024];
            int n = deflater.deflate(buf);
            deflater.end();
            contentBytes = java.util.Arrays.copyOf(buf, n);
            streamFilter = "/Filter/FlateDecode";
        }
        for (int[] pc : pageObjs) {
            objs.set(pc[0] - 1, ("<</Type/Page/Parent 2 0 R/MediaBox[0 0 595 842]/Contents "
                    + pc[1] + " 0 R/Resources<</Font<</F1 3 0 R>>>>>>")
                    .getBytes(StandardCharsets.ISO_8859_1));
            ByteArrayOutputStream stream = new ByteArrayOutputStream();
            stream.write(("<</Length " + contentBytes.length + streamFilter + ">>\nstream\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            stream.write(contentBytes);
            stream.write("\nendstream".getBytes(StandardCharsets.ISO_8859_1));
            objs.set(pc[1] - 1, stream.toByteArray());
        }
        if (pdfa1) {
            String xmp = "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF "
                    + "xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">"
                    + "<rdf:Description rdf:about=\"\" "
                    + "xmlns:pdfaid=\"http://www.aiim.org/pdfa/ns/id/\">"
                    + "<pdfaid:part>1</pdfaid:part><pdfaid:conformance>B</pdfaid:conformance>"
                    + "</rdf:Description></rdf:RDF></x:xmpmeta>";
            objs.set(metaNum - 1, ("<</Type/Metadata/Subtype/XML/Length " + xmp.length()
                    + ">>\nstream\n" + xmp + "\nendstream")
                    .getBytes(StandardCharsets.ISO_8859_1));
        }
        String orphan = "ORPHANPAYLOADAUDIT" + "X".repeat(2000);
        for (int i = 0; i < orphans; i++) {
            objs.set(orphanStart - 1 + i, ("(" + orphan + i + ")")
                    .getBytes(StandardCharsets.ISO_8859_1));
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("%PDF-1.4\n".getBytes(StandardCharsets.ISO_8859_1));
        long[] offsets = new long[total + 1];
        for (int i = 1; i <= total; i++) {
            offsets[i] = out.size();
            out.write((i + " 0 obj\n").getBytes(StandardCharsets.ISO_8859_1));
            out.write(objs.get(i - 1));
            out.write("\nendobj\n".getBytes(StandardCharsets.ISO_8859_1));
        }
        long xref = out.size();
        StringBuilder trailer = new StringBuilder("xref\n0 " + (total + 1) + "\n"
                + "0000000000 65535 f \n");
        for (int i = 1; i <= total; i++) {
            trailer.append(String.format("%010d 00000 n \n", offsets[i]));
        }
        trailer.append("trailer\n<</Size ").append(total + 1)
                .append("/Root 1 0 R>>\nstartxref\n").append(xref).append("\n%%EOF\n");
        out.write(trailer.toString().getBytes(StandardCharsets.ISO_8859_1));
        return out.toByteArray();
    }

    private static boolean contains(byte[] bytes, String needle) {
        byte[] n = needle.getBytes(StandardCharsets.ISO_8859_1);
        outer:
        for (int i = 0; i + n.length <= bytes.length; i++) {
            for (int j = 0; j < n.length; j++) {
                if (bytes[i + j] != n[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    @Test
    void pdfA1StreamPassRunsAndShrinksUncompressedStreams() throws Exception {
        assumeTrue(PdfOptimizer.isSupported(), "requires the native qpdf backend");
        // Content pre-flated at level 1: PDFium's full save passes existing
        // Flate streams through essentially unchanged, so only a working
        // qpdf level-9 recompress pass shrinks it (measured 14,178 -> 3,271).
        StringBuilder content = new StringBuilder("BT /F1 10 Tf 72 750 Td ");
        for (int i = 0; i < 4000; i++) {
            content.append("(line ").append(i % 50)
                    .append(" repeated audit text ").append(i % 7)
                    .append(") Tj 0 -12 Td ");
        }
        content.append("ET");
        byte[] synth = synth(1, content.toString(), 0, true, true);
        int pdfiumFullSize;
        PdfCompressor.CompressResultWithBytes out;
        try (PdfDocument doc = PdfDocument.open(synth)) {
            pdfiumFullSize = doc.saveBytes().length;
            out = PdfCompressor.compress(doc, CompressOptions.builder()
                    .optimizeStreams(true).removeUnusedObjects(true).build());
        }
        assertTrue(out.bytes().length < pdfiumFullSize / 2,
                "PDF/A-1 qpdf pass must shrink uncompressed streams: "
                        + out.bytes().length + " vs PDFium full save " + pdfiumFullSize
                        + " warnings=" + out.result().warnings());
        assertTrue(out.result().actions().stream()
                        .anyMatch(a -> a.contains("object streams preserved for PDF/A-1")),
                "the PDF/A-1 stream action must be reported: " + out.result().actions());
        assertFalse(contains(out.bytes(), "/ObjStm"),
                "PDF/A-1 output must not contain object streams");
        try (PdfDocument reopened = PdfDocument.open(out.bytes())) {
            assertEquals(1, reopened.pageCount());
        }
    }

    @Test
    void preserveUnreferencedFlagControlsGarbageCollection() throws Exception {
        assumeTrue(PdfOptimizer.isSupported(), "requires the native qpdf backend");
        byte[] synth = synth(2, "BT /F1 12 Tf 72 750 Td (Audit) Tj ET", 5, false);
        byte[] collected = PdfOptimizer.optimize(synth, 0, PdfOptimizer.DEFAULT,
                PdfOptimizer.OBJECT_STREAMS_DISABLE, PdfOptimizer.DEFAULT,
                PdfOptimizer.DEFAULT);
        byte[] preserved = PdfOptimizer.optimize(synth, PdfOptimizer.PRESERVE_UNREFERENCED,
                PdfOptimizer.DEFAULT, PdfOptimizer.OBJECT_STREAMS_DISABLE,
                PdfOptimizer.DEFAULT, PdfOptimizer.DEFAULT);
        assertNotNull(collected);
        assertNotNull(preserved);
        assertFalse(contains(collected, "ORPHANPAYLOADAUDIT"),
                "without the preserve flag qpdf must drop unreferenced objects");
        assertTrue(contains(preserved, "ORPHANPAYLOADAUDIT"),
                "PRESERVE_UNREFERENCED must keep unreferenced objects");
        assertTrue(preserved.length > collected.length);
    }

    @Test
    void objectStreamGenerationIsSelectableAndShrinksManySmallObjects() throws Exception {
        assumeTrue(PdfOptimizer.isSupported(), "requires the native qpdf backend");
        byte[] synth = synth(60, "BT /F1 12 Tf 72 750 Td (Audit) Tj ET", 0, false);
        byte[] disabled = PdfOptimizer.optimize(synth, 0, PdfOptimizer.DEFAULT,
                PdfOptimizer.OBJECT_STREAMS_DISABLE, PdfOptimizer.DEFAULT,
                PdfOptimizer.DEFAULT);
        byte[] generated = PdfOptimizer.optimize(synth, 0, PdfOptimizer.DEFAULT,
                PdfOptimizer.OBJECT_STREAMS_GENERATE, PdfOptimizer.DEFAULT,
                PdfOptimizer.DEFAULT);
        assertNotNull(disabled);
        assertNotNull(generated);
        assertFalse(contains(disabled, "/ObjStm"));
        assertTrue(contains(generated, "/ObjStm"),
                "OBJECT_STREAMS_GENERATE must emit object streams");
        assertTrue(generated.length < disabled.length,
                "generated object streams must shrink a many-object document");
    }
}
