package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.Deflater;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PDF/A claim detection over raw bytes. Covers the attribute form
 * ({@code pdfaid:part="1"}), compressed XMP in the catalog, generic XMP schema
 * words that are not a claim, and unreadable metadata that must not fail open.
 */
class PdfCompressorDetectionTest {

    private static final byte[] GENERIC_SCHEMA = ("<?xpacket?><rdf:RDF>"
            + "<pdfaSchema:prefix>pdfaid</pdfaSchema:prefix>"
            + "<pdfaProperty:name>part</pdfaProperty:name>"
            + "<pdfaProperty:name>conformance</pdfaProperty:name>"
            + "</rdf:RDF>").getBytes(StandardCharsets.ISO_8859_1);

    @Test
    void elementFormPartOneIsPdfA1() {
        byte[] pdf = ("%PDF-1.7\n<rdf:Description><pdfaid:part>1</pdfaid:part>"
                + "<pdfaid:conformance>B</pdfaid:conformance></rdf:Description>\n%%EOF")
                .getBytes(StandardCharsets.ISO_8859_1);
        assertEquals(1, PdfCompressor.pdfaPart(pdf));
    }

    @Test
    void attributeFormPartOneIsPdfA1() {
        byte[] pdf = ("%PDF-1.7\n<rdf:Description pdfaid:part=\"1\" "
                + "pdfaid:conformance=\"B\"/>\n%%EOF")
                .getBytes(StandardCharsets.ISO_8859_1);
        assertEquals(1, PdfCompressor.pdfaPart(pdf));
    }

    @Test
    void attributeFormPartTwoIsNotPartOne() {
        byte[] pdf = ("%PDF-1.7\n<rdf:Description pdfaid:part=\"2\" "
                + "pdfaid:conformance=\"B\"/>\n%%EOF")
                .getBytes(StandardCharsets.ISO_8859_1);
        assertEquals(2, PdfCompressor.pdfaPart(pdf));
    }

    @Test
    void pdfa1XmpIdentifierIsPartOne() {
        byte[] pdf = "%PDF-1.7\nGTS_PDFA1\n%%EOF".getBytes(StandardCharsets.ISO_8859_1);
        assertEquals(1, PdfCompressor.pdfaPart(pdf));
    }

    @Test
    void genericXmpSchemaWordsAreNotAClaim() {
        byte[] pdf = "%PDF-1.7\n".concat(new String(GENERIC_SCHEMA, StandardCharsets.ISO_8859_1))
                .concat("\n%%EOF").getBytes(StandardCharsets.ISO_8859_1);
        assertEquals(-1, PdfCompressor.pdfaPart(pdf));
    }

    @Test
    void compressedCatalogMetadataIsDetected() throws Exception {
        byte[] pdf = pdfWithMetadata(
                "<x:xmpmeta><pdfaid:part=\"1\" pdfaid:conformance=\"B\"/></x:xmpmeta>",
                "/FlateDecode", true);
        assertEquals(1, PdfCompressor.pdfaPart(pdf));
    }

    // The Flate payload below is stored (uncompressed) blocks, so the bytes
    // "endstream" appear verbatim inside the stream data, ahead of the PDF/A
    // claim. Every claim needle is split across a block boundary so the raw
    // byte scan cannot see it: only Length-accurate stream framing plus
    // inflation can find the claim. Scanning for the first "endstream"
    // truncates the payload and loses the claim.
    @Test
    void flateMetadataWithEmbeddedEndstreamWordIsDetected() throws Exception {
        byte[] data = zlibStored(
                "<x:xmpmeta><!-- endstream --><pdfaid:pa".getBytes(StandardCharsets.ISO_8859_1),
                "rt>1</pdfaid:pa".getBytes(StandardCharsets.ISO_8859_1),
                "rt><pdfaid:confor".getBytes(StandardCharsets.ISO_8859_1),
                "mance>B</pdfaid:conforman".getBytes(StandardCharsets.ISO_8859_1),
                "ce></x:xmpmeta>".getBytes(StandardCharsets.ISO_8859_1));
        byte[] pdf = pdfWithStream(data, "/Length " + data.length + " /Filter /FlateDecode", "");
        assertEquals(1, PdfCompressor.pdfaPart(pdf));
    }

    @Test
    void plainMetadataWithEmbeddedEndstreamWordIsDetected() throws Exception {
        byte[] data = ("<x:xmpmeta><!-- endstream --><pdfaid:part>1</pdfaid:part>"
                + "<pdfaid:conformance>B</pdfaid:conformance></x:xmpmeta>")
                .getBytes(StandardCharsets.ISO_8859_1);
        byte[] pdf = pdfWithStream(data, "/Length " + data.length, "");
        assertEquals(1, PdfCompressor.pdfaPart(pdf));
    }

    // An indirect /Length cannot be read inline, so framing falls back to
    // scanning for endstream; with no embedded terminator word the claim in
    // the split-marker stored stream must still be found.
    @Test
    void indirectLengthMetadataIsDetected() throws Exception {
        byte[] data = zlibStored(
                "<x:xmpmeta><pdfaid:pa".getBytes(StandardCharsets.ISO_8859_1),
                "rt>1</pdfaid:pa".getBytes(StandardCharsets.ISO_8859_1),
                "rt></x:xmpmeta>".getBytes(StandardCharsets.ISO_8859_1));
        byte[] pdf = pdfWithStream(data, "/Length 6 0 R /Filter /FlateDecode",
                "6 0 obj\n" + data.length + "\nendobj\n");
        assertEquals(1, PdfCompressor.pdfaPart(pdf));
    }

