package stirling.software.jpdfium;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.text.PdfTextExtractor;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.Deflater;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * LX05 "can't find object" shapes (synthesised by the LX05 probe generator):
 * a structural object (catalog, /Pages node, or a page leaf) removed from the
 * file or lied about in the xref table. The native parser either fails to
 * open, opens with zero pages, or counts a page it cannot open; the scan
 * rebuild synthesises the missing structure (or prunes the dangling kid) so
 * the result is an honest document. Each cured shape fails against the
 * unpatched behaviour (open failure, 0 pages, or a counted page that throws
 * on open).
 */
class PdfSalvageSynthTest {

    @TempDir Path dir;

    private static final String CONTENT_1 = "BT /F1 24 Tf 100 700 Td (PAGEONE) Tj ET";
    private static final String CONTENT_2 = "BT /F1 24 Tf 100 700 Td (PAGETWO) Tj ET";
    private static final String XMP =
            "<x:xmpmeta xmlns:x='adobe:ns:meta/'><rdf:RDF xmlns:rdf='http://www.w3.org/1999/02/22-rdf-syntax-ns#'/></x:xmpmeta>";

    private static String streamObject(String dictExtra, String data) {
        return "<< " + dictExtra + " /Length "
                + data.getBytes(StandardCharsets.ISO_8859_1).length + " >>\nstream\n" + data + "\nendstream";
    }

