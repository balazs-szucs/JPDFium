package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.exception.JPDFiumException;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PdfXmpMetadataTest {

    private static Path fixtureInput() throws Exception {
        URL url = PdfXmpMetadataTest.class.getResource("/synth/xmp-metadata/input.pdf");
        assertNotNull(url, "xmp fixture input missing");
        return Path.of(url.toURI());
    }

    @Test
    void readsCompressedXmpValuesInDocumentOrder() throws Exception {
        Path input = fixtureInput();
        PdfXmpMetadata xmp = PdfXmpMetadata.read(input).orElseThrow();
        assertEquals("Quarterly Report", xmp.value(PdfXmpMetadata.DC, "title").orElseThrow());
        assertEquals(List.of("Alice Example", "Bob Example"), xmp.values(PdfXmpMetadata.DC, "creator"));
        assertEquals(List.of("finance", "2026"), xmp.values(PdfXmpMetadata.DC, "subject"));
        assertEquals("Fixture Writer", xmp.value(PdfXmpMetadata.XMP, "CreatorTool").orElseThrow());
        assertEquals("2026-12-14T10:00:00Z", xmp.value(PdfXmpMetadata.XMP, "CreateDate").orElseThrow());
        assertEquals("Synth Producer", xmp.value(PdfXmpMetadata.PDF, "Producer").orElseThrow());
        assertTrue(xmp.xml().contains("xmpmeta"));
        assertTrue(xmp.rawPacket().length > 0);
    }

    @Test
    void readsFromOpenDocumentAndByteArray() throws Exception {
        Path input = fixtureInput();
        byte[] bytes = Files.readAllBytes(input);
        assertEquals("Quarterly Report",
                PdfXmpMetadata.read(bytes).orElseThrow().value(PdfXmpMetadata.DC, "title").orElseThrow());
        try (PdfDocument doc = PdfDocument.open(input)) {
            assertEquals("Quarterly Report",
                    PdfXmpMetadata.read(doc).orElseThrow().value(PdfXmpMetadata.DC, "title").orElseThrow());
        }
    }

    @Test
    void missingMetadataReturnsEmpty() {
        byte[] plain = minimalPdf(null);
        assertTrue(PdfXmpMetadata.read(plain).isEmpty());
    }

    @Test
    void malformedMetadataFailsTyped() {
        byte[] bad = minimalPdf("<x:xmpmeta><rdf:RDF></x:xmpmeta>".getBytes(StandardCharsets.UTF_8));
        assertThrows(JPDFiumException.class, () -> PdfXmpMetadata.read(bad));
    }

    @Test
    void doctypeAndExternalEntitiesAreRefused(@TempDir Path tempDir) throws Exception {
        Path secret = tempDir.resolve("secret.txt");
        Files.writeString(secret, "TOP-SECRET-VALUE");
        String xxe = "<!DOCTYPE x [<!ENTITY leak SYSTEM \"" + secret.toUri() + "\">]>"
                + "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF xmlns:rdf=\""
                + "http://www.w3.org/1999/02/22-rdf-syntax-ns#\"><rdf:Description "
                + "xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:title>&leak;</dc:title>"
                + "</rdf:Description></rdf:RDF></x:xmpmeta>";
        byte[] pdf = minimalPdf(xxe.getBytes(StandardCharsets.UTF_8));
        assertThrows(JPDFiumException.class, () -> PdfXmpMetadata.read(pdf));
    }

    @Test
    void rawPacketIsDefensivelyCopied() throws Exception {
        PdfXmpMetadata xmp = PdfXmpMetadata.read(fixtureInput()).orElseThrow();
        byte[] first = xmp.rawPacket();
        first[0] = 0;
        assertTrue(xmp.rawPacket()[0] != 0);
    }

    private static byte[] minimalPdf(byte[] xmp) {
        StringBuilder sb = new StringBuilder();
        sb.append("%PDF-1.7\n");
        int[] offsets = new int[5];
        offsets[1] = sb.length();
        sb.append("1 0 obj\n<< /Type /Catalog /Pages 2 0 R")
                .append(xmp == null ? "" : " /Metadata 4 0 R")
                .append(" >>\nendobj\n");
        offsets[2] = sb.length();
        sb.append("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");
        offsets[3] = sb.length();
        sb.append("3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] >>\nendobj\n");
        int maxObj = 3;
        if (xmp != null) {
            offsets[4] = sb.length();
            sb.append("4 0 obj\n<< /Type /Metadata /Subtype /XML /Length ")
                    .append(xmp.length).append(" >>\nstream\n");
            String prefix = sb.toString();
            String suffix = "\nendstream\nendobj\n";
            byte[] prefixBytes = prefix.getBytes(StandardCharsets.ISO_8859_1);
            byte[] suffixBytes = suffix.getBytes(StandardCharsets.ISO_8859_1);
            byte[] pdf = new byte[prefixBytes.length + xmp.length + suffixBytes.length + 200];
            int pos = 0;
            System.arraycopy(prefixBytes, 0, pdf, pos, prefixBytes.length);
            pos += prefixBytes.length;
            System.arraycopy(xmp, 0, pdf, pos, xmp.length);
            pos += xmp.length;
            System.arraycopy(suffixBytes, 0, pdf, pos, suffixBytes.length);
            pos += suffixBytes.length;
            String tail = buildTail(offsets, pos, 4);
            byte[] tailBytes = tail.getBytes(StandardCharsets.ISO_8859_1);
            byte[] out = new byte[pos + tailBytes.length];
            System.arraycopy(pdf, 0, out, 0, pos);
            System.arraycopy(tailBytes, 0, out, pos, tailBytes.length);
            return out;
        }
        offsets[4] = sb.length();
        sb.append("4 0 obj\n<< /Length 0 >>\nstream\n\nendstream\nendobj\n");
        maxObj = 4;
        byte[] body = sb.toString().getBytes(StandardCharsets.ISO_8859_1);
        byte[] tail = buildTail(offsets, body.length, maxObj).getBytes(StandardCharsets.ISO_8859_1);
        byte[] out = new byte[body.length + tail.length];
        System.arraycopy(body, 0, out, 0, body.length);
        System.arraycopy(tail, 0, out, body.length, tail.length);
        return out;
    }

    private static String buildTail(int[] offsets, int xrefPos, int maxObj) {
        StringBuilder sb = new StringBuilder();
        sb.append("xref\n0 ").append(maxObj + 1).append("\n0000000000 65535 f \n");
        for (int i = 1; i <= maxObj; i++) {
            sb.append(String.format("%010d 00000 n \n", offsets[i]));
        }
        sb.append("trailer\n<< /Size ").append(maxObj + 1)
                .append(" /Root 1 0 R >>\nstartxref\n").append(xrefPos).append("\n%%EOF\n");
        return sb.toString();
    }
}