    // A direct /Length that does not land on the endstream keyword is wrong;
    // framing must fall back to scanning instead of trusting it.
    @Test
    void misalignedDirectLengthFallsBackToScan() throws Exception {
        byte[] data = zlibStored(
                "<x:xmpmeta><pdfaid:pa".getBytes(StandardCharsets.ISO_8859_1),
                "rt>1</pdfaid:pa".getBytes(StandardCharsets.ISO_8859_1),
                "rt></x:xmpmeta>".getBytes(StandardCharsets.ISO_8859_1));
        byte[] pdf = pdfWithStream(data, "/Length 5 /Filter /FlateDecode", "");
        assertEquals(1, PdfCompressor.pdfaPart(pdf));
    }

    @Test
    void overflowingMetadataRefIsNotAClaim() {
        byte[] pdf = ("%PDF-1.7\n1 0 obj\n<< /Type /Catalog /Metadata 99999999999999999999 0 R >>\n"
                + "endobj\n%%EOF").getBytes(StandardCharsets.ISO_8859_1);
        assertEquals(-1, PdfCompressor.pdfaPart(pdf));
    }

    @Test
    void unsupportedMetadataFilterIsNotAClaim() throws Exception {
        byte[] pdf = pdfWithMetadata("ENCODED", "/DCTDecode", false);
        assertEquals(-1, PdfCompressor.pdfaPart(pdf));
    }

    @Test
    void missingMetadataObjectIsNotAClaim() {
        // /Metadata points at object 9, which does not exist, so nothing can be
        // read: the file must not be treated as PDF/A (no fail-open).
        byte[] pdf = ("%PDF-1.7\n1 0 obj\n<< /Type /Catalog /Metadata 9 9 R >>\nendobj\n%%EOF")
                .getBytes(StandardCharsets.ISO_8859_1);
        assertEquals(-1, PdfCompressor.pdfaPart(pdf));
    }

    @Test
    void byteRangeWithTypeSigIsSignedByBytes() {
        byte[] pdf = ("%PDF-1.7\n5 0 obj\n<< /Type /Sig /ByteRange [0 1 2 3] >>\nendobj\n%%EOF")
                .getBytes(StandardCharsets.ISO_8859_1);
        assertTrue(PdfCompressor.looksSignedByBytes(pdf));
    }

    @Test
    void byteRangeWithSubFilterIsSignedByBytes() {
        byte[] pdf = ("%PDF-1.7\n5 0 obj\n<< /ByteRange [0 1 2 3] /SubFilter /adbe.pkcs7.detached >>")
                .getBytes(StandardCharsets.ISO_8859_1);
        assertTrue(PdfCompressor.looksSignedByBytes(pdf));
    }

    @Test
    void byteRangeAloneIsNotSignedByBytes() {
        byte[] pdf = "%PDF-1.7\n<< /ByteRange [0 1 2 3] >>\n%%EOF"
                .getBytes(StandardCharsets.ISO_8859_1);
        assertFalse(PdfCompressor.looksSignedByBytes(pdf));
    }

    @Test
    void signatureNeedleAtLastValidOffsetIsSignedByBytes() {
        // "/ByteRange" then "/Type/Sig" ending exactly at the last byte: the
        // scan accepts a needle whose last byte is the final buffer byte.
        byte[] pdf = "%PDF-1.7\n/ByteRange\n/Type/Sig".getBytes(StandardCharsets.ISO_8859_1);
        assertTrue(PdfCompressor.looksSignedByBytes(pdf));
    }

    private static byte[] pdfWithStream(byte[] data, String dictExtra, String extraObj)
            throws Exception {
        String head = "%PDF-1.7\n"
                + "1 0 obj\n<< /Type /Catalog /Pages 2 0 R /Metadata 5 0 R >>\nendobj\n"
                + "5 0 obj\n<< /Type /Metadata /Subtype /XML " + dictExtra + " >>\nstream\n";
        String tail = "\nendstream\nendobj\n" + extraObj + "trailer\n<< /Root 1 0 R >>\n%%EOF";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(data);
        out.write(tail.getBytes(StandardCharsets.ISO_8859_1));
        return out.toByteArray();
    }

    // Manual zlib stream of stored blocks: each block's bytes appear verbatim,
    // with a 5-byte block header between blocks (which is what lets a needle
    // be split across blocks and hidden from the raw byte scan).
    private static byte[] zlibStored(byte[]... blocks) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0x78);
        out.write(0x01);
        java.util.zip.Adler32 adler = new java.util.zip.Adler32();
        for (int i = 0; i < blocks.length; i++) {
            byte[] blk = blocks[i];
            adler.update(blk);
            out.write(i == blocks.length - 1 ? 1 : 0);
            out.write(blk.length & 0xFF);
            out.write((blk.length >>> 8) & 0xFF);
            int nlen = 0xFFFF ^ blk.length;
            out.write(nlen & 0xFF);
            out.write((nlen >>> 8) & 0xFF);
            out.write(blk, 0, blk.length);
        }
        long sum = adler.getValue();
        out.write((int) (sum >>> 24) & 0xFF);
        out.write((int) (sum >>> 16) & 0xFF);
        out.write((int) (sum >>> 8) & 0xFF);
        out.write((int) sum & 0xFF);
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
