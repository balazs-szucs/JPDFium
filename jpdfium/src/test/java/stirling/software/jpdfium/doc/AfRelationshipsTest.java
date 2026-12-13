package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfSplit;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Embedded files with {@code /AFRelationship} names (Source / Data /
 * Alternative / COID-probe) referenced from the catalog {@code /AF} array,
 * a structure element {@code /AF}, a file-attachment annotation
 * ({@code /FS} + {@code /AF}), a text annotation {@code /AF}, and the
 * {@code /EmbeddedFiles} name tree must survive PDF->PDF conversion.
 *
 * <p>The synth trio lives in {@code synth/af-relationships/}: {@code input.pdf}
 * carries the associations, {@code output.pdf} is that input after a qpdf
 * structural optimize (regenerating it is described in the sibling
 * {@code README.txt}), and assertions are property-based (names, bytes,
 * relationships) rather than byte-for-byte so a qpdf version change does not
 * break the fixture.
 */
class AfRelationshipsTest {

    private static final Map<String, String> EXPECTED_AF_RELATIONSHIP = Map.of(
            "source-data.xml", "Source",
            "data.csv", "Data",
            "alternative.txt", "Alternative",
            // Nonstandard probe token: preserved verbatim, not a spec value.
            "coid-notes.txt", "COID");

    private static final Map<String, String> EXPECTED_DESC = Map.of(
            "source-data.xml", "Source data for FD459",
            "data.csv", "Data file for FD459",
            "alternative.txt", "Alternative text for FD459",
            "coid-notes.txt", "COID probe file for FD459");

    private static final Map<String, String> EXPECTED_SUBTYPE = Map.of(
            "source-data.xml", "text/xml",
            "data.csv", "text/csv",
            "alternative.txt", "text/plain",
            "coid-notes.txt", "text/plain");

    private static final Map<String, String> EXPECTED_DATA_MARKER = Map.of(
            "source-data.xml", "AF-SOURCE-DATA-00459",
            "data.csv", "AF-DATA-ROW-00459",
            "alternative.txt", "AF-ALTERNATIVE-TEXT-00459",
            "coid-notes.txt", "AF-COID-NOTES-00459");

    private static byte[] resourceBytes(String name) throws Exception {
        Path path = Path.of(Objects.requireNonNull(
                AfRelationshipsTest.class.getResource(name)).toURI());
        return Files.readAllBytes(path);
    }

    private static PdfDocument openInput() throws Exception {
        return PdfDocument.open(resourceBytes("/synth/af-relationships/input.pdf"));
    }

    private static Map<String, Attachment> attachmentsByName(PdfDocument doc) {
        Map<String, Attachment> byName = new TreeMap<>();
        for (Attachment a : doc.attachments()) {
            byName.put(a.name(), a);
        }
        return byName;
    }

    private static Map<String, Optional<String>> relationshipsByName(PdfDocument doc) {
        var raw = doc.rawHandleForRead();
        Map<String, Optional<String>> byName = new TreeMap<>();
        for (Attachment a : doc.attachments()) {
            byName.put(a.name(), PdfAttachments.afRelationship(raw, a.index()));
        }
        return byName;
    }

    private static Map<String, Optional<String>> descriptionsByName(PdfDocument doc) {
        var raw = doc.rawHandleForRead();
        Map<String, Optional<String>> byName = new TreeMap<>();
        for (Attachment a : doc.attachments()) {
            byName.put(a.name(), PdfAttachments.description(raw, a.index()));
        }
        return byName;
    }

    private static Map<String, Optional<String>> subtypesByName(PdfDocument doc) {
        var raw = doc.rawHandleForRead();
        Map<String, Optional<String>> byName = new TreeMap<>();
        for (Attachment a : doc.attachments()) {
            byName.put(a.name(), PdfAttachments.subtype(raw, a.index()));
        }
        return byName;
    }

    private static Map<String, Optional<String>> present(Map<String, String> expected) {
        Map<String, Optional<String>> byName = new TreeMap<>();
        expected.forEach((name, value) -> byName.put(name, Optional.of(value)));
        return byName;
    }

    /** Names, embedded bytes, relationships, descriptions, and subtypes all intact. */
    private static void assertAttachmentsIntact(PdfDocument doc) {
        Map<String, Attachment> byName = attachmentsByName(doc);
        assertEquals(Set.copyOf(EXPECTED_DATA_MARKER.keySet()), byName.keySet(),
                "embedded file names");
        EXPECTED_DATA_MARKER.forEach((name, marker) -> {
            String data = new String(byName.get(name).data(), StandardCharsets.UTF_8);
            assertTrue(data.contains(marker), name + " content marker");
        });
        assertEquals(present(EXPECTED_AF_RELATIONSHIP), relationshipsByName(doc),
                "/AFRelationship by file");
        assertEquals(present(EXPECTED_DESC), descriptionsByName(doc), "/Desc by file");
        assertEquals(present(EXPECTED_SUBTYPE), subtypesByName(doc), "/Subtype by file");
    }

