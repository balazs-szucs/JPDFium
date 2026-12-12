package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Byte-level tests for {@link PdfCompressor#compressCatalogMetadata(byte[])}:
 * a stored catalog XMP packet is FlateDecode-compressed by a compaction
 * rewrite, the decoded packet is byte-identical, and inputs that the guards
 * reject come back untouched (null). The fixture uses a cross-reference
 * stream, matching the qpdf output the pass runs on in the pipeline.
 */
class PdfCompressorMetadataTest {

    private static final String FILLER =
            "<rdf:Description rdf:about=\"\" xmlns:x=\"urn:x\"><x:a>value</x:a></rdf:Description>";

    private static byte[] largeXmp() {
        String filler = FILLER.repeat(400);
        return ("<?xpacket begin=\"\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>"
                + "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF xmlns:rdf=\"urn:rdf\">"
                + filler
                + "</rdf:RDF></x:xmpmeta><?xpacket end=\"w\"?>")
                .getBytes(StandardCharsets.ISO_8859_1);
    }

    /** Minimal xref-stream PDF: 1=catalog, 2=pages, 3=page, 4=metadata, 5=xref stream. */
    private static byte[] pdfWithCatalogMetadata(byte[] xmp, boolean flate) throws Exception {
        byte[] stored = flate ? deflate(xmp) : xmp;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        long[] offsets = new long[6];
        out.write("%PDF-1.5\n".getBytes(StandardCharsets.ISO_8859_1));
        offsets[1] = out.size();
        // The nested empty dict before /Type is a regression shape: a naive
        // backward "<<" search lands on it instead of the catalog dict.
        out.write("1 0 obj\n<< /Names << >> /Metadata 4 0 R /Pages 2 0 R /Type /Catalog >>\nendobj\n"
                .getBytes(StandardCharsets.ISO_8859_1));
        offsets[2] = out.size();
        out.write("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n"
                .getBytes(StandardCharsets.ISO_8859_1));
        offsets[3] = out.size();
        out.write("3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>\nendobj\n"
                .getBytes(StandardCharsets.ISO_8859_1));
        offsets[4] = out.size();
        String dict = "<< /Type /Metadata /Subtype /XML /Length " + stored.length
                + (flate ? " /Filter /FlateDecode" : "") + " >>\nstream\n";
        out.write(("4 0 obj\n" + dict).getBytes(StandardCharsets.ISO_8859_1));
        out.write(stored);
        out.write("\nendstream\nendobj\n".getBytes(StandardCharsets.ISO_8859_1));
        offsets[5] = out.size();
        // Two-pass: the xref stream entry for object 5 needs its own offset,
        // which depends on the compressed rows length. Iterate to a fixpoint.
        byte[] xrefObject = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            ByteArrayOutputStream rows = new ByteArrayOutputStream();
            writeRow(rows, 0, 0, 65535, 2);
            for (int i = 1; i <= 5; i++) {
                writeRow(rows, 1, offsets[i], 0, 2);
            }
            byte[] compressedRows = deflate(rows.toByteArray());
            String head = "5 0 obj\n<< /Type /XRef /Size 6 /Root 1 0 R /W [1 2 2] /Length "
                    + compressedRows.length + " /Filter /FlateDecode >>stream\n";
            ByteArrayOutputStream candidate = new ByteArrayOutputStream();
            candidate.write(head.getBytes(StandardCharsets.ISO_8859_1));
            candidate.write(compressedRows);
            candidate.write("\nendstream\nendobj\n".getBytes(StandardCharsets.ISO_8859_1));
            xrefObject = candidate.toByteArray();
            long stableOffset = out.size();
            if (stableOffset == offsets[5]) {
                break;
            }
            offsets[5] = stableOffset;
        }
        out.write(xrefObject);
        long xrefAt = offsets[5];
        out.write(("startxref\n" + xrefAt + "\n%%EOF\n").getBytes(StandardCharsets.ISO_8859_1));
        return out.toByteArray();
    }

    private static void writeRow(ByteArrayOutputStream rows, int type, long field2, int gen, int w2) {
        rows.write(type);
        for (int k = w2 - 1; k >= 0; k--) {
            rows.write((int) (field2 >>> (8 * k)) & 0xFF);
        }
        rows.write((gen >>> 8) & 0xFF);
        rows.write(gen & 0xFF);
    }

    private static byte[] deflate(byte[] in) {
        Deflater deflater = new Deflater(9);
        try {
            deflater.setInput(in);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[256];
            while (!deflater.finished()) {
                int n = deflater.deflate(buf);
                if (n > 0) out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            deflater.end();
        }
    }

    private static byte[] inflate(byte[] in, int length) throws Exception {
        Inflater inflater = new Inflater();
        inflater.setInput(in);
        byte[] out = new byte[length];
        int at = 0;
        while (!inflater.finished()) {
            int n = inflater.inflate(out, at, out.length - at);
            if (n == 0 && !inflater.finished()) break;
            at += n;
        }
        inflater.end();
        return java.util.Arrays.copyOf(out, at);
    }

    /** Extracts and inflates the metadata stream object carrying /Type /Metadata. */
    private static byte[] lastMetadataDecoded(byte[] pdf) throws Exception {
        String text = new String(pdf, StandardCharsets.ISO_8859_1);
        int typeAt = Math.max(text.lastIndexOf("/Type/Metadata"), text.lastIndexOf("/Type /Metadata"));
        assertTrue(typeAt >= 0, "metadata object not found");
        int dictStart = text.lastIndexOf("<<", typeAt);
        int streamAt = text.indexOf("stream\n", typeAt) + "stream\n".length();
        int lenAt = text.indexOf("/Length ", dictStart) + "/Length ".length();
        int lenEnd = lenAt;
        while (Character.isDigit(text.charAt(lenEnd))) lenEnd++;
        int length = Integer.parseInt(text.substring(lenAt, lenEnd));
        byte[] slice = java.util.Arrays.copyOfRange(pdf, streamAt, streamAt + length);
        boolean flate = text.substring(dictStart, streamAt).contains("/Filter");
        return flate ? inflate(slice, 1 << 20) : slice;
    }

    @Test
    void storedCatalogMetadataIsCompressedLosslessly() throws Exception {
        byte[] xmp = largeXmp();
        byte[] pdf = pdfWithCatalogMetadata(xmp, false);

        byte[] out = PdfCompressor.compressCatalogMetadata(pdf);

        assertNotNull(out, "large stored XMP must be recompressed");
        assertTrue(out.length < pdf.length,
                "output (%d) must be smaller than input (%d)".formatted(out.length, pdf.length));
        assertArrayEquals(xmp, lastMetadataDecoded(out), "decoded XMP must be byte-identical");
        String text = new String(out, StandardCharsets.ISO_8859_1);
        assertTrue(text.contains("/Filter /FlateDecode"), "metadata object must be FlateDecode");
        assertFalse(text.contains("/Prev"), "single-section output must not chain");
    }

    @Test
    void alreadyCompressedCatalogMetadataIsNotRewritten() throws Exception {
        byte[] pdf = pdfWithCatalogMetadata(largeXmp(), true);
        assertNull(PdfCompressor.compressCatalogMetadata(pdf));
    }

    @Test
    void smallCatalogMetadataStaysStored() throws Exception {
        byte[] pdf = pdfWithCatalogMetadata(
                "<x:xmpmeta><rdf:RDF/></x:xmpmeta>".getBytes(StandardCharsets.ISO_8859_1), false);
        assertNull(PdfCompressor.compressCatalogMetadata(pdf));
    }

    @Test
    void missingCatalogMetadataIsUntouched() {
        byte[] pdf = ("%PDF-1.7\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n"
                + "trailer\n<< /Size 2 /Root 1 0 R >>\n%%EOF")
                .getBytes(StandardCharsets.ISO_8859_1);
        assertNull(PdfCompressor.compressCatalogMetadata(pdf));
    }

    @Test
    void losslessPresetEnablesCatalogMetadataPass() {
        CompressOptions opts = CompressOptions.builder().preset(CompressPreset.LOSSLESS).build();
        assertTrue(opts.compressCatalogMetadata());
        CompressOptions web = CompressOptions.builder().preset(CompressPreset.WEB).build();
        assertFalse(web.compressCatalogMetadata());
    }

    @Test
    @EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
    void losslessPipelineCompressesCatalogMetadataEndToEnd() throws Exception {
        byte[] xmp = largeXmp();
        byte[] pdf = pdfWithCatalogMetadata(xmp, false);
        byte[] out;
        try (var doc = stirling.software.jpdfium.PdfDocument.open(pdf)) {
            var result = PdfCompressor.compress(doc,
                    CompressOptions.builder().preset(CompressPreset.LOSSLESS).build());
            out = result.bytes();
            assertTrue(result.result().actions().stream()
                            .anyMatch(a -> a.contains("catalog XMP")),
                    "expected the catalog XMP action, got: " + result.result().actions());
        }
        assertTrue(out.length < pdf.length,
                "lossless output (%d) must be smaller than input (%d)".formatted(out.length, pdf.length));
        assertEquals(1, stirling.software.jpdfium.PdfVerifier.pageCount(out, "metadata"),
                "output must reopen with the original page count");
        assertArrayEquals(xmp, lastMetadataDecoded(out),
                "decoded XMP must survive the full pipeline byte-identical");
    }
}
