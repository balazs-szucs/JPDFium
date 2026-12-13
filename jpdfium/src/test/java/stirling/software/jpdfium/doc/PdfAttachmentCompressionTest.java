package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.lang.foreign.MemorySegment;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.panama.JpdfiumLib;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Locks in embedded-file (EF) stream encoding on the Java save paths.
 *
 * <p>Measured on a 200,000-byte highly compressible attachment (minimal.pdf base):
 * <ul>
 *   <li>full save ({@code saveBytes}/{@code save(Path)}/{@code save(OutputStream)}):
 *       EF stored as {@code /Filter/FlateDecode /Length 660 /DL 200000}, file 2,716 B;</li>
 *   <li>a pre-existing <em>uncompressed</em> EF (synthesized via qpdf
 *       {@code STREAM_DATA_UNCOMPRESS}, 266,441 B with a second random attachment)
 *       is deflated by a plain full resave;</li>
 *   <li>incremental save of a newly added attachment likewise writes the new EF
 *       stream FlateDecode-encoded.</li>
 * </ul>
 * If a future PDFium writer stored EF streams raw, these tests fail loudly
 * instead of silently inflating every attachment-bearing output.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfAttachmentCompressionTest {

    private static final int PAYLOAD_SIZE = 200_000;
    private static final Pattern EF_REF = Pattern.compile("/F\\s*(\\d+)\\s+\\d+\\s+R");

    private static Path minimalPdf() throws Exception {
        URL url = PdfAttachmentCompressionTest.class.getResource("/pdfs/general/minimal.pdf");
        assertNotNull(url, "minimal.pdf test resource missing");
        return Path.of(url.toURI());
    }

    private static byte[] compressiblePayload(int size) {
        byte[] phrase = "the quick brown fox jumps over the lazy dog 0123456789\n"
                .getBytes(StandardCharsets.US_ASCII);
        byte[] out = new byte[size];
        for (int i = 0; i < size; i++) {
            out[i] = phrase[i % phrase.length];
        }
        return out;
    }

    /**
     * Returns the stream dictionary head of the EF stream referenced by the first
     * {@code /EF<< /F N 0 R >>} filespec in the (non-object-stream) output.
     */
    private static String efStreamDict(byte[] pdf) {
        String s = new String(pdf, StandardCharsets.ISO_8859_1);
        int ef = s.indexOf("/EF");
        assertTrue(ef >= 0, "output must contain an /EF filespec dictionary");
        Matcher m = EF_REF.matcher(s.substring(ef, Math.min(s.length(), ef + 48)));
        assertTrue(m.find(), "/EF must reference its stream via /F N 0 R");
        String head = m.group(1) + " 0 obj";
        int at = s.indexOf(head, ef);
        assertTrue(at >= 0, "EF stream object " + head + " must be present");
        return s.substring(at, Math.min(s.length(), at + 256));
    }

    private static void assertAttachmentRoundTrips(byte[] pdf, String name, byte[] payload) {
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertTrue(doc.attachments().stream().anyMatch(a -> a.name().equals(name)
                            && Arrays.equals(a.data(), payload)),
                    "attachment " + name + " must round-trip byte-identically");
        }
    }

    @Test
    void addedAttachmentIsFlateEncodedOnFullSave() throws Exception {
        byte[] payload = compressiblePayload(PAYLOAD_SIZE);
        byte[] saved;
        try (PdfDocument doc = PdfDocument.open(minimalPdf())) {
            MemorySegment raw = JpdfiumLib.docRawHandle(doc.nativeHandle());
            assertTrue(PdfAttachments.add(raw, "big-text.txt", payload), "attachment add must succeed");
            saved = doc.saveBytes();
        }
        String dict = efStreamDict(saved);
        assertTrue(dict.contains("/FlateDecode"), "EF stream must be FlateDecode-encoded: " + dict);
        assertTrue(dict.contains("/DL " + PAYLOAD_SIZE),
                "EF stream must carry /DL with the decoded length: " + dict);
        assertTrue(saved.length < PAYLOAD_SIZE / 10,
                "compressible 200,000 B attachment must not be stored raw (saved=" + saved.length + ")");
        assertAttachmentRoundTrips(saved, "big-text.txt", payload);
    }

    @Test
    void addedAttachmentIsFlateEncodedOnIncrementalSave() throws Exception {
        byte[] payload = compressiblePayload(PAYLOAD_SIZE);
        byte[] saved;
        try (PdfDocument doc = PdfDocument.open(minimalPdf())) {
            MemorySegment raw = JpdfiumLib.docRawHandle(doc.nativeHandle());
            assertTrue(PdfAttachments.add(raw, "big-text.txt", payload), "attachment add must succeed");
            saved = doc.saveBytesIncremental();
        }
        String dict = efStreamDict(saved);
        assertTrue(dict.contains("/FlateDecode"), "EF stream must be FlateDecode-encoded: " + dict);
        assertTrue(saved.length < PAYLOAD_SIZE / 10,
                "incremental output must not contain the raw payload stream (saved=" + saved.length + ")");
        assertAttachmentRoundTrips(saved, "big-text.txt", payload);
    }

    @Test
    void uncompressedEfIsDeflatedOnFullResave() throws Exception {
        Assumptions.assumeTrue(PdfOptimizer.isSupported(), "qpdf needed to synth a raw EF source");
        byte[] payload = compressiblePayload(PAYLOAD_SIZE);
        byte[] plain;
        try (PdfDocument doc = PdfDocument.open(minimalPdf())) {
            MemorySegment raw = JpdfiumLib.docRawHandle(doc.nativeHandle());
            assertTrue(PdfAttachments.add(raw, "big-text.txt", payload), "attachment add must succeed");
            plain = doc.saveBytes();
        }
        // Synthesize a source whose EF stream is stored uncompressed.
        byte[] rawEf = PdfOptimizer.optimize(plain, 0, PdfOptimizer.DEFAULT,
                PdfOptimizer.OBJECT_STREAMS_DISABLE, PdfOptimizer.STREAM_DATA_UNCOMPRESS,
                PdfOptimizer.DECODE_LEVEL_ALL);
        Assumptions.assumeTrue(rawEf != null, "qpdf uncompress must produce the synth source");
        assertTrue(!efStreamDict(rawEf).contains("/FlateDecode"),
                "synth source EF must be uncompressed");
        assertTrue(rawEf.length > PAYLOAD_SIZE,
                "synth source must actually contain the raw payload (len=" + rawEf.length + ")");

        byte[] resaved;
        try (PdfDocument doc = PdfDocument.open(rawEf)) {
            resaved = doc.saveBytes();
        }
        assertTrue(efStreamDict(resaved).contains("/FlateDecode"),
                "plain full resave must deflate a pre-existing uncompressed EF stream");
        assertTrue(resaved.length < rawEf.length / 10,
                "resave must shrink the raw-EF source drastically (resaved=" + resaved.length
                        + ", source=" + rawEf.length + ")");
        assertAttachmentRoundTrips(resaved, "big-text.txt", payload);
    }

    @Test
    void addedAttachmentIsFlateEncodedOnSaveToPath() throws Exception {
        byte[] payload = compressiblePayload(PAYLOAD_SIZE);
        Path out = Files.createTempFile("fd282-ef-path", ".pdf");
        try {
            try (PdfDocument doc = PdfDocument.open(minimalPdf())) {
                MemorySegment raw = JpdfiumLib.docRawHandle(doc.nativeHandle());
                assertTrue(PdfAttachments.add(raw, "big-text.txt", payload),
                        "attachment add must succeed");
                doc.save(out);
            }
            byte[] saved = Files.readAllBytes(out);
            assertTrue(efStreamDict(saved).contains("/FlateDecode"),
                    "EF stream must be FlateDecode-encoded on the save(Path) path");
            assertAttachmentRoundTrips(saved, "big-text.txt", payload);
        } finally {
            Files.deleteIfExists(out);
        }
    }
}