    private static Map<Integer, String> baseObjects() {
        Map<Integer, String> objs = new TreeMap<>();
        objs.put(1, "<< /Type /Catalog /Pages 2 0 R /Metadata 10 0 R >>");
        objs.put(2, "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 /MediaBox [0 0 612 792] >>");
        objs.put(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources 5 0 R /Contents 6 0 R >>");
        objs.put(4, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources 5 0 R /Contents 7 0 R >>");
        objs.put(5, "<< /Font << /F1 8 0 R >> >>");
        objs.put(6, streamObject("", CONTENT_1));
        objs.put(7, streamObject("", CONTENT_2));
        objs.put(8, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>");
        objs.put(9, "<< /Title (LX05Title) /Author (LX05Author) /Creator (LX05Gen) >>");
        objs.put(10, streamObject("/Type /Metadata /Subtype /XML", XMP));
        return objs;
    }

    /**
     * Classic-xref file; {@code omit} bodies are not written (xref entry free),
     * {@code xrefAt} entries point at another object's offset (the lie).
     */
    private static byte[] build(Set<Integer> omit, Map<Integer, Integer> xrefAt) {
        Map<Integer, String> objs = baseObjects();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, "%PDF-1.4\n%\u00e2\u00e3\u00cf\u00d3\n");
        Map<Integer, Integer> offsets = new TreeMap<>();
        for (Map.Entry<Integer, String> e : objs.entrySet()) {
            if (omit.contains(e.getKey())) {
                continue;
            }
            offsets.put(e.getKey(), out.size());
            write(out, e.getKey() + " 0 obj\n" + e.getValue() + "\nendobj\n");
        }
        int xrefPos = out.size();
        int maxn = 10;
        StringBuilder tail = new StringBuilder("xref\n0 " + (maxn + 1) + "\n0000000000 65535 f \n");
        for (int n = 1; n <= maxn; n++) {
            if (omit.contains(n) || !offsets.containsKey(n) && !xrefAt.containsKey(n)) {
                tail.append("0000000000 65535 f \n");
            } else if (xrefAt.containsKey(n)) {
                tail.append(String.format("%010d 00000 n \n", offsets.get(xrefAt.get(n))));
            } else {
                tail.append(String.format("%010d 00000 n \n", offsets.get(n)));
            }
        }
        tail.append("trailer\n<< /Size ").append(maxn + 1)
                .append(" /Root 1 0 R /Info 9 0 R >>\nstartxref\n").append(xrefPos).append("\n%%EOF\n");
        write(out, tail.toString());
        return out.toByteArray();
    }

    /** v14: page 2 exists only as a type-2 xref-stream entry in absent ObjStm 20. */
    private static byte[] buildXrefStreamMissingObjStm() {
        Map<Integer, String> objs = baseObjects();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, "%PDF-1.5\n%\u00e2\u00e3\u00cf\u00d3\n");
        Map<Integer, Integer> offsets = new TreeMap<>();
        for (Map.Entry<Integer, String> e : objs.entrySet()) {
            if (e.getKey() == 4) {
                continue;
            }
            offsets.put(e.getKey(), out.size());
            write(out, e.getKey() + " 0 obj\n" + e.getValue() + "\nendobj\n");
        }
        int xrefOffset = out.size();
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        for (int n = 0; n < 22; n++) {
            int type;
            int f2;
            int f3;
            if (n == 4) {
                type = 2; f2 = 20; f3 = 0;
            } else if (n == 21) {
                type = 1; f2 = xrefOffset; f3 = 0;
            } else if (offsets.containsKey(n)) {
                type = 1; f2 = offsets.get(n); f3 = 0;
            } else {
                type = 0; f2 = 0; f3 = 65535;
            }
            raw.write(type);
            raw.writeBytes(bytes4(f2));
            raw.writeBytes(bytes2(f3));
        }
        Deflater deflater = new Deflater();
        deflater.setInput(raw.toByteArray());
        deflater.finish();
        ByteArrayOutputStream comp = new ByteArrayOutputStream();
        byte[] buf = new byte[256];
        while (!deflater.finished()) {
            comp.write(buf, 0, deflater.deflate(buf));
        }
        deflater.end();
        byte[] compBytes = comp.toByteArray();
        write(out, "21 0 obj\n<< /Type /XRef /Size 22 /Root 1 0 R /Info 9 0 R /W [1 4 2] /Index [0 22] /Length "
                + compBytes.length + " /Filter /FlateDecode >>\nstream\n");
        out.writeBytes(compBytes);
        write(out, "\nendstream\nendobj\nstartxref\n" + xrefOffset + "\n%%EOF\n");
        return out.toByteArray();
    }

    private static byte[] bytes4(int v) {
        return new byte[] {(byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v};
    }

    private static byte[] bytes2(int v) {
        return new byte[] {(byte) (v >>> 8), (byte) v};
    }

    private static void write(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static String pageText(PdfDocument doc, int page) {
        assertTrue(page < doc.pageCount(), "page " + page + " of " + doc.pageCount());
        try (PdfPage opened = doc.page(page)) {
            assertTrue(opened != null, "page-open returned null");
            return PdfTextExtractor.extractPage(doc, page).plainText();
        }
    }

    private static void assertTitleKept(PdfDocument doc) {
        assertEquals("LX05Title", doc.metadata("Title").orElse("<none>"));
    }

    @Test
    void controlOpensTwoPagesWithTitle() {
        try (PdfDocument doc = PdfDocument.open(build(Set.of(), Map.of()))) {
            assertEquals(2, doc.pageCount());
            assertTrue(pageText(doc, 0).contains("PAGEONE"));
            assertTrue(pageText(doc, 1).contains("PAGETWO"));
            assertTitleKept(doc);
        }
    }

    /** v01: catalog body absent, xref free. Unpatched: open fails corrupt. */
    @Test
    void rootMissingCatalogIsSynthesised() throws Exception {
        byte[] data = build(Set.of(1), Map.of());
        try (PdfDocument doc = PdfDocument.open(data)) {
            assertEquals(2, doc.pageCount());
            assertTrue(pageText(doc, 0).contains("PAGEONE"));
            assertTrue(pageText(doc, 1).contains("PAGETWO"));
            assertTitleKept(doc);
        }
        Path file = dir.resolve("v01.pdf");
        Files.write(file, data);
        try (PdfDocument doc = PdfDocument.open(file)) {
            assertEquals(2, doc.pageCount());
            assertTrue(pageText(doc, 1).contains("PAGETWO"));
        }
    }

    /** v06: /Pages node absent. Unpatched: opens successfully with 0 pages. */
    @Test
    void pagesNodeMissingIsSynthesisedFromPageLeaves() {
        try (PdfDocument doc = PdfDocument.open(build(Set.of(2), Map.of()))) {
            assertEquals(2, doc.pageCount());
            assertTrue(pageText(doc, 0).contains("PAGEONE"));
            assertTrue(pageText(doc, 1).contains("PAGETWO"));
            assertTitleKept(doc);
        }
    }

    /** v07: second kid absent. Unpatched: counted page 2 throws on page-open. */
    @Test
    void danglingSecondKidIsPrunedToHonestOnePage() {
        try (PdfDocument doc = PdfDocument.open(build(Set.of(4), Map.of()))) {
            assertEquals(1, doc.pageCount());
            assertTrue(pageText(doc, 0).contains("PAGEONE"));
            assertTitleKept(doc);
        }
    }

    /** v14: page 2 only in absent ObjStm (xref-stream type-2 entry). */
    @Test
    void xrefStreamMemberInMissingObjStmIsPrunedToHonestOnePage() {
        try (PdfDocument doc = PdfDocument.open(buildXrefStreamMissingObjStm())) {
            assertEquals(1, doc.pageCount());
            assertTrue(pageText(doc, 0).contains("PAGEONE"));
            assertTitleKept(doc);
        }
    }

    /** v17: kid2 xref offset lies (points at page 1). Unpatched: page-open throws. */
    @Test
    void kidOffsetLieIsRepairedByRebuild() {
        try (PdfDocument doc = PdfDocument.open(build(Set.of(), Map.of(4, 3)))) {
            assertEquals(2, doc.pageCount());
            assertTrue(pageText(doc, 0).contains("PAGEONE"));
            assertTrue(pageText(doc, 1).contains("PAGETWO"));
            assertTitleKept(doc);
        }
    }
}
