package stirling.software.jpdfium;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.exception.PdfCorruptException;
import stirling.software.jpdfium.text.PdfTextExtractor;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.DeflaterOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * rp01: page-tree/catalog synthesis when the catalog is lost, corrupt, or only
 * present inside an object stream (ObjStm), probed against synthetic
 * killer527-style corruption mutators built in-code (no binary fixtures).
 *
 * <p>Fixture trio (after xberg/xberg {@code xref_recovery_orphan_pages}):
 * catalog lost but the {@code /Type /Pages} root survives; catalog and pages
 * root both lost (orphan {@code /Type /Page} objects); pages packed in an
 * ObjStm. Plus an ObjStm-only catalog and a corrupt-catalog mutator, an
 * inherited-attributes variant, a clean-PDF control, and a junk control.
 */
class PdfSalvageCatalogTest {

    @TempDir Path dir;

    private static final String CONTENT_1 = "BT /F1 24 Tf 100 700 Td (ALPHA-page-one) Tj ET\n";
    private static final String CONTENT_2 = "BT /F1 24 Tf 100 700 Td (BRAVO-page-two) Tj ET\n";
    private static final String FONT = "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>";

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static String pageBody(int contents, boolean selfContained) {
        String inherited = selfContained
                ? "/MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> "
                : "";
        return "<< /Type /Page /Parent 2 0 R " + inherited
                + "/Contents " + contents + " 0 R >>";
    }

    private static String pagesBody(boolean carriesInherited) {
        String inherited = carriesInherited
                ? "/MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> "
                : "";
        return "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 " + inherited + ">>";
    }

    private static final String CATALOG = "<< /Type /Catalog /Pages 2 0 R >>";

    /** Objects in tail-truncation layout: font/contents/pages first, Pages root then Catalog last. */
    private static class Layout {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final int[] offsets = new int[16];

        Layout() {
            write("%PDF-1.7\n%\u00e2\u00e3\u00cf\u00d3\n");
        }

        void write(String text) {
            out.writeBytes(bytes(text));
        }

        void obj(int num, String body) {
            offsets[num] = out.size();
            write(num + " 0 obj\n" + body + "\nendobj\n");
        }

        void streamObj(int num, String content) {
            offsets[num] = out.size();
            write(num + " 0 obj\n<< /Length " + bytes(content).length + " >>\nstream\n"
                    + content + "endstream\nendobj\n");
        }

        int mark() {
            return out.size();
        }

        void truncateTo(int at) {
            byte[] all = out.toByteArray();
            out.reset();
            out.writeBytes(Arrays.copyOf(all, at));
        }

        void finishXref(int maxObj, String rootRef) {
            int xref = out.size();
            StringBuilder tail = new StringBuilder("xref\n0 " + (maxObj + 1)
                    + "\n0000000000 65535 f \n");
            for (int n = 1; n <= maxObj; n++) {
                tail.append(String.format("%010d 00000 n \n", offsets[n]));
            }
            tail.append("trailer\n<< /Size " + (maxObj + 1) + " /Root " + rootRef
                    + " >>\nstartxref\n").append(xref).append("\n%%EOF\n");
            write(tail.toString());
        }

        byte[] done() {
            return out.toByteArray();
        }
    }

    private Layout tailLayout(boolean pageSelfContained, boolean pagesCarriesInherited) {
        Layout l = new Layout();
        l.obj(5, FONT);
        l.streamObj(6, CONTENT_1);
        l.streamObj(7, CONTENT_2);
        l.obj(3, pageBody(6, pageSelfContained));
        l.obj(4, pageBody(7, pageSelfContained));
        return l;
    }

    /** Clean two-page PDF (control). */
    private static byte[] cleanPdf() {
        Layout l = new Layout();
        l.obj(5, FONT);
        l.streamObj(6, CONTENT_1);
        l.streamObj(7, CONTENT_2);
        l.obj(3, pageBody(6, true));
        l.obj(4, pageBody(7, true));
        l.obj(2, pagesBody(false));
        l.obj(1, CATALOG);
        l.finishXref(7, "1 0 R");
        return l.done();
    }

    /** Mutator: no catalog at all, but the /Type /Pages root (obj 2) survives the tail cut. */
    private byte[] catalogLostPagesRootSurvives() {
        Layout l = tailLayout(true, false);
        l.obj(2, pagesBody(false));
        int catalogAt = l.mark();
        l.obj(1, CATALOG);
        l.finishXref(7, "1 0 R");
        l.truncateTo(catalogAt);
        return l.done();
    }

    /** Mutator: catalog and pages root both chopped; only orphan /Type /Page objects remain. */
    private byte[] orphanPages() {
        Layout l = tailLayout(true, false);
        int pagesAt = l.mark();
        l.obj(2, pagesBody(false));
        l.obj(1, CATALOG);
        l.finishXref(7, "1 0 R");
        l.truncateTo(pagesAt);
        return l.done();
    }

    /**
     * Mutator: orphan pages rely on attributes inherited from the (lost) Pages
     * root, which carries /MediaBox and /Resources. Synthesis must carry those
     * entries onto the synthesised Pages node or the pages have no size/resources.
     */
    private byte[] orphanPagesWithInheritedAttrs() {
        Layout l = tailLayout(false, true);
        int pagesAt = l.mark();
        l.obj(2, pagesBody(true));
        l.obj(1, CATALOG);
        l.finishXref(7, "1 0 R");
        l.truncateTo(pagesAt);
        return l.done();
    }

