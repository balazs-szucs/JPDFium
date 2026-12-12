package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfVerifier;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Linearization ("fast web view") through {@link PdfCompressor}: the qpdf
 * pass already supports it, but {@link CompressOptions} never exposed it, so
 * a compress call could not produce a linearized file. The synthesized input
 * stores its streams uncompressed, so the qpdf savings dominate the small
 * linearization overhead and the monotonic (never-larger) contract holds.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfCompressorLinearizeTest {

    // 3 pages, each drawing one uncompressed 400x300 DeviceGray image and a
    // filled rectangle. Stored size is dominated by the raw image bytes.
    private static byte[] synthesizedPdf(boolean pdfAClaim) {
        List<byte[]> objects = new ArrayList<>();
        byte[] metadata = pdfAClaim
                ? streamDict("/Type /Metadata /Subtype /XML",
                        ("<x:xmpmeta><rdf:RDF><rdf:Description pdfaid:part=\"2\" "
                                + "pdfaid:conformance=\"B\"/></rdf:RDF></x:xmpmeta>")
                                .getBytes(StandardCharsets.UTF_8))
                : null;
        // object numbers: 1 catalog, 2 pages, then per page: page, contents, image
        int pagesRoot = 2;
        StringBuilder kids = new StringBuilder();
        for (int p = 0; p < 3; p++) {
            kids.append(3 + p * 3).append(" 0 R ");
        }
        objects.add(("<< /Type /Catalog /Pages " + pagesRoot + " 0 R"
                + (pdfAClaim ? " /Metadata 12 0 R" : "") + " >>").getBytes(StandardCharsets.ISO_8859_1));
        objects.add(("<< /Type /Pages /Kids [" + kids.toString().trim() + "] /Count 3 >>")
                .getBytes(StandardCharsets.ISO_8859_1));
        for (int p = 0; p < 3; p++) {
            int pageNum = 3 + p * 3;
            int contentsNum = pageNum + 1;
            int imageNum = pageNum + 2;
            objects.add(("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
                    + "/Resources << /XObject << /Im0 " + imageNum + " 0 R >> "
                    + "/ExtGState << >> >> /Contents " + contentsNum + " 0 R >>")
                    .getBytes(StandardCharsets.ISO_8859_1));
            String content = "q 400 0 0 300 100 200 cm /Im0 Do Q\n"
                    + "0 0 1 rg 50 50 200 80 re f\n";
            objects.add(stream(content.getBytes(StandardCharsets.ISO_8859_1)));
            byte[] pixels = new byte[400 * 300];
            for (int y = 0; y < 300; y++) {
                for (int x = 0; x < 400; x++) {
                    pixels[y * 400 + x] = (byte) ((x * 31 + y * 17 + p * 7) & 0xFF);
                }
            }
            objects.add(streamDict("/Type /XObject /Subtype /Image /Width 400 /Height 300 "
                    + "/BitsPerComponent 8 /ColorSpace /DeviceGray", pixels));
        }
        if (pdfAClaim) {
            objects.add(metadata);
        }
        return assemble(objects);
    }

    private static byte[] stream(byte[] data) {
        return streamDict("", data);
    }

    private static byte[] streamDict(String dictExtra, byte[] data) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try {
            b.write(("<< " + dictExtra + " /Length " + data.length + " >>stream\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            b.write(data);
            b.write("\nendstream".getBytes(StandardCharsets.ISO_8859_1));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return b.toByteArray();
    }

    private static byte[] assemble(List<byte[]> objects) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            out.write("%PDF-1.5\n%\u00e2\u00e3\u00cf\u00d3\n".getBytes(StandardCharsets.ISO_8859_1));
            long[] offsets = new long[objects.size() + 1];
            for (int i = 0; i < objects.size(); i++) {
                offsets[i + 1] = out.size();
                out.write(((i + 1) + " 0 obj\n").getBytes(StandardCharsets.ISO_8859_1));
                out.write(objects.get(i));
                out.write("\nendobj\n".getBytes(StandardCharsets.ISO_8859_1));
            }
            long xref = out.size();
            StringBuilder trailer = new StringBuilder();
            trailer.append("xref\n0 ").append(objects.size() + 1).append("\n");
            trailer.append("0000000000 65535 f\r\n");
            for (int i = 1; i <= objects.size(); i++) {
                trailer.append(String.format("%010d 00000 n\r\n", offsets[i]));
            }
            trailer.append("trailer\n<< /Size ").append(objects.size() + 1)
                    .append(" /Root 1 0 R /ID [<0123456789ABCDEF0123456789ABCDEF>"
                            + "<0123456789ABCDEF0123456789ABCDEF>] >>\nstartxref\n")
                    .append(xref).append("\n%%EOF\n");
            out.write(trailer.toString().getBytes(StandardCharsets.ISO_8859_1));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }

    private static int[] render(byte[] pdf, int pages) throws Exception {
        List<Integer> argb = new ArrayList<>();
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertEquals(pages, doc.pageCount());
            for (int p = 0; p < pages; p++) {
                BufferedImage img = doc.renderImage(p, 36);
                argb.add(img.getWidth() * 100000 + img.getHeight());
                if (p == 0) {
                    int[] px = img.getRGB(0, 0, img.getWidth(), img.getHeight(), null, 0, img.getWidth());
                    argb.add(px[px.length / 2]);
                    argb.add(px[10]);
                }
            }
        }
        return argb.stream().mapToInt(Integer::intValue).toArray();
    }

    @Test
    void linearizeProducesSmallerLinearizedValidOutput(@TempDir Path dir) throws Exception {
        byte[] input = synthesizedPdf(false);
        PdfCompressor.CompressResultWithBytes linearized;
        PdfCompressor.CompressResultWithBytes plain;
        try (PdfDocument doc = PdfDocument.open(input)) {
            linearized = PdfCompressor.compress(doc, CompressOptions.builder()
                    .preset(CompressPreset.LOSSLESS)
                    .linearize(true)
                    .build());
        }
        try (PdfDocument doc = PdfDocument.open(input)) {
            plain = PdfCompressor.compress(doc, CompressOptions.builder()
                    .preset(CompressPreset.LOSSLESS)
                    .build());
        }

        // Size gate: strictly smaller than the stored-stream input, and the
        // linearization overhead over the plain qpdf result stays small.
        assertTrue(linearized.bytes().length < input.length,
                "linearized output must be smaller: " + linearized.bytes().length
                        + " vs input " + input.length);
        assertTrue(linearized.bytes().length >= plain.bytes().length,
                "linearized output should not beat the plain qpdf result: "
                        + linearized.bytes().length + " vs " + plain.bytes().length);
        assertTrue(linearized.bytes().length - plain.bytes().length < 8192,
                "linearization overhead must stay small for this input: "
                        + (linearized.bytes().length - plain.bytes().length));

        // Validity + fidelity gates: page count, linearization marker, and an
        // unchanged low-DPI rendering (the pass is structural/lossless here).
        assertEquals(3, PdfVerifier.pageCount(linearized.bytes(), "linearized"));
        assertTrue(PdfLinearizer.isLinearized(linearized.bytes()),
                "output must carry the /Linearized dictionary");
        assertFalse(PdfLinearizer.isLinearized(plain.bytes()),
                "without the option the output must not be linearized");
        assertTrue(linearized.result().actions().stream()
                        .anyMatch(a -> a.contains("linearized")),
                "the linearization must be reported: " + linearized.result().actions());
        assertArrayEquals(render(input, 3), render(linearized.bytes(), 3),
                "linearized rendering must match the input");

        // Optional human fixture: -Dghfeat.fixture.dir=/abs/synth/linearize
        String fixtureDir = System.getProperty("ghfeat.fixture.dir");
        if (fixtureDir != null) {
            Path fixture = Path.of(fixtureDir);
            Files.createDirectories(fixture);
            Files.write(fixture.resolve("input.pdf"), input);
            Files.write(fixture.resolve("compressed.pdf"), linearized.bytes());
            Files.writeString(fixture.resolve("PLAIN-SIZES.txt"),
                    "input=" + input.length + "\nplain=" + plain.bytes().length
                            + "\nlinearized=" + linearized.bytes().length + "\n");
        }
    }

    @Test
    void linearizeIsSkippedForPdfAClaim(@TempDir Path dir) throws Exception {
        byte[] input = synthesizedPdf(true);
        PdfCompressor.CompressResultWithBytes out;
        try (PdfDocument doc = PdfDocument.open(input)) {
            out = PdfCompressor.compress(doc, CompressOptions.builder()
                    .preset(CompressPreset.LOSSLESS)
                    .linearize(true)
                    .build());
        }
        assertFalse(PdfLinearizer.isLinearized(out.bytes()),
                "PDF/A-claimed output must not be linearized");
        assertTrue(out.bytes().length <= input.length, "must never inflate");
        assertEquals(3, PdfVerifier.pageCount(out.bytes(), "pdfA-linearize-skip"));
        assertTrue(out.result().warnings().stream()
                        .anyMatch(w -> w.contains("linearization skipped")
                                && w.contains("PDF/A")),
                "the skip must be reported: " + out.result().warnings());
    }
}