    @Test
    @Timeout(120)
    void inputFixtureCarriesAfRelationships() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires a full native build");
        try (PdfDocument doc = openInput()) {
            assertAttachmentsIntact(doc);
        }
    }

    @Test
    @Timeout(120)
    void pdfiumSaveRoundTripPreservesAfRelationships() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires a full native build");
        byte[] saved;
        try (PdfDocument doc = openInput()) {
            saved = doc.saveBytes();
        }
        try (PdfDocument reopened = PdfDocument.open(saved)) {
            assertAttachmentsIntact(reopened);
        }
    }

    @Test
    @Timeout(180)
    void optimizerPreservesAfRelationshipsAndFileSpecs() throws Exception {
        assumeTrue(NativeRuntime.isFull() && PdfOptimizer.isSupported(),
                "requires native qpdf optimize");
        byte[] optimized = PdfOptimizer.compress(
                resourceBytes("/synth/af-relationships/input.pdf"), 9, false, false);
        assertNotNull(optimized, "qpdf optimize must produce output");
        try (PdfDocument reopened = PdfDocument.open(optimized)) {
            assertAttachmentsIntact(reopened);
        }
        // Structural check on the QDF expansion: relationship names, the
        // file-attachment annotation subtype, and at least one /AF array
        // (catalog, structure element, and both annotations carry one).
        byte[] qdf = PdfOptimizer.repair(optimized);
        assertNotNull(qdf, "QDF repair must produce output");
        String expanded = new String(qdf, StandardCharsets.ISO_8859_1);
        for (String rel : List.of("Source", "Data", "Alternative", "COID")) {
            assertTrue(expanded.contains("/AFRelationship /" + rel),
                    "QDF expansion keeps /AFRelationship /" + rel);
        }
        assertTrue(expanded.contains("/FileAttachment"),
                "QDF expansion keeps the file-attachment annotation");
        assertTrue(expanded.contains("/AF [") || expanded.contains("/AF[")
                        || expanded.contains("/AF\n"),
                "QDF expansion keeps /AF association arrays");
    }

    @Test
    @Timeout(180)
    void compressorPreservesAfRelationshipsOnPdfAClaimedInput() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires a full native build");
        // The synth input claims PDF/A-3 (pdfaid:part 3 in its XMP metadata).
        // The compressor must take its PDF/A-preserving path: no image or
        // metadata stripping, and qpdf retains every filespec.
        try (PdfDocument doc = openInput()) {
            var result = PdfCompressor.compress(doc, CompressOptions.builder()
                    .preset(CompressPreset.LOSSLESS).build());
            assertTrue(result.result().warnings().stream()
                            .anyMatch(w -> w.contains("PDF/A")),
                    "PDF/A claim is named in the compressor warnings: "
                            + result.result().warnings());
            try (PdfDocument reopened = PdfDocument.open(result.bytes())) {
                assertAttachmentsIntact(reopened);
            }
        }
    }

    @Test
    @Timeout(180)
    void mergerPreservesAfRelationships() throws Exception {
        assumeTrue(NativeRuntime.isFull() && PdfMerger.isSupported(),
                "requires native qpdf merge");
        byte[] merged = PdfMerger.mergeBytes(
                List.of(resourceBytes("/synth/af-relationships/input.pdf")));
        assertNotNull(merged, "qpdf merge must produce output");
        try (PdfDocument reopened = PdfDocument.open(merged)) {
            assertAttachmentsIntact(reopened);
        }
    }

    @Test
    @Timeout(180)
    void extractPagesPreservesAttachments() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires a full native build");
        try (PdfDocument doc = openInput();
             PdfDocument part = PdfSplit.extractPages(doc, Set.of(0))) {
            assertAttachmentsIntact(part);
        }
    }

    @Test
    @Timeout(120)
    void outputFixtureCarriesTheSameAttachments() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires a full native build");
        try (PdfDocument doc = PdfDocument.open(
                resourceBytes("/synth/af-relationships/output.pdf"))) {
            assertAttachmentsIntact(doc);
        }
    }

    @Test
    @Timeout(120)
    void pageImportCarriesEmbeddedFilesIntoARebuiltDocument() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires a full native build");
        // FPDF_ImportPages copies pages/annotations but not the source
        // /EmbeddedFiles name tree. The importer now carries missing
        // embedded files over by name, preserving content and /Desc.
        // /AFRelationship and /Subtype cannot be recreated on the copies
        // (stock PDFium exposes getters but no AFRelationship setter), so
        // relationships are pinned absent here until such a setter exists;
        // the original filespecs reached through annotations keep theirs.
        try (PdfDocument source = openInput();
             PdfDocument dest = PdfDocument.createEmpty()) {
            boolean ok = PdfPageImporter.importPages(
                    dest.rawHandle(), source.rawHandleForRead(), null, 0);
            assertTrue(ok, "page import must succeed");
            Map<String, Attachment> byName = attachmentsByName(dest);
            assertEquals(Set.copyOf(EXPECTED_DATA_MARKER.keySet()), byName.keySet(),
                    "carried-over embedded file names");
            EXPECTED_DATA_MARKER.forEach((name, marker) -> {
                String data = new String(byName.get(name).data(), StandardCharsets.UTF_8);
                assertTrue(data.contains(marker), name + " content marker");
            });
            assertEquals(present(EXPECTED_DESC), descriptionsByName(dest),
                    "/Desc carried over");
            assertEquals(4, relationshipsByName(dest).size());
            assertTrue(relationshipsByName(dest).values().stream().allMatch(Optional::isEmpty),
                    "known loss: copied filespecs have no /AFRelationship setter "
                            + "in stock PDFium (see PdfAttachments.copyMissingAttachments)");
        }
    }
}
