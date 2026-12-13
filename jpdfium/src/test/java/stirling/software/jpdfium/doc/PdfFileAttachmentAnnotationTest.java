package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.panama.JpdfiumLib;
import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.io.ByteArrayOutputStream;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.zip.Deflater;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * FileAttachment annotations carry their own embedded file ({@code /FS} +
 * {@code /EF}); catalog embedded files live in the {@code /EmbeddedFiles}
 * name tree. Extraction must cover both, distinctly.
 */
class PdfFileAttachmentAnnotationTest {

    private static final String CATALOG_DATA = "CATALOG-DATA-12345";
    private static final String ANNOT_DATA = "ANNOT-DATA-67890-UNIQUE";
    private static final String SECOND_DATA = "SECOND-ANNOT-FLATE-DATA";

    @BeforeAll
    static void loadNative() {
        NativeLoader.ensureLoaded();
    }

    @Test
    void catalogAttachmentsExcludeAnnotationFilesAndCarryMetadata() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        try (PdfDocument doc = PdfDocument.open(synthPdf())) {
            List<Attachment> catalog = doc.attachments();
            assertEquals(1, catalog.size(), "only the catalog name-tree entry is catalog-level");
            Attachment att = catalog.getFirst();
            assertEquals("catalog.txt", att.name());
            assertArrayEquals(utf8(CATALOG_DATA), att.data());
            assertEquals(Optional.of("catalog desc"), att.description());
            assertEquals(Optional.of("text/plain"), att.subtype());
            assertEquals(Optional.of("Source"), att.afRelationship());
        }
    }

    @Test
    void annotationAttachmentsExtractEfWithMetadata() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        try (PdfDocument doc = PdfDocument.open(synthPdf());
             PdfPage page = doc.page(0)) {
            List<Attachment> annots = PdfAttachments.listFromAnnotations(page.rawHandle());
            assertEquals(List.of("annot-unicode.txt", "onlyF.txt", "noef.txt"),
                    annots.stream().map(Attachment::name).toList());

            Attachment first = annots.get(0);
            assertEquals(0, first.index(), "index is the annotation index");
            assertArrayEquals(utf8(ANNOT_DATA), first.data());
            assertEquals(Optional.of("annot desc"), first.description());
            assertEquals(Optional.of("text/plain"), first.subtype());
            assertEquals(Optional.of("Source"), first.afRelationship());

            Attachment second = annots.get(1);
            assertEquals(1, second.index());
            assertArrayEquals(utf8(SECOND_DATA), second.data(),
                    "FlateDecode EF stream must be decoded");
            assertEquals(Optional.of("second desc"), second.description());
            assertEquals(Optional.empty(), second.afRelationship());

            Attachment noEf = annots.get(2);
            assertEquals(3, noEf.index());
            assertEquals("noef.txt", noEf.name());
            assertFalse(noEf.hasData(), "/FS without /EF has a name but no file data");
            assertEquals(Optional.empty(), noEf.subtype());
        }
    }

    @Test
    void getFromAnnotationEdgeCasesAreEmpty() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        try (PdfDocument doc = PdfDocument.open(synthPdf());
             PdfPage page = doc.page(0)) {
            MemorySegment rawPage = page.rawHandle();
            assertTrue(PdfAttachments.getFromAnnotation(rawPage, 0).isPresent());
            assertTrue(PdfAttachments.getFromAnnotation(rawPage, 2).isEmpty(),
                    "FileAttachment without /FS has no attachment");
            assertTrue(PdfAttachments.getFromAnnotation(rawPage, 4).isEmpty(),
                    "a Text annotation is not a file attachment");
            assertTrue(PdfAttachments.getFromAnnotation(rawPage, 99).isEmpty(),
                    "out-of-range index");
            assertThrowsIndexOutOfBounds(rawPage);
        }
    }

    private static void assertThrowsIndexOutOfBounds(MemorySegment rawPage) {
        try {
            PdfAttachments.addToAnnotation(MemorySegment.NULL, rawPage, 99, "x.txt", utf8("x"));
            throw new AssertionError("expected IndexOutOfBoundsException");
        } catch (IndexOutOfBoundsException expected) {
            // addToAnnotation opens the annotation first, like PdfAnnotations mutators
        }
    }

    @Test
    void addToAnnotationRoundTripsAndStaysOutOfCatalog() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        Path out = Files.createTempFile("fd540-fileannot-", ".pdf");
        try {
            byte[] payload = utf8("ROUNDTRIP-ANNOT-DATA");
            try (PdfDocument doc = PdfDocument.open(synthPdf());
                 PdfPage page = doc.page(0)) {
                MemorySegment rawDoc = JpdfiumLib.docRawHandle(doc.nativeHandle());
                MemorySegment rawPage = page.rawHandle();

                assertFalse(PdfAttachments.addToAnnotation(rawDoc, rawPage, 4, "nope.txt", payload),
                        "a Text annotation cannot carry a file");

                int idx = PdfAnnotations.create(rawPage, AnnotationType.FILE_ATTACHMENT,
                        new Rect(300, 700, 20, 20));
                assertTrue(idx >= 0);
                assertTrue(PdfAttachments.addToAnnotation(rawDoc, rawPage, idx, "roundtrip.txt", payload));
                doc.save(out);
            }

            try (PdfDocument doc = PdfDocument.open(out);
                 PdfPage page = doc.page(0)) {
                assertEquals(1, doc.attachments().size(),
                        "annotation EF must not leak into the catalog name tree");
                assertEquals("catalog.txt", doc.attachments().getFirst().name());

                Optional<Attachment> roundTrip = PdfAttachments.listFromAnnotations(page.rawHandle())
                        .stream().filter(a -> "roundtrip.txt".equals(a.name())).findFirst();
                assertTrue(roundTrip.isPresent(), "saved annotation attachment must reopen");
                assertArrayEquals(payload, roundTrip.get().data());
            }
        } finally {
            Files.deleteIfExists(out);
        }
    }

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] flate(byte[] data) {
        Deflater deflater = new Deflater();
        deflater.setInput(data);
        deflater.finish();
        byte[] buf = new byte[data.length + 64];
        int n = deflater.deflate(buf);
        deflater.end();
        byte[] out = new byte[n];
        System.arraycopy(buf, 0, out, 0, n);
        return out;
    }

    private static byte[] streamObj(String extraDict, byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String dict = "<< /Type /EmbeddedFile /Subtype /text#2Fplain " + extraDict
                + " /Length " + data.length + " >>\nstream\n";
        out.writeBytes(dict.getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(data);
        out.writeBytes(utf8("\nendstream"));
        return out.toByteArray();
    }

    /** Minimal PDF: 1 catalog EF, plus page annotations covering UF/F, Flate,
     *  no-/FS, no-/EF, and a plain Text annotation. */
    private static byte[] synthPdf() throws Exception {
        byte[] catalogData = utf8(CATALOG_DATA);
        byte[] annotData = utf8(ANNOT_DATA);
        byte[] secondFlate = flate(utf8(SECOND_DATA));
        String content = "BT /F1 24 Tf 100 700 Td (Hello) Tj ET";

        List<byte[]> bodies = new ArrayList<>();
        bodies.add(null); // object 0 unused
        bodies.add(utf8("<< /Type /Catalog /Pages 2 0 R /Names << /EmbeddedFiles "
                + "<< /Names [(catalog.txt) 4 0 R] >> >> >>")); // 1
        bodies.add(utf8("<< /Type /Pages /Kids [3 0 R] /Count 1 >>")); // 2
        bodies.add(utf8("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 6 0 R "
                + "/Resources << /Font << /F1 7 0 R >> >> /Annots [8 0 R 9 0 R 10 0 R 11 0 R 12 0 R] >>")); // 3
        bodies.add(utf8("<< /Type /Filespec /F (catalog.txt) /UF (catalog.txt) /Desc (catalog desc) "
                + "/AFRelationship /Source /EF << /F 5 0 R /UF 5 0 R >> >>")); // 4
        bodies.add(streamObj("", catalogData)); // 5
        bodies.add(("<< /Length " + utf8(content).length + " >>\nstream\n" + content + "\nendstream")
                .getBytes(StandardCharsets.US_ASCII)); // 6
        bodies.add(utf8("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")); // 7
        bodies.add(utf8("<< /Type /Annot /Subtype /FileAttachment /Rect [100 700 120 720] "
                + "/Contents (annot one) /NM (fa1) /Name /PushPin "
                + "/FS << /Type /Filespec /F (annot.txt) /UF (annot-unicode.txt) /Desc (annot desc) "
                + "/AFRelationship /Source /EF << /F 13 0 R /UF 13 0 R >> >> >>")); // 8
        bodies.add(utf8("<< /Type /Annot /Subtype /FileAttachment /Rect [200 700 220 720] "
                + "/Contents (annot two) /NM (fa2) "
                + "/FS << /Type /Filespec /F (onlyF.txt) /Desc (second desc) "
                + "/EF << /F 14 0 R >> >> >>")); // 9
        bodies.add(utf8("<< /Type /Annot /Subtype /FileAttachment /Rect [300 700 320 720] "
                + "/Contents (no fs) /NM (fa3) >>")); // 10
        bodies.add(utf8("<< /Type /Annot /Subtype /FileAttachment /Rect [400 700 420 720] "
                + "/Contents (no ef) /NM (fa4) "
                + "/FS << /Type /Filespec /F (noef.txt) /Desc (noef desc) >> >>")); // 11
        bodies.add(utf8("<< /Type /Annot /Subtype /Text /Rect [500 700 520 720] "
                + "/Contents (plain note) /NM (ta1) >>")); // 12
        bodies.add(streamObj("/Params << /Size " + annotData.length + " >>", annotData)); // 13
        bodies.add(streamObj("/Filter /FlateDecode /DecodeParms << /Predictor 1 >> "
                + "/Params << /Size " + utf8(SECOND_DATA).length + " >>", secondFlate)); // 14

        ByteArrayOutputStream pdf = new ByteArrayOutputStream();
        pdf.writeBytes(utf8("%PDF-1.7\n"));
        int[] offsets = new int[bodies.size()];
        for (int i = 1; i < bodies.size(); i++) {
            offsets[i] = pdf.size();
            pdf.writeBytes(utf8(i + " 0 obj\n"));
            pdf.writeBytes(bodies.get(i));
            pdf.writeBytes(utf8("\nendobj\n"));
        }
        int xref = pdf.size();
        int max = bodies.size() - 1;
        pdf.writeBytes(utf8("xref\n0 " + (max + 1) + "\n0000000000 65535 f \n"));
        for (int i = 1; i <= max; i++) {
            pdf.writeBytes(utf8(String.format("%010d 00000 n \n", offsets[i])));
        }
        pdf.writeBytes(utf8("trailer\n<< /Size " + (max + 1) + " /Root 1 0 R >>\nstartxref\n"
                + xref + "\n%%EOF\n"));
        return pdf.toByteArray();
    }
}