    /**
     * Mutator: catalog, pages root and both page dictionaries exist ONLY inside
     * a FlateDecode object stream; there is no xref section at all. A raw scan
     * for {@code N G obj} sees only the font and the content streams.
     */
    private static byte[] objStmOnlyCatalog() throws Exception {
        Layout l = new Layout();
        l.obj(5, FONT);
        l.streamObj(6, CONTENT_1);
        l.streamObj(7, CONTENT_2);

        String[] bodies = {
            CATALOG,
            pagesBody(false),
            pageBody(6, true),
            pageBody(7, true),
        };
        StringBuilder header = new StringBuilder();
        ByteArrayOutputStream bodyOut = new ByteArrayOutputStream();
        int off = 0;
        for (int i = 0; i < bodies.length; i++) {
            header.append(i + 1).append(' ').append(off).append(' ');
            bodyOut.writeBytes(bytes(bodies[i]));
            bodyOut.write(' ');
            off += bytes(bodies[i]).length + 1;
        }
        byte[] plain = bytes(header.toString()).length == 0
                ? null
                : concat(bytes(header.toString()), bodyOut.toByteArray());
        int first = bytes(header.toString()).length;

        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (DeflaterOutputStream deflater = new DeflaterOutputStream(compressed)) {
            deflater.write(plain);
        }
        l.offsets[8] = l.mark();
        l.write("8 0 obj\n<< /Type /ObjStm /N 4 /First " + first + " /Length "
                + compressed.size() + " /Filter /FlateDecode >>\nstream\n");
        l.out.writeBytes(compressed.toByteArray());
        l.write("\nendstream\nendobj\n");
        // No xref, no trailer: the ObjStm is the only place the catalog lives.
        return l.done();
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    /** Mutator: catalog present but its /Pages entry points at a nonexistent object; trailer keyword also broken. */
    private static byte[] corruptCatalog() {
        String text = new String(cleanPdf(), StandardCharsets.ISO_8859_1)
                .replace("/Pages 2 0 R", "/Pages 99 0 R")
                .replace("\ntrailer\n", "\ntrailex\n");
        return bytes(text);
    }

    private Path writePdf(String name, byte[] data) throws Exception {
        Path file = dir.resolve(name);
        Files.write(file, data);
        return file;
    }

    private static void assertBothPages(PdfDocument doc) {
        assertEquals(2, doc.pageCount(), "pageCount");
        // Text extraction may break after the hyphen; assert on the fragments.
        String p1 = PdfTextExtractor.extractPage(doc, 0).plainText();
        String p2 = PdfTextExtractor.extractPage(doc, 1).plainText();
        assertTrue(p1.contains("ALPHA") && p1.contains("page-one"), p1);
        assertTrue(p2.contains("BRAVO") && p2.contains("page-two"), p2);
    }

    @Test
    void cleanPdfIsUnchanged() throws Exception {
        byte[] data = cleanPdf();
        try (PdfDocument doc = PdfDocument.open(data)) {
            assertBothPages(doc);
            assertArrayEquals(data, doc.sourceBytes(), "clean open must not be rebuilt");
        }
        try (PdfDocument doc = PdfDocument.open(writePdf("clean.pdf", data))) {
            assertBothPages(doc);
        }
    }

    @Test
    void catalogLostButPagesRootSurvivesIsRecovered() throws Exception {
        byte[] data = catalogLostPagesRootSurvives();
        try (PdfDocument doc = PdfDocument.open(data)) {
            assertBothPages(doc);
        }
        try (PdfDocument doc = PdfDocument.open(writePdf("catalog-lost.pdf", data))) {
            assertBothPages(doc);
        }
    }

    @Test
    void orphanPagesWithNoPagesRootAreRecoveredInOrder() throws Exception {
        byte[] data = orphanPages();
        try (PdfDocument doc = PdfDocument.open(data)) {
            assertBothPages(doc);
        }
        try (PdfDocument doc = PdfDocument.open(writePdf("orphans.pdf", data))) {
            assertBothPages(doc);
        }
    }

    @Test
    void orphanPagesInheritingFromLostPagesRootAreRecovered() throws Exception {
        byte[] data = orphanPagesWithInheritedAttrs();
        try (PdfDocument doc = PdfDocument.open(data)) {
            assertBothPages(doc);
        }
    }

    @Test
    void catalogOnlyInsideObjStmIsRecovered() throws Exception {
        byte[] data = objStmOnlyCatalog();
        assertFalse(new String(data, StandardCharsets.ISO_8859_1).contains("/Type /Catalog"),
                "fixture must hide the catalog inside the ObjStm");
        try (PdfDocument doc = PdfDocument.open(data)) {
            assertBothPages(doc);
        }
        try (PdfDocument doc = PdfDocument.open(writePdf("objstm-catalog.pdf", data))) {
            assertBothPages(doc);
        }
    }

    @Test
    void corruptCatalogPagesRefIsRecoveredFromPageObjects() throws Exception {
        byte[] data = corruptCatalog();
        try (PdfDocument doc = PdfDocument.open(data)) {
            assertBothPages(doc);
        }
        try (PdfDocument doc = PdfDocument.open(writePdf("corrupt-catalog.pdf", data))) {
            assertBothPages(doc);
        }
    }

    @Test
    void junkWithNoPagesStillFailsAsCorrupt() throws Exception {
        Path file = writePdf("junk.pdf",
                bytes("this is not a pdf at all, just junk text"));
        assertThrows(PdfCorruptException.class, () -> PdfDocument.open(file));
        assertThrows(PdfCorruptException.class,
                () -> PdfDocument.open(bytes("this is not a pdf at all, just junk text")));
    }
}
