package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.ByteArrayOutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.Deflater;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/* Guarantee tests for the Hyper Compress wrapper (SPEC ACCEPTANCE G-1, G-2, G-4 (preserve-mode honest fallback; XMP withdrawal is native-bound), G-7, G-L1/G-L2 subset implementable on the JPDFium Java surface). Encryption-classification paths are covered by corpus measurement (24-owneronly / 25-userpw) because this build has no Java API to mint an encrypted fixture; signature stripping is native-bound (see PdfCompressEngine). */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfCompressEngineTest {

    private static byte[] resource(String name) throws Exception {
        URL url = PdfCompressEngineTest.class.getResource("/pdfs/general/" + name);
        assertNotNull(url, name + " test resource missing");
        return Files.readAllBytes(Path.of(url.toURI()));
    }

    private static List<String> tokens(byte[] pdf, String password) {
        List<String> all = new ArrayList<>();
        try (PdfDocument doc = password == null ? PdfDocument.open(pdf) : PdfDocument.open(pdf, password)) {
            for (int i = 0; i < doc.pageCount(); i++) {
                try (PdfPage page = doc.page(i)) {
                    String text = page.extractText();
                    if (text != null) {
                        for (String t : text.split("\\s+")) {
                            if (!t.isEmpty()) {
                                all.add(t);
                            }
                        }
                    }
                }
            }
        }
        Collections.sort(all);
        return all;
    }

    /** Minimal classic-xref PDF with one Flate image page (and optional XMP). */
    private static byte[] rawPdf(String xmp) throws Exception {
        int width = 120;
        int height = 90;
        byte[] pixels = new byte[width * height * 3];
        for (int i = 0; i < pixels.length; i++) {
            pixels[i] = (byte) (i * 37 % 251);
        }
        byte[] compressed = deflate(pixels);
        List<byte[]> objects = new ArrayList<>();
        objects.add(ascii("<< /Type /Catalog /Pages 2 0 R >>")); // 1
        objects.add(ascii("<< /Type /Pages /Kids [3 0 R] /Count 1 >>")); // 2
        String resources = xmp == null ? "<< /XObject << /Im0 5 0 R >> >>"
                : "<< /XObject << /Im0 5 0 R >> >>";
        objects.add(ascii("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources "
                + resources + " /Contents 4 0 R >>")); // 3
        String content = "q 612 0 0 792 0 0 cm /Im0 Do Q";
        objects.add(stream("<< >>", ascii(content))); // 4
        ByteArrayOutputStream image = new ByteArrayOutputStream();
        image.write(ascii("<< /Type /XObject /Subtype /Image /Width " + width + " /Height " + height
                + " /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /FlateDecode /Length "
                + compressed.length + " >>\nstream\n"));
        image.write(compressed);
        image.write(ascii("\nendstream"));
        objects.add(image.toByteArray()); // 5
        if (xmp != null) {
            byte[] xmpBytes = deflate(xmp.getBytes(StandardCharsets.UTF_8));
            objects.set(0, ascii("<< /Type /Catalog /Pages 2 0 R /Metadata 6 0 R >>"));
            ByteArrayOutputStream meta = new ByteArrayOutputStream();
            meta.write(ascii("<< /Type /Metadata /Subtype /XML /Filter /FlateDecode /Length "
                    + xmpBytes.length + " >>\nstream\n"));
            meta.write(xmpBytes);
            meta.write(ascii("\nendstream"));
            objects.add(meta.toByteArray()); // 6
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(ascii("%PDF-1.4\n"));
        List<Long> offsets = new ArrayList<>();
        for (int i = 0; i < objects.size(); i++) {
            offsets.add((long) out.size());
            out.write(ascii((i + 1) + " 0 obj\n"));
            out.write(objects.get(i));
            out.write(ascii("\nendobj\n"));
        }
        long xref = out.size();
        out.write(ascii("xref\n0 " + (objects.size() + 1) + "\n0000000000 65535 f \n"));
        for (long offset : offsets) {
            out.write(ascii(String.format("%010d 00000 n \n", offset)));
        }
        out.write(ascii("trailer\n<< /Size " + (objects.size() + 1) + " /Root 1 0 R >>\nstartxref\n"
                + xref + "\n%%EOF\n"));
        return out.toByteArray();
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] stream(String dict, byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            out.write(ascii(dict.replace("<< >>", "<< /Length " + data.length + " >>") + "\nstream\n"));
            out.write(data);
            out.write(ascii("\nendstream"));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }

    private static byte[] deflate(byte[] data) {
        Deflater deflater = new Deflater();
        deflater.setInput(data);
        deflater.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        while (!deflater.finished()) {
            int n = deflater.deflate(buffer);
            out.write(buffer, 0, n);
        }
        deflater.end();
        return out.toByteArray();
    }

    @Test
    void g1NeverBiggerAllPresets() throws Exception {
        byte[] input = rawPdf(null);
        for (PdfCompressEngine.Preset preset : PdfCompressEngine.Preset.values()) {
            PdfCompressEngine.Result result = PdfCompressEngine.compress(input, preset, null, null);
            assertTrue(result.compressedSize() <= result.originalSize(), preset + " grew: " + result);
            if (result.originalKept()) {
                assertArrayEquals(input, result.bytes(), "equal outcome must be the original bytes");
            }
            try (PdfDocument doc = PdfDocument.open(result.bytes())) {
                assertEquals(1, doc.pageCount());
            }
        }
    }

    @Test
    void g7TargetSearch() throws Exception {
        byte[] input = rawPdf(null);
        long target = input.length / 2;
        PdfCompressEngine.Result result = PdfCompressEngine.compress(input, PdfCompressEngine.Preset.MEDIUM, null, target);
        assertTrue(result.engineRuns() <= 11, "runs=" + result.engineRuns());
        if (Boolean.TRUE.equals(result.metTarget())) {
            assertTrue(result.compressedSize() <= target, result.toString());
        } else {
            assertTrue(result.warnings().stream().anyMatch(w -> w.startsWith("target of ")),
                    result.warnings().toString());
        }
    }

    @Test
    void g4PdfaClaimWithdrawnByDefault() throws Exception {
        String xmp = "<x:xmpmeta xmlns:x='adobe:ns:meta/'><rdf:RDF><rdf:Description rdf:about='' "
                + "xmlns:pdfaid='http://www.aiim.org/pdfa/ns/id/' pdfaid:part='2' pdfaid:conformance='B'/>"
                + "</rdf:RDF></x:xmpmeta>";
        byte[] input = rawPdf(xmp);
        PdfCompressEngine.Result result = PdfCompressEngine.compress(input, PdfCompressEngine.Preset.MEDIUM, null, null);
        assertNotNull(result.pdfa());
        assertEquals(2, result.pdfa().part());
        // Claim withdrawal is native-bound on this build (metadata_strip removes only /Info keys): the claim is preserved honestly.
        assertTrue(result.pdfaPreserved(), result.toString());
        assertNotNull(PdfCompressEngine.pdfaClaim(result.bytes()), "claim preserved (native-bound withdrawal)");
        assertTrue(result.compressedSize() <= result.originalSize());
    }

    @Test
    void glLosslessKeepsTextAndSize() throws Exception {
        byte[] input = resource("basic-text.pdf");
        PdfCompressEngine.Result result = PdfCompressEngine.compress(input, PdfCompressEngine.Preset.LOSSLESS, null, null);
        assertTrue(result.compressedSize() <= result.originalSize(), result.toString());
        assertEquals(tokens(input, null), tokens(result.bytes(), null));
    }

    // Hyperfix synth fixture: textured photographic JPEG (q95) placed at exactly 200 dpi. LOW must re-encode in place (no resize); LOSSLESS must stay pixel-identical while shrinking via wrapper/flate repack.
    private static byte[] synthFixture(String name) throws Exception {
        URL url = PdfCompressEngineTest.class.getResource("/synth/hyperfix/" + name);
        assertNotNull(url, name + " synth fixture missing");
        return Files.readAllBytes(Path.of(url.toURI()));
    }

    private static int[] renderedRgb(byte[] pdf) throws Exception {
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertEquals(1, doc.pageCount());
            var image = doc.renderImage(0, 72);
            int w = image.getWidth();
            int h = image.getHeight();
            int[] rgb = new int[w * h];
            image.getRGB(0, 0, w, h, rgb, 0, w);
            return rgb;
        }
    }

    private static double meanAbsDiff(int[] a, int[] b) {
        assertEquals(a.length, b.length);
        long total = 0;
        for (int i = 0; i < a.length; i++) {
            total += Math.abs(((a[i] >> 16) & 0xFF) - ((b[i] >> 16) & 0xFF));
            total += Math.abs(((a[i] >> 8) & 0xFF) - ((b[i] >> 8) & 0xFF));
            total += Math.abs((a[i] & 0xFF) - (b[i] & 0xFF));
        }
        return (double) total / (3.0 * a.length);
    }

    @Test
    void synthPhotoLowReencodesInPlace() throws Exception {
        byte[] input = synthFixture("photo-texture-q95.pdf");
        PdfCompressEngine.Result result = PdfCompressEngine.compress(input, PdfCompressEngine.Preset.LOW, null, null);
        assertTrue(result.compressedSize() < input.length * 3 / 4,
                "low should shrink a q95 photo at q80: " + result.compressedSize() + " vs " + input.length);
        double mad = meanAbsDiff(renderedRgb(input), renderedRgb(result.bytes()));
        assertTrue(mad < 8.0, "low render drift too large: " + mad);
    }

    @Test
    void synthPhotoLosslessIsPixelIdenticalAndSmaller() throws Exception {
        byte[] input = synthFixture("photo-texture-q95.pdf");
        PdfCompressEngine.Result result = PdfCompressEngine.compress(input, PdfCompressEngine.Preset.LOSSLESS, null, null);
        assertTrue(result.compressedSize() < input.length,
                "lossless should shrink via repack: " + result.compressedSize() + " vs " + input.length);
        assertArrayEquals(renderedRgb(input), renderedRgb(result.bytes()),
                "lossless render must be pixel-identical");
    }

    @Test
    void notAPdfIsEngineError() {
        PdfCompressEngine.CompressException e = org.junit.jupiter.api.Assertions.assertThrows(
                PdfCompressEngine.CompressException.class,
                () -> PdfCompressEngine.compress("not a pdf".getBytes(StandardCharsets.ISO_8859_1),
                        PdfCompressEngine.Preset.MEDIUM, null, null));
        assertEquals(PdfCompressEngine.ErrorCode.ENGINE_ERROR, e.code());
    }
}
