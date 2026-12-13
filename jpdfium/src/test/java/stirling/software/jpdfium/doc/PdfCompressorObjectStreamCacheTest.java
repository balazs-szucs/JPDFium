package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.Deflater;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Decoded object-stream cache used by the PDF/A and PDF/X detection passes:
 * duplicate /Metadata references and repeat passes over one snapshot decode
 * each (object number, generation) stream once, returned bytes are defensive
 * copies, and retention is bounded. No wall-clock asserts; hit/miss counters
 * prove the native-free re-reads are served from the cache.
 */
class PdfCompressorObjectStreamCacheTest {

    private static final String XMP_NO_CLAIM =
            "<x:xmpmeta><rdf>metadata padding without any claim</rdf></x:xmpmeta>";

    @Test
    void duplicateRefsDecodeOnceWithinPassAndAcrossSharedPasses() throws Exception {
        byte[] pdf = pdfWithDuplicateMetadataRefs(XMP_NO_CLAIM);
        // Uncached results the cached passes must reproduce byte-for-byte.
        assertEquals(-1, PdfCompressor.pdfaPart(pdf));
        assertTrue(PdfCompressor.pdfxAllowsJbig2(pdf));

        PdfCompressor.ObjectStreamCache cache = new PdfCompressor.ObjectStreamCache();
        assertEquals(-1, PdfCompressor.pdfaPart(pdf, cache));
        assertEquals(1, cache.misses(), "25 refs to one object decode once");
        assertTrue(PdfCompressor.pdfxAllowsJbig2(pdf, cache));
        assertEquals(1, cache.misses(), "second pass reuses the decoded stream");
        assertEquals(1, cache.hits());
    }

    @Test
    void claimsAreDetectedIdenticallyThroughTheCache() throws Exception {
        byte[] claim = pdfWithMetadata(
                "<x:xmpmeta><pdfaid:part=\"1\" pdfaid:conformance=\"B\"/></x:xmpmeta>",
                "/FlateDecode", true);
        PdfCompressor.ObjectStreamCache cache = new PdfCompressor.ObjectStreamCache();
        assertEquals(1, PdfCompressor.pdfaPart(claim, cache));
        assertTrue(PdfCompressor.pdfxAllowsJbig2(claim, cache));

        byte[] unsupported = pdfWithMetadata("ENCODED", "/DCTDecode", false);
        PdfCompressor.ObjectStreamCache cache2 = new PdfCompressor.ObjectStreamCache();
        assertEquals(-1, PdfCompressor.pdfaPart(unsupported, cache2));
        assertTrue(PdfCompressor.pdfxAllowsJbig2(unsupported, cache2));
    }

    @Test
    void returnedBytesAreDefensiveCopies() throws Exception {
        byte[] pdf = pdfWithMetadata(XMP_NO_CLAIM, "/FlateDecode", true);
        byte[] expected = XMP_NO_CLAIM.getBytes(StandardCharsets.ISO_8859_1);
        PdfCompressor.ObjectStreamCache cache = new PdfCompressor.ObjectStreamCache();

        byte[] first = cache.decodeMetadata(pdf, 5, 0);
        assertArrayEquals(expected, first);
        first[0] = 'X';
        byte[] second = cache.decodeMetadata(pdf, 5, 0);
        assertArrayEquals(expected, second, "caller mutation must not poison the cache");
        second[0] = 'Y';
        assertArrayEquals(expected, cache.decodeMetadata(pdf, 5, 0));
        assertEquals(1, cache.misses());
        assertEquals(2, cache.hits());
    }

    @Test
    void cacheIsKeyedByObjectNumberAndGeneration() throws Exception {
        byte[] pdf = pdfWithMetadata(XMP_NO_CLAIM, "/FlateDecode", true);
        PdfCompressor.ObjectStreamCache cache = new PdfCompressor.ObjectStreamCache();
        assertArrayEquals(XMP_NO_CLAIM.getBytes(StandardCharsets.ISO_8859_1),
                cache.decodeMetadata(pdf, 5, 0));
        // Generation 1 of object 5 does not exist in this file.
        assertNull(cache.decodeMetadata(pdf, 5, 1));
        assertNull(cache.decodeMetadata(pdf, 5, 1));
        assertEquals(2, cache.misses(), "the null result is cached too");
        assertEquals(1, cache.hits());
    }

    @Test
    void cacheRetentionIsBounded() throws Exception {
        StringBuilder body = new StringBuilder("%PDF-1.7\n");
        for (int i = 0; i < 70; i++) {
            String data = "data-" + i;
            body.append(100 + i).append(" 0 obj\n<< /Type /Metadata /Length ")
                    .append(data.length()).append(" >>\nstream\n")
                    .append(data).append("\nendstream\nendobj\n");
        }
        body.append("trailer\n<< >>\n%%EOF");
        byte[] pdf = body.toString().getBytes(StandardCharsets.ISO_8859_1);

        PdfCompressor.ObjectStreamCache cache = new PdfCompressor.ObjectStreamCache();
        for (int i = 0; i < 70; i++) {
            // The raw stream scan copies up to "endstream", including the newline.
            assertArrayEquals(("data-" + i + "\n").getBytes(StandardCharsets.ISO_8859_1),
                    cache.decodeMetadata(pdf, 100 + i, 0));
        }
        assertTrue(cache.size() <= 64, "retention bounded, was " + cache.size());
        int hitsBefore = cache.hits();
        assertArrayEquals("data-69\n".getBytes(StandardCharsets.ISO_8859_1),
                cache.decodeMetadata(pdf, 169, 0));
        assertEquals(hitsBefore + 1, cache.hits(), "most recent entry retained");
    }

    private static byte[] pdfWithDuplicateMetadataRefs(String xmp) throws Exception {
        byte[] data = deflate(xmp.getBytes(StandardCharsets.ISO_8859_1));
        StringBuilder head = new StringBuilder("%PDF-1.7\n");
        head.append("1 0 obj\n<< /Type /Catalog /Pages 2 0 R /Metadata 5 0 R >>\nendobj\n");
        for (int i = 0; i < 24; i++) {
            head.append(10 + i)
                    .append(" 0 obj\n<< /Type /Dummy /Metadata 5 0 R >>\nendobj\n");
        }
        head.append("5 0 obj\n<< /Type /Metadata /Subtype /XML /Length ").append(data.length)
                .append(" /Filter /FlateDecode >>\nstream\n");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
        out.write(data);
        out.write("\nendstream\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF"
                .getBytes(StandardCharsets.ISO_8859_1));
        return out.toByteArray();
    }

    private static byte[] pdfWithMetadata(String claim, String filter, boolean flate)
            throws Exception {
        byte[] data = flate ? deflate(claim.getBytes(StandardCharsets.ISO_8859_1))
                : claim.getBytes(StandardCharsets.ISO_8859_1);
        String head = "%PDF-1.7\n"
                + "1 0 obj\n<< /Type /Catalog /Pages 2 0 R /Metadata 5 0 R >>\nendobj\n"
                + "5 0 obj\n<< /Type /Metadata /Subtype /XML /Length " + data.length
                + " /Filter " + filter + " >>\nstream\n";
        String tail = "\nendstream\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(data);
        out.write(tail.getBytes(StandardCharsets.ISO_8859_1));
        return out.toByteArray();
    }

    private static byte[] deflate(byte[] in) {
        try (Deflater deflater = new Deflater()) {
            deflater.setInput(in);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[256];
            while (!deflater.finished()) {
                int n = deflater.deflate(buf);
                if (n > 0) {
                    out.write(buf, 0, n);
                }
            }
            return out.toByteArray();
        }
    }
}
