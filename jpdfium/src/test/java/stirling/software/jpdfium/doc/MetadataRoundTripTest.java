package stirling.software.jpdfium.doc;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDMetadata;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.panama.DocBindings;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.redact.pii.XmpRedactor;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * JP20 field-level round-trips: set (both write paths) -> save -> reopen,
 * read back through the Java API. Before-fix behavior (discrimination):
 * custom keys unreadable, lowercase tags forked a second /title,
 * NUL values silently truncated, null tag/value wrapped an NPE,
 * null fields map returned null bytes, and garbage dates /Trapped
 * names were emitted verbatim. See subagents/jp20-meta/REPORT.md.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class MetadataRoundTripTest {

    private static final String UNICODE = "T\u00eft\u0142e \u2014 \u65e5\u672c\u8a9e \ud83c\udf89";

    @BeforeAll
    static void requireFullNative() {
        assumeTrue(NativeRuntime.isFull(), "requires a full native build");
        assumeTrue(PdfMetadataEditor.isSupported(), "qpdf metadata editor unavailable");
    }

    /** PDFBox-built input: full /Info incl. custom key, optional raw XMP bytes. */
    static byte[] basePdf(byte[] xmpBytes) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage());
            PDDocumentInformation info = new PDDocumentInformation();
            info.setTitle("Base Title");
            info.setAuthor("Base Author");
            info.setSubject("Base Subject");
            info.setKeywords("base, keywords");
            info.setCreator("BaseCreator");
            info.setProducer("BaseProducer");
            info.setCreationDate(fixedCalendar("UTC", 2020));
            info.setModificationDate(fixedCalendar("GMT+02:00", 2021));
            info.setCustomMetadataValue("MyCustom", "custom-val");
            doc.setDocumentInformation(info);
            if (xmpBytes != null) {
                doc.getDocumentCatalog().setMetadata(new PDMetadata(doc, new ByteArrayInputStream(xmpBytes)));
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static java.util.Calendar fixedCalendar(String tzId, int year) {
        java.util.Calendar cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone(tzId));
        cal.clear();
        cal.set(year, 0, 2, 3, 4, 5);
        return cal;
    }

    @Test
    void editorRoundTripsUnicodeAndLongValues() throws Exception {
        byte[] input = basePdf(null);
        String presetCreationDate;
        try (PdfDocument doc = PdfDocument.open(input)) {
            presetCreationDate = doc.metadata("CreationDate").orElseThrow();
        }
        String longText = "k".repeat(100_000);
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("Title", UNICODE);
        fields.put("Author", "\u0645\u0624\u0644\u0641 \u0639\u0631\u0628\u064a");
        fields.put("Keywords", longText);
        fields.put("Producer", "JP20 Editor Producer");
        byte[] edited = PdfMetadataEditor.update(input, fields);
        assertNotNull(edited);
        try (PdfDocument doc = PdfDocument.open(edited)) {
            assertEquals(UNICODE, doc.metadata("Title").orElseThrow());
            assertEquals("\u0645\u0624\u0644\u0641 \u0639\u0631\u0628\u064a", doc.metadata("Author").orElseThrow());
            assertEquals(longText, doc.metadata("Keywords").orElseThrow());
            assertEquals("JP20 Editor Producer", doc.metadata("Producer").orElseThrow());
            // Untouched fields survive the qpdf rewrite verbatim.
            assertEquals("BaseCreator", doc.metadata("Creator").orElseThrow());
            assertEquals(presetCreationDate, doc.metadata("CreationDate").orElseThrow());
        }
    }

    @Test
    void setMetadataRoundTripsUnicodeEmojiAndLongValues() throws Exception {
        byte[] input = basePdf(null);
        String longText = "k".repeat(100_000);
        byte[] saved;
        try (PdfDocument doc = PdfDocument.open(input)) {
            doc.setMetadata("Title", UNICODE);
            doc.setMetadata("Keywords", longText);
            saved = doc.saveBytes();
        }
        try (PdfDocument doc = PdfDocument.open(saved)) {
            assertEquals(UNICODE, doc.metadata("Title").orElseThrow());
            assertEquals(longText, doc.metadata("Keywords").orElseThrow());
            assertEquals("BaseProducer", doc.metadata("Producer").orElseThrow());
        }
    }

    @Test
    void customKeysAreWritableAndReadable() throws Exception {
        byte[] input = basePdf(null);
        // Editor path
        byte[] edited = PdfMetadataEditor.update(input, Map.of("MyCustom", "editor-custom"));
        assertNotNull(edited);
        try (PdfDocument doc = PdfDocument.open(edited)) {
            assertEquals("editor-custom", doc.metadata("MyCustom").orElseThrow());
        }
        // setMetadata path (the PdfXConverter GTS_ pattern)
        byte[] saved;
        try (PdfDocument doc = PdfDocument.open(input)) {
            doc.setMetadata("MyCustom", "pdfium-custom");
            doc.setMetadata("GTS_PDFXVersion", "PDF/X-1a:2001");
            saved = doc.saveBytes();
        }
        try (PdfDocument doc = PdfDocument.open(saved)) {
            assertEquals("pdfium-custom", doc.metadata("MyCustom").orElseThrow());
            assertEquals("PDF/X-1a:2001", doc.metadata("GTS_PDFXVersion").orElseThrow());
            // all() remains the eight standard tags by contract.
            assertFalse(doc.metadata().containsKey("MyCustom"));
        }
    }

    @Test
    void lowercaseStandardTagsCanonicalizeInsteadOfForking() throws Exception {
        byte[] input = basePdf(null);
        byte[] saved;
        try (PdfDocument doc = PdfDocument.open(input)) {
            doc.setMetadata("title", "Lower Title");
            saved = doc.saveBytes();
        }
        try (PdfDocument doc = PdfDocument.open(saved)) {
            assertEquals("Lower Title", doc.metadata("Title").orElseThrow());
        }
        byte[] edited = PdfMetadataEditor.update(input, Map.of("tItLe", "Editor Lower"));
        assertNotNull(edited);
        try (PdfDocument doc = PdfDocument.open(edited)) {
            assertEquals("Editor Lower", doc.metadata("Title").orElseThrow());
        }
    }

    @Test
    void nullValueRemovesKeyViaEditorAndEmptyStringStaysPresent() throws Exception {
        byte[] input = basePdf(null);
        Map<String, String> remove = new HashMap<>();
        remove.put("Author", null);
        remove.put("MyCustom", null);
        byte[] removed = PdfMetadataEditor.update(input, remove);
        assertNotNull(removed);
        try (PdfDocument doc = PdfDocument.open(removed)) {
            assertTrue(doc.metadata("Author").isEmpty());
            assertTrue(doc.metadata("MyCustom").isEmpty());
            assertFalse(doc.metadata().containsKey("Author"));
        }
        // Empty string: key present in file, reads back as empty (documented
        // get()/all() contract: empty values are reported as absent).
        byte[] emptied = PdfMetadataEditor.update(input, Map.of("Title", ""));
        assertNotNull(emptied);
        try (PdfDocument doc = PdfDocument.open(emptied)) {
            assertTrue(doc.metadata("Title").isEmpty());
            assertEquals("Base Author", doc.metadata("Author").orElseThrow());
        }
    }

    @Test
    void invalidDatesAreRejectedValidOnesRoundTrip() throws Exception {
        byte[] input = basePdf(null);
        for (String bad : new String[] {"not-a-date", "2024-01-01T00:00:00Z", "bogus", "D:20241301"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> PdfMetadataEditor.update(input, Map.of("CreationDate", bad)), bad);
            assertThrows(IllegalArgumentException.class,
                    () -> PdfMetadataEditor.update(input, Map.of("ModDate", bad)), bad);
            try (PdfDocument doc = PdfDocument.open(input)) {
                assertThrows(IllegalArgumentException.class,
                        () -> doc.setMetadata("CreationDate", bad), bad);
            }
        }
        for (String good : new String[] {"D:2024", "D:20241231", "D:20241231115959Z", "D:20241231115959+01'00'"}) {
            byte[] edited = PdfMetadataEditor.update(input, Map.of("CreationDate", good));
            assertNotNull(edited, good);
            try (PdfDocument doc = PdfDocument.open(edited)) {
                assertEquals(good, doc.metadata("CreationDate").orElseThrow());
            }
        }
    }

    @Test
    void nulAndNullArgumentsAreRejectedNotSilentlyTruncated() throws Exception {
        byte[] input = basePdf(null);
        assertThrows(IllegalArgumentException.class,
                () -> PdfMetadataEditor.update(input, Map.of("Title", "A\u0000B")));
        assertThrows(IllegalArgumentException.class,
                () -> PdfMetadataEditor.update(input, null));
        assertThrows(IllegalArgumentException.class,
                () -> PdfMetadataEditor.update(input, Map.of("", "v")));
        assertThrows(IllegalArgumentException.class,
                () -> PdfMetadataEditor.update(input, Map.of("A\u0000B", "v")));
        try (PdfDocument doc = PdfDocument.open(input)) {
            assertThrows(IllegalArgumentException.class, () -> doc.setMetadata(null, "v"));
            assertThrows(IllegalArgumentException.class, () -> doc.setMetadata("Title", null));
            assertThrows(IllegalArgumentException.class, () -> doc.setMetadata("Title", "A\u0000B"));
            assertThrows(IllegalArgumentException.class, () -> doc.setMetadata("", "v"));
        }
    }

    @Test
    void trappedValuesAreValidatedAndTypedAsNames() throws Exception {
        byte[] input = basePdf(null);
        assertThrows(IllegalArgumentException.class,
                () -> PdfMetadataEditor.update(input, Map.of("Trapped", "garbage-value")));
        byte[] edited = PdfMetadataEditor.update(input, Map.of("Trapped", "False"));
        assertNotNull(edited);
        try (PdfDocument doc = PdfDocument.open(edited)) {
            assertEquals(DocBindings.PDFTRAPPED_FALSE, doc.getTrapped());
        }
        Map<String, String> remove = new HashMap<>();
        remove.put("Trapped", null);
        byte[] removed = PdfMetadataEditor.update(edited, remove);
        assertNotNull(removed);
        try (PdfDocument doc = PdfDocument.open(removed)) {
            assertEquals(DocBindings.PDFTRAPPED_NOTSET, doc.getTrapped());
        }
    }

    @Test
    void plainSaveDoesNotStampProducerOrModDate() throws Exception {
        byte[] input = basePdf(null);
        String presetModDate;
        try (PdfDocument doc = PdfDocument.open(input)) {
            presetModDate = doc.metadata("ModDate").orElseThrow();
        }
        byte[] saved;
        try (PdfDocument doc = PdfDocument.open(input)) {
            saved = doc.saveBytes();
        }
        try (PdfDocument doc = PdfDocument.open(saved)) {
            assertEquals("BaseProducer", doc.metadata("Producer").orElseThrow());
            assertEquals(presetModDate, doc.metadata("ModDate").orElseThrow());
        }
        // Modified save keeps the same claim (no rewrite to a JPDFium producer).
        try (PdfDocument doc = PdfDocument.open(input)) {
            doc.setMetadata("Title", "Changed");
            saved = doc.saveBytes();
        }
        try (PdfDocument doc = PdfDocument.open(saved)) {
            assertEquals("BaseProducer", doc.metadata("Producer").orElseThrow());
            assertEquals(presetModDate, doc.metadata("ModDate").orElseThrow());
        }
    }

    @Test
    void invalidXmlXmpSurvivesPlainSaveAndRedactFailsCleanly() throws Exception {
        byte[] broken = "<not-xml <<< broken".getBytes(StandardCharsets.UTF_8);
        byte[] input = basePdf(broken);
        byte[] saved;
        try (PdfDocument doc = PdfDocument.open(input)) {
            assertEquals("Base Title", doc.metadata("Title").orElseThrow());
            saved = doc.saveBytes();
        }
        try (PdfDocument doc = PdfDocument.open(saved)) {
            assertEquals("Base Title", doc.metadata("Title").orElseThrow());
        }
        // No public raw-XMP setter exists; the pugixml redact path rejects
        // malformed XML with a native exception and commits nothing.
        try (PdfDocument doc = PdfDocument.open(input)) {
            assertThrows(JPDFiumException.class, () -> XmpRedactor.redactPatterns(doc, "Base"));
            assertEquals("Base Title", doc.metadata("Title").orElseThrow());
        }
    }

    // JREL11 write-path findings (see subagents/jrel11-metawrite/REPORT.md):
    // /Trapped via setMetadata wrote a String and forked lowercase keys,
    // leading slashes forked keys on the PDFium path, calendar-impossible
    // dates passed the grammar check, and unpaired surrogates were silently
    // replaced by '?' (editor) / U+FFFD (PDFium) instead of rejected.

    @Test
    void trappedViaSetMetadataIsTypedAndCanonical() throws Exception {
        byte[] input = basePdf(null);
        String[][] cases = {
            {"Trapped", "True", "True"},
            {"trapped", "false", "False"},
            {"/TRAPPED", "Unknown", "Unknown"},
            {"//Trapped", "/True", "True"},
        };
        int[] expected = {
            DocBindings.PDFTRAPPED_TRUE,
            DocBindings.PDFTRAPPED_FALSE,
            DocBindings.PDFTRAPPED_UNKNOWN,
            DocBindings.PDFTRAPPED_TRUE,
        };
        for (int i = 0; i < cases.length; i++) {
            byte[] saved;
            try (PdfDocument doc = PdfDocument.open(input)) {
                doc.setMetadata(cases[i][0], cases[i][1]);
                assertEquals(expected[i], doc.getTrapped(), cases[i][0]);
                saved = doc.saveBytes();
            }
            try (PdfDocument doc = PdfDocument.open(saved)) {
                assertEquals(expected[i], doc.getTrapped(), cases[i][0] + "=" + cases[i][1]);
                assertEquals(cases[i][2], doc.metadata("Trapped").orElseThrow());
            }
        }
        for (String bad : new String[] {"garbage", "", "yes"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> PdfMetadataEditor.update(input, Map.of("Trapped", bad)), bad);
            try (PdfDocument doc = PdfDocument.open(input)) {
                assertThrows(IllegalArgumentException.class,
                        () -> doc.setMetadata("Trapped", bad), bad);
            }
        }
    }

    @Test
    void calendarImpossibleDatesAreRejected() throws Exception {
        byte[] input = basePdf(null);
        for (String bad : new String[] {
            "D:20230229", "D:20230230", "D:20240431", "D:20240101120000+24'00'", "D:20240101120000+99'59'"
        }) {
            assertThrows(IllegalArgumentException.class,
                    () -> PdfMetadataEditor.update(input, Map.of("CreationDate", bad)), bad);
            try (PdfDocument doc = PdfDocument.open(input)) {
                assertThrows(IllegalArgumentException.class,
                        () -> doc.setMetadata("ModDate", bad), bad);
            }
        }
        byte[] edited = PdfMetadataEditor.update(input, Map.of("CreationDate", "D:20240229"));
        assertNotNull(edited);
        try (PdfDocument doc = PdfDocument.open(edited)) {
            assertEquals("D:20240229", doc.metadata("CreationDate").orElseThrow());
        }
    }

    @Test
    void leadingSlashesCanonicalizeOnBothWriters() throws Exception {
        byte[] input = basePdf(null);
        byte[] saved;
        try (PdfDocument doc = PdfDocument.open(input)) {
            doc.setMetadata("//Title", "Slash Title");
            doc.setMetadata("/MyCustom", "slash-custom");
            saved = doc.saveBytes();
        }
        try (PdfDocument doc = PdfDocument.open(saved)) {
            assertEquals("Slash Title", doc.metadata("Title").orElseThrow());
            assertEquals("slash-custom", doc.metadata("MyCustom").orElseThrow());
            assertEquals("slash-custom", doc.metadata("//MyCustom").orElseThrow());
        }
        byte[] edited = PdfMetadataEditor.update(input, Map.of("//Title", "Editor Slash"));
        assertNotNull(edited);
        try (PdfDocument doc = PdfDocument.open(edited)) {
            assertEquals("Editor Slash", doc.metadata("Title").orElseThrow());
        }
        // All-slash tags are not keys at all; slash-prefixed date keys must
        // not bypass date validation by forking a second field.
        assertThrows(IllegalArgumentException.class,
                () -> PdfMetadataEditor.update(input, Map.of("/", "v")));
        assertThrows(IllegalArgumentException.class,
                () -> PdfMetadataEditor.update(input, Map.of("//CreationDate", "bogus")));
        try (PdfDocument doc = PdfDocument.open(input)) {
            assertThrows(IllegalArgumentException.class, () -> doc.setMetadata("/", "v"));
            assertThrows(IllegalArgumentException.class, () -> doc.setMetadata("///", "v"));
            assertThrows(IllegalArgumentException.class,
                    () -> doc.setMetadata("//CreationDate", "bogus"));
        }
    }

    @Test
    void unpairedSurrogatesAreRejectedNotReplaced() throws Exception {
        byte[] input = basePdf(null);
        assertThrows(IllegalArgumentException.class,
                () -> PdfMetadataEditor.update(input, Map.of("Title", "lone\ud800x")));
        assertThrows(IllegalArgumentException.class,
                () -> PdfMetadataEditor.update(input, Map.of("bad\ud800key", "v")));
        try (PdfDocument doc = PdfDocument.open(input)) {
            assertThrows(IllegalArgumentException.class,
                    () -> doc.setMetadata("Title", "lone\ud800x"));
            assertThrows(IllegalArgumentException.class,
                    () -> doc.setMetadata("Title", "unpaired\udc00x"));
            assertThrows(IllegalArgumentException.class,
                    () -> doc.setMetadata("bad\ud800key", "v"));
        }
    }

    @Test
    void editorCorruptInputThrowsInsteadOfReturningNull() {
        assertThrows(JPDFiumException.class,
                () -> PdfMetadataEditor.update(
                        "not a pdf".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        Map.of("Title", "x")));
    }

    @Test
    void fileBackedEditorRoundTrips() throws Exception {
        byte[] input = basePdf(null);
        Path in = Files.createTempFile("jp20-meta-in", ".pdf");
        Path outFile = Files.createTempFile("jp20-meta-out", ".pdf");
        try {
            Files.write(in, input);
            PdfMetadataEditor.update(in, outFile, Map.of("Title", UNICODE));
            try (PdfDocument doc = PdfDocument.open(outFile)) {
                assertEquals(UNICODE, doc.metadata("Title").orElseThrow());
            }
        } finally {
            Files.deleteIfExists(in);
            Files.deleteIfExists(outFile);
        }
    }
}
