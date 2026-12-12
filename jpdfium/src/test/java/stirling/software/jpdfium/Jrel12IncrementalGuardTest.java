package stirling.software.jpdfium;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import stirling.software.jpdfium.doc.PdfSecurity;
import stirling.software.jpdfium.exception.RedactedSaveException;
import stirling.software.jpdfium.model.FlattenMode;
import stirling.software.jpdfium.model.Rect;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * jrel12: incremental saves append a revision over the retained open-time
 * bytes, so content removed in place (flatten, convert-to-image, attachment
 * deletion, security stripping) would remain recoverable from the result.
 * Those paths must refuse incremental saves like content redaction does.
 * Fixtures are synthesised here (no binary resources needed).
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class Jrel12IncrementalGuardTest {

    // Object numbers (1-based, in array order).
    private static final int FILESPEC = 11;

    private static String stream(String extra, String body) {
        return "<< /Length " + body.getBytes(StandardCharsets.ISO_8859_1).length + " " + extra
                + " >>\nstream\n" + body + "\nendstream";
    }

    /** Minimal rich PDF: text page, widget field, FreeText annot, embedded file. */
    private static byte[] richPdf() {
        String attach = "ATTACH-CONTENT-XYZ";
        List<String> objs = new ArrayList<>();
        objs.add("<< /Type /Catalog /Pages 2 0 R /AcroForm 8 0 R /Names 9 0 R >>");
        objs.add("<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 612 792] >>");
        objs.add("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources 4 0 R "
                + "/Contents 5 0 R /Annots [13 0 R 15 0 R] >>");
        objs.add("<< /Font << /F1 6 0 R >> /ProcSet [/PDF /Text] >>");
        objs.add(stream("", "BT /F1 24 Tf 72 700 Td (ORIGINAL-PAGE) Tj ET\n"));
        objs.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>");
        objs.add("<< /Title (BaseTitle) /Author (Ann A) >>");
        objs.add("<< /Fields [13 0 R] /DA (/F1 12 Tf 0 g) /DR << /Font << /F1 6 0 R >> >> >>");
        objs.add("<< /EmbeddedFiles 10 0 R >>");
        objs.add("<< /Names [(note.txt) 11 0 R] >>");
        objs.add("<< /Type /Filespec /F (note.txt) /EF << /F 12 0 R >> >>");
        objs.add(stream("/Type /EmbeddedFile /Params << /Size " + attach.length() + " >>", attach));
        objs.add("<< /Type /Annot /Subtype /Widget /FT /Tx /T (FieldOne) /V (FIELDVAL-XYZ) "
                + "/Rect [72 600 320 632] /F 4 /DA (/F1 12 Tf 0 g) /AP << /N 14 0 R >> /P 3 0 R >>");
        objs.add(stream("/Type /XObject /Subtype /Form /BBox [0 0 248 32] /Matrix [1 0 0 1 0 0]",
                "BT /F1 12 Tf 4 4 Td (FIELDVAL-XYZ) Tj ET\n"));
        objs.add("<< /Type /Annot /Subtype /FreeText /Rect [72 480 420 540] "
                + "/Contents (DELETEME-FREETEXT-XYZ) /DA (/F1 12 Tf 0 g) /AP << /N 16 0 R >> /F 4 >>");
        objs.add(stream("/Type /XObject /Subtype /Form /BBox [0 0 348 60] /Matrix [1 0 0 1 0 0]",
                "BT /F1 12 Tf 4 20 Td (DELETEME-FREETEXT-XYZ) Tj ET\n"));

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
          .append(" /Root 1 0 R /Info 7 0 R >>\nstartxref\n").append(xrefStart).append("\n%%EOF\n");
        return sb.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    /** Rich PDF with the filespec object's xref offset shifted into its body. */
    private static byte[] damagedFilespecPdf() {
        byte[] data = richPdf();
        String text = new String(data, StandardCharsets.ISO_8859_1);
        int xref = text.indexOf("\nxref\n");
        int entries = text.indexOf('\n', text.indexOf('\n', xref + 1) + 1) + 1;
        int pos = entries + FILESPEC * 20;
        int off = Integer.parseInt(text.substring(pos, pos + 10));
        String corrupted = String.format("%010d", off + 9);
        byte[] out = data.clone();
        System.arraycopy(corrupted.getBytes(StandardCharsets.ISO_8859_1), 0, out, pos, 10);
        return out;
    }

    @Test
    void flattenAnnotationsRefusesIncremental() throws Exception {
        try (PdfDocument doc = PdfDocument.open(richPdf())) {
            doc.flatten(FlattenMode.ANNOTATIONS);
            assertThrows(RedactedSaveException.class, doc::saveBytesIncremental);
            byte[] full = doc.saveBytes();
            try (PdfDocument reopened = PdfDocument.open(full);
                 PdfPage page = reopened.page(0)) {
                assertEquals(0, page.annotations().size(), "full save must drop flattened annots");
            }
        }
    }

    @Test
    void pageFlattenRefusesIncremental() throws Exception {
        try (PdfDocument doc = PdfDocument.open(richPdf())) {
            try (PdfPage page = doc.page(0)) {
                page.flatten();
            }
            assertThrows(RedactedSaveException.class, doc::saveBytesIncremental);
        }
    }

    @Test
    void convertToImageRefusesIncremental() throws Exception {
        try (PdfDocument doc = PdfDocument.open(richPdf())) {
            doc.convertPageToImage(0, 72);
            assertThrows(RedactedSaveException.class, doc::saveBytesIncremental);
            byte[] full = doc.saveBytes();
            assertTrue(full.length > 0);
        }
    }

    @Test
    void deleteAttachmentRefusesIncremental() throws Exception {
        try (PdfDocument doc = PdfDocument.open(richPdf())) {
            assertTrue(doc.deleteAttachment(0));
            assertThrows(RedactedSaveException.class, doc::saveBytesIncremental);
            assertEquals(0, doc.attachments().size());
        }
    }

    @Test
    void securityStrippingRefusesIncremental() throws Exception {
        try (PdfDocument doc = PdfDocument.open(richPdf())) {
            PdfSecurity.builder().removeLinks(true).removeComments(true).build().execute(doc);
            // FreeText is a comment-class annot: stripping removed content in place.
            assertThrows(RedactedSaveException.class, doc::saveBytesIncremental);
        }
    }

    @Test
    void metadataEditStillAllowsIncremental() throws Exception {
        try (PdfDocument doc = PdfDocument.open(richPdf())) {
            doc.setMetadata("Title", "EDITED-TITLE-XYZ");
            byte[] incr = assertDoesNotThrow(doc::saveBytesIncremental);
            try (PdfDocument reopened = PdfDocument.open(incr)) {
                assertEquals("EDITED-TITLE-XYZ",
                        reopened.metadata("Title").orElse("?"));
            }
        }
    }

    @Test
    void cropStillAllowsIncremental() throws Exception {
        try (PdfDocument doc = PdfDocument.open(richPdf())) {
            doc.cropPage(0, new Rect(10, 10, 500, 700));
            assertDoesNotThrow(doc::saveBytesIncremental);
        }
    }

    @Test
    void docFullFlattenAllowsIncrementalAgain() throws Exception {
        // Whole-document FULL flatten ends in a rebuild-clean reload, whose
        // retained bytes no longer contain the removed layer.
        try (PdfDocument doc = PdfDocument.open(richPdf())) {
            doc.flatten(FlattenMode.FULL, 72);
            assertDoesNotThrow(doc::saveBytesIncremental);
        }
    }

    @Test
    void attachmentsListSkipsDamagedFilespec() throws Exception {
        try (PdfDocument doc = PdfDocument.open(damagedFilespecPdf())) {
            // PDFium counts the entry but cannot materialise the filespec;
            // listing must not throw IndexOutOfBoundsException.
            assertDoesNotThrow(doc::attachments);
        }
    }
}
