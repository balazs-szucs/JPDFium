package stirling.software.jpdfium;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.doc.PdfMetadata;
import stirling.software.jpdfium.doc.PdfPageImporter;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.panama.DocBindings;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.redact.pii.XmpRedactor;

import java.io.ByteArrayOutputStream;
import java.util.Calendar;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Guards the cached document-information snapshot behind
 * {@link PdfDocument#metadata()}, {@link PdfDocument#pageCount()} and
 * {@link PdfDocument#getTrapped()}: repeated queries must return identical
 * values, metadata setters, XMP/info strippers, in-place page imports and
 * close must invalidate the cache, and reads must stay read-only (never mark
 * the document modified).
 */
class MetadataSnapshotCacheTest {

    private static byte[] synthPdf() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            for (int i = 0; i < 3; i++) doc.addPage(new PDPage());
            PDDocumentInformation info = doc.getDocumentInformation();
            info.setTitle("FD182 Synth Title");
            info.setAuthor("FD182 Author");
            info.setSubject("FD182 Subject");
            info.setKeywords("fd182 keywords");
            info.setCreator("FD182 Creator");
            info.setProducer("FD182 Producer");
            Calendar cal = Calendar.getInstance();
            cal.set(2024, Calendar.JANUARY, 15, 10, 30, 0);
            info.setCreationDate(cal);
            cal.set(2024, Calendar.JUNE, 20, 12, 0, 0);
            info.setModificationDate(cal);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            doc.save(baos);
            return baos.toByteArray();
        }
    }

    @Test
    void repeatedQueriesReturnIdenticalValues() throws Exception {
        try (PdfDocument doc = PdfDocument.open(synthPdf())) {
            Map<String, String> first = doc.metadata();
            assertEquals("FD182 Synth Title", first.get("Title"));
            assertEquals("FD182 Author", first.get("Author"));
            assertEquals("FD182 Subject", first.get("Subject"));
            assertEquals("fd182 keywords", first.get("Keywords"));
            assertEquals("FD182 Creator", first.get("Creator"));
            assertEquals("FD182 Producer", first.get("Producer"));
            assertTrue(first.get("CreationDate").startsWith("D:20240115103000"),
                    "creation date prefix mismatch: " + first.get("CreationDate"));
            assertTrue(first.get("ModDate").startsWith("D:20240620120000"),
                    "mod date prefix mismatch: " + first.get("ModDate"));
            assertEquals(3, doc.pageCount());

            PdfMetadata held = PdfMetadata.of(doc.rawHandleForRead());
            for (int i = 0; i < 5; i++) {
                assertEquals(first, doc.metadata());
                assertEquals(Optional.of("FD182 Synth Title"), doc.metadata("Title"));
                assertEquals(Optional.of("FD182 Author"), doc.metadata("author"));
                assertEquals(Optional.of("FD182 Creator"), doc.metadata("CREATOR"));
                assertEquals(first.get("CreationDate"), doc.metadata("CreationDate").orElseThrow());
                assertEquals(3, doc.pageCount());
                assertEquals(first, held.all());
                assertEquals(Optional.of("FD182 Synth Title"), held.title());
                assertEquals(Optional.of("FD182 Creator"), held.creator());
                assertEquals(first.get("ModDate"), held.modDate().orElseThrow());
            }
            assertFalse(doc.isContentModified(),
                    "cached info reads must not mark the document modified");
        }
    }

    @Test
    void returnedMapMutationDoesNotPoisonCache() throws Exception {
        try (PdfDocument doc = PdfDocument.open(synthPdf())) {
            Map<String, String> map = doc.metadata();
            map.put("Title", "mutated by caller");
            map.clear();
            assertEquals(Optional.of("FD182 Synth Title"), doc.metadata("Title"));
            assertEquals("FD182 Synth Title", doc.metadata().get("Title"));
        }
    }

    @Test
    void setMetadataInvalidatesCachedSnapshot() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "setMetadata requires real PDFium natives");
        assumeTrue(DocBindings.EPDF_SetMetaText != null,
                "EPDF_SetMetaText unavailable in this PDFium build");
        try (PdfDocument doc = PdfDocument.open(synthPdf())) {
            // Prime every cache before mutating.
            assertEquals(Optional.of("FD182 Synth Title"), doc.metadata("Title"));
            assertEquals("FD182 Synth Title", doc.metadata().get("Title"));
            int trappedBefore = doc.getTrapped();

            doc.setMetadata("Title", "FD182 Changed Title");
            assertEquals(Optional.of("FD182 Changed Title"), doc.metadata("Title"));
            assertEquals("FD182 Changed Title", doc.metadata().get("Title"));
            assertEquals(Optional.of("FD182 Author"), doc.metadata("Author"),
                    "unrelated fields must survive a single-tag write");

            assumeTrue(DocBindings.EPDF_SetMetaTrapped != null,
                    "EPDF_SetMetaTrapped unavailable in this PDFium build");
            doc.setTrappedFalse();
            assertEquals(DocBindings.PDFTRAPPED_FALSE, doc.getTrapped());
            assertFalse(doc.getTrapped() == trappedBefore && trappedBefore == DocBindings.PDFTRAPPED_FALSE,
                    "trapped cache must be invalidated by setTrappedFalse");
        }
    }

    @Test
    void stripKeysInvalidatesCachedSnapshot() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "metadata stripping requires real PDFium natives");
        try (PdfDocument doc = PdfDocument.open(synthPdf())) {
            assertEquals(Optional.of("FD182 Author"), doc.metadata("Author"));
            try {
                XmpRedactor.stripKeys(doc, "Author");
            } catch (JPDFiumException e) {
                assumeTrue(false, "XMP strip unavailable: " + e.getMessage());
            }
            assertEquals(Optional.empty(), doc.metadata("Author"),
                    "stripped /Author must not be served from the cache");
            assertFalse(doc.metadata().containsKey("Author"));
            assertEquals(Optional.of("FD182 Synth Title"), doc.metadata("Title"),
                    "unstripped fields must survive");
        }
    }

    @Test
    void pageCountInvalidatesAfterInPlaceImport() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "page import requires real PDFium natives");
        try (PdfDocument source = PdfDocument.open(synthPdf());
             PdfDocument dest = PdfDocument.createEmpty()) {
            assertEquals(0, dest.pageCount());
            boolean imported = PdfPageImporter.importPagesByIndex(
                    dest.rawHandle(), source.rawHandleForRead(), new int[] {0}, 0);
            assumeTrue(imported, "page import unsupported in this native build");
            assertEquals(1, dest.pageCount(),
                    "page count cache must be invalidated by the rawHandle import");
        }
    }

    @Test
    void heldPdfMetadataInstanceIsRefreshedByNewInstanceAfterSetter() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "setMetadata requires real PDFium natives");
        assumeTrue(DocBindings.EPDF_SetMetaText != null,
                "EPDF_SetMetaText unavailable in this PDFium build");
        try (PdfDocument doc = PdfDocument.open(synthPdf())) {
            PdfMetadata held = PdfMetadata.of(doc.rawHandleForRead());
            assertEquals(Optional.of("FD182 Synth Title"), held.title());
            doc.setMetadata("Title", "FD182 Changed Title");
            // The held instance keeps the values it already read (documented);
            // a fresh instance and the PdfDocument snapshot observe the write.
            assertEquals(Optional.of("FD182 Synth Title"), held.title());
            assertEquals(Optional.of("FD182 Changed Title"),
                    PdfMetadata.of(doc.rawHandleForRead()).title());
            assertEquals(Optional.of("FD182 Changed Title"), doc.metadata("Title"));
        }
    }

    @Test
    void closeInvalidatesAndGuardsQueries() throws Exception {
        PdfDocument doc = PdfDocument.open(synthPdf());
        assertEquals(Optional.of("FD182 Synth Title"), doc.metadata("Title"));
        assertEquals(3, doc.pageCount());
        doc.close();
        assertThrows(IllegalStateException.class, doc::metadata);
        assertThrows(IllegalStateException.class, () -> doc.metadata("Title"));
        assertThrows(IllegalStateException.class, doc::pageCount);
        assertThrows(IllegalStateException.class, doc::getTrapped);
        // Pre-existing quirk, preserved: unknown tags never touch native code,
        // so they still answer empty on a closed document.
        assertEquals(Optional.empty(), doc.metadata("NoSuchTag"));
        assertEquals(Optional.empty(), doc.metadata(null));
    }
}
