package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import stirling.software.jpdfium.doc.SignatureDetails;

/**
 * Incremental-update cross-reference arbitration (sg01): a newer revision
 * wins over an older one even when the newer writer resets generations
 * (rev1 gen 3, rev2 gen 0) while switching xref stream/table form, and a
 * hybrid file's oldest-section /XRefStm stream supplies its stream-only
 * entries. Pre-fix, generation was used as a recency guard, so the older
 * revision shadowed the signing revision: stale REVONE content, no
 * signatures found, and stream-only Info objects missing entirely.
 *
 * <p>Integration-gated: requires the real PDFium native.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class Sg01XrefGenOrderTest {

    private static final String DER_HEX =
            "3003020105" + "00".repeat(59 * 2);
    private static final String BR_PLACEHOLDER = "[0 0000000000 0000000000 0000000000]";

    /** Minimal byte-exact PDF builder for two-revision synth files. */
    private static final class Builder {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final Map<String, Integer> off = new LinkedHashMap<>();

        void raw(String s) {
            out.writeBytes(s.getBytes(StandardCharsets.US_ASCII));
        }

        void raw(byte[] b) {
            out.writeBytes(b);
        }

        int pos() {
            return out.size();
        }

        void obj(String rev, int num, int gen, byte[] body) {
            off.put(rev + ":" + num, pos());
            raw(num + " " + gen + " obj\n");
            raw(body);
            raw("\nendobj\n");
        }

        /** entries: num -> {field2(offset), gen, type} */
        int xrefTable(Map<Integer, int[]> entries, int prev, String rootRef,
                      String infoRef, int size, int xrefStm) {
            int start = pos();
            raw("xref\n");
            List<Integer> nums = new ArrayList<>(entries.keySet());
            nums.sort(null);
            int i = 0;
            while (i < nums.size()) {
                int j = i;
                while (j + 1 < nums.size() && nums.get(j + 1) == nums.get(j) + 1) {
                    j++;
                }
                raw(nums.get(i) + " " + (j - i + 1) + "\n");
                for (int k = i; k <= j; k++) {
                    int[] e = entries.get(nums.get(k));
                    raw(String.format("%010d %05d %c\r\n", e[0], e[1], (char) e[2]));
                }
                i = j + 1;
            }
            StringBuilder tr = new StringBuilder("trailer\n<< /Size " + size + " /Root " + rootRef);
            if (infoRef != null) {
                tr.append(" /Info ").append(infoRef);
            }
            if (prev > 0) {
                tr.append(" /Prev ").append(prev);
            }
            if (xrefStm > 0) {
                tr.append(" /XRefStm ").append(xrefStm);
            }
            tr.append(" >>\n");
            raw(tr.toString());
            raw("startxref\n" + start + "\n%%EOF\n");
            return start;
        }

        /** entries: num -> {field2, field3, type}; stream object itself at streamNum. */
        int xrefStream(String rev, Map<Integer, int[]> entries, int streamNum, int prev,
                       String rootRef, String infoRef, int size) {
            Map<Integer, int[]> all = new TreeMap<>(entries);
            all.put(streamNum, new int[] {0, 0, 1}); // field2 filled below
            List<Integer> nums = new ArrayList<>(all.keySet());
            List<int[]> runs = new ArrayList<>();
            for (int n : nums) {
                if (!runs.isEmpty() && n == runs.get(runs.size() - 1)[1] + 1) {
                    runs.get(runs.size() - 1)[1] = n;
                } else {
                    runs.add(new int[] {n, n});
                }
            }
            StringBuilder idx = new StringBuilder();
            int count = 0;
            for (int[] r : runs) {
                if (idx.length() > 0) {
                    idx.append(' ');
                }
                idx.append(r[0]).append(' ').append(r[1] - r[0] + 1);
                count += r[1] - r[0] + 1;
            }
            int selfOff = pos();
            off.put(rev + ":" + streamNum, selfOff);
            StringBuilder d = new StringBuilder("<< /Type /XRef /Size " + size
                    + " /W [1 4 2] /Index [" + idx + "] /Length " + (count * 7)
                    + " /Root " + rootRef);
            if (infoRef != null) {
                d.append(" /Info ").append(infoRef);
            }
            if (prev > 0) {
                d.append(" /Prev ").append(prev);
            }
            d.append(" >>");
            raw(streamNum + " 0 obj\n");
            raw(d.toString());
            raw("\nstream\n");
            for (int n : nums) {
                int[] e = all.get(n);
                int f2 = n == streamNum ? selfOff : e[0];
                int f3 = n == streamNum ? 0 : e[1];
                int tp = n == streamNum ? 1 : e[2];
                out.write(tp);
                out.write((f2 >>> 24) & 0xff);
                out.write((f2 >>> 16) & 0xff);
                out.write((f2 >>> 8) & 0xff);
                out.write(f2 & 0xff);
                out.write((f3 >>> 8) & 0xff);
                out.write(f3 & 0xff);
            }
            raw("\nendstream\nendobj\n");
            raw("startxref\n" + selfOff + "\n%%EOF\n");
            return selfOff;
        }
    }

    private static String ref(int num, int gen) {
        return num + " " + gen + " R";
    }

    private static byte[] streamBody(String dictExtra, String data) {
        String s = "<< /Length " + data.length() + " " + dictExtra + " >>\nstream\n"
                + data + "\nendstream";
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] content(String token) {
        return streamBody("", "BT /F1 24 Tf 72 720 Td (" + token + ") Tj ET");
    }

    private static void rev1Objects(Builder b, int g) {
        b.obj("1", 1, g, ("<< /Type /Catalog /Pages " + ref(2, g) + " >>")
                .getBytes(StandardCharsets.US_ASCII));
        b.obj("1", 2, g, ("<< /Type /Pages /Kids [" + ref(3, g) + "] /Count 1 >>")
                .getBytes(StandardCharsets.US_ASCII));
        b.obj("1", 3, g, ("<< /Type /Page /Parent " + ref(2, g) + " /Contents " + ref(4, g)
                + " /MediaBox [0 0 612 792] /Resources << /Font << /F1 << /Type /Font"
                + " /Subtype /Type1 /BaseFont /Helvetica >> >> >> >>")
                .getBytes(StandardCharsets.US_ASCII));
        b.obj("1", 4, g, content("REVONE-TOKEN"));
        b.obj("1", 8, g, "<< /Title (TITLE-REVONE) /Author (A1) >>"
                .getBytes(StandardCharsets.US_ASCII));
    }

    private static void rev2SignedObjects(Builder b) {
        // Newer revision: generations reset to 0; unchanged obj2 keeps gen 3.
        b.obj("2", 1, 0, ("<< /Type /Catalog /Pages " + ref(2, 3)
                + " /AcroForm << /Fields [" + ref(7, 0) + "] /SigFlags 3 >> >>")
                .getBytes(StandardCharsets.US_ASCII));
        b.obj("2", 3, 0, ("<< /Type /Page /Parent " + ref(2, 3) + " /Contents " + ref(4, 0)
                + " /Annots [" + ref(7, 0) + "] /MediaBox [0 0 612 792] /Resources << /Font << /F1"
                + " << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> >> >>")
                .getBytes(StandardCharsets.US_ASCII));
        b.obj("2", 4, 0, content("REVTWO-TOKEN"));
        String sig = "<< /Type /Sig /Filter /Adobe.PPKMS /SubFilter /ETSI.CAdES.detached "
                + "/ByteRange " + BR_PLACEHOLDER + " /Contents <" + DER_HEX
                + "> /M (D:20260101000000Z) >>";
        b.obj("2", 5, 0, sig.getBytes(StandardCharsets.US_ASCII));
        b.obj("2", 6, 0, streamBody("/Type /XObject /Subtype /Form /BBox [0 0 0 0]", ""));
        b.obj("2", 7, 0, ("<< /Type /Annot /Subtype /Widget /FT /Sig /F 132"
                + " /Rect [100 100 200 150] /P " + ref(3, 0) + " /T (Signature1) /V " + ref(5, 0)
                + " /AP << /N " + ref(6, 0) + " >> >>").getBytes(StandardCharsets.US_ASCII));
        b.obj("2", 8, 0, "<< /Title (TITLE-REVTWO) /Author (A2) >>"
                .getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] patchByteRange(byte[] data) {
        String s = new String(data, StandardCharsets.ISO_8859_1);
        int hs = s.indexOf("<" + DER_HEX.substring(0, 16));
        int he = hs + 1 + DER_HEX.length() + 1;
        String br = String.format("[0 %010d %010d %010d]", hs, he, data.length - he);
        assertEquals(BR_PLACEHOLDER.length(), br.length());
        int i = s.indexOf(BR_PLACEHOLDER);
        assertTrue(i >= 0);
        s = s.substring(0, i) + br + s.substring(i + BR_PLACEHOLDER.length());
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    /** rev1 xref stream (gen 3), rev2 xref table (gen 0), signed rev2. */
    private static byte[] buildStreamThenTableGenReset() {
        Builder b = new Builder();
        b.raw("%PDF-1.7\n");
        rev1Objects(b, 3);
        Map<Integer, int[]> e1 = new TreeMap<>();
        e1.put(0, new int[] {0, 65535, 0});
        for (int n : List.of(1, 2, 3, 4, 8)) {
            e1.put(n, new int[] {b.off.get("1:" + n), 3, 1});
        }
        int x1 = b.xrefStream("1", e1, 20, 0, ref(1, 3), ref(8, 3), 21);
        rev2SignedObjects(b);
        Map<Integer, int[]> e2 = new TreeMap<>();
        for (int n : List.of(1, 3, 4, 5, 6, 7, 8)) {
            e2.put(n, new int[] {b.off.get("2:" + n), 0, 'n'});
        }
        b.xrefTable(e2, x1, ref(1, 0), ref(8, 0), 21, 0);
        return patchByteRange(b.out.toByteArray());
    }

    /** rev1 xref table (gen 3), rev2 xref stream (gen 0), signed rev2. */
    private static byte[] buildTableThenStreamGenReset() {
        Builder b = new Builder();
        b.raw("%PDF-1.7\n");
        rev1Objects(b, 3);
        Map<Integer, int[]> e1 = new TreeMap<>();
        e1.put(0, new int[] {0, 65535, 'f'});
        for (int n : List.of(1, 2, 3, 4, 8)) {
            e1.put(n, new int[] {b.off.get("1:" + n), 3, 'n'});
        }
        int x1 = b.xrefTable(e1, 0, ref(1, 3), ref(8, 3), 9, 0);
        rev2SignedObjects(b);
        Map<Integer, int[]> e2 = new TreeMap<>();
        for (int n : List.of(1, 3, 4, 5, 6, 7, 8)) {
            e2.put(n, new int[] {b.off.get("2:" + n), 0, 1});
        }
        b.xrefStream("2", e2, 21, x1, ref(1, 0), ref(8, 0), 22);
        return patchByteRange(b.out.toByteArray());
    }

    /** Single-revision hybrid: Info (obj 8) only in the /XRefStm stream. */
    private static byte[] hybridInfoOnlyInStream() {
        Builder b = new Builder();
        b.raw("%PDF-1.7\n");
        rev1Objects(b, 0);
        int infoOff = b.off.get("1:8");
        // /XRefStm stream object 22: one type-1 entry for obj 8.
        int stmOff = b.pos();
        b.off.put("1:22", stmOff);
        byte[] data = new byte[7];
        data[0] = 1;
        data[1] = (byte) (infoOff >>> 24);
        data[2] = (byte) (infoOff >>> 16);
        data[3] = (byte) (infoOff >>> 8);
        data[4] = (byte) infoOff;
        String dict = "<< /Type /XRef /Size 23 /W [1 4 2] /Index [8 1] /Length 7 >>";
        b.raw("22 0 obj\n" + dict + "\nstream\n");
        b.raw(data);
        b.raw("\nendstream\nendobj\n");
        Map<Integer, int[]> e = new TreeMap<>();
        e.put(0, new int[] {0, 65535, 'f'});
        for (int n : List.of(1, 2, 3, 4)) {
            e.put(n, new int[] {b.off.get("1:" + n), 0, 'n'});
        }
        b.xrefTable(e, 0, ref(1, 0), ref(8, 0), 23, stmOff);
        return b.out.toByteArray();
    }

    private static String pageText(PdfDocument doc) throws Exception {
        try (PdfPage p = doc.page(0)) {
            return p.extractText();
        }
    }

    private static void assertGenResetResolvesNewest(byte[] pdf) throws Exception {
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertEquals(1, doc.pageCount());
            assertTrue(pageText(doc).contains("REVTWO-TOKEN"),
                    "newest revision content must win over higher-generation older entry");
            assertEquals("TITLE-REVTWO", doc.metadata("Title").orElse(null));
            assertEquals(2, doc.signatureRevisionCount());
            assertEquals(1, doc.signatureCount(), "signing revision must be visible");
            SignatureDetails d = doc.signatureDetails(0);
            assertTrue(d.signed());
            assertEquals(SignatureDetails.COVERAGE_WHOLE_REVISION, d.coverage());
            assertEquals(1, d.revisionIndex());
            assertTrue(d.revisionChainValid());
        }
    }

    @Test
    void streamThenTableGenResetResolvesNewest() throws Exception {
        assertGenResetResolvesNewest(buildStreamThenTableGenReset());
    }

    @Test
    void tableThenStreamGenResetResolvesNewest() throws Exception {
        assertGenResetResolvesNewest(buildTableThenStreamGenReset());
    }

    @Test
    void hybridInfoOnlyInStreamResolves() throws Exception {
        try (PdfDocument doc = PdfDocument.open(hybridInfoOnlyInStream())) {
            assertEquals("TITLE-REVONE", doc.metadata("Title").orElse(null),
                    "stream-only Info entry of the oldest (only) hybrid section must resolve");
        }
    }

    @Test
    void incrementalAppendAfterEditKeepsNewestAndSignedPrefix() throws Exception {
        byte[] pdf = buildStreamThenTableGenReset();
        byte[] appended;
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            doc.setMetadata("Title", "TITLE-EDITED");
            appended = doc.saveBytesIncremental();
        }
        try (PdfDocument doc = PdfDocument.open(appended)) {
            assertTrue(pageText(doc).contains("REVTWO-TOKEN"));
            assertEquals("TITLE-EDITED", doc.metadata("Title").orElse(null));
            assertEquals(1, doc.signatureCount());
            SignatureDetails d = doc.signatureDetails(0);
            assertEquals(SignatureDetails.COVERAGE_WHOLE_REVISION, d.coverage(),
                    "appending a revision must not disturb the signed prefix");
            assertEquals(1, d.revisionIndex());
        }
    }
}
