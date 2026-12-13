package stirling.software.jpdfium.doc;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDTrueTypeFont;
import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.fonts.FontNormalizer;
import stirling.software.jpdfium.panama.FontLib;
import stirling.software.jpdfium.panama.NativeRuntime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * TrueType collections ({@code ttcf}) as embedded {@code /FontFile2} programs and as raw
 * font bytes. A collection has no face index in a PDF, and every native loader opens face 0
 * silently, so any API without a face selector must refuse a multi-face collection instead
 * of returning the first face's glyphs - and {@code embed} must refuse a collection
 * with no face matching its {@code /BaseFont} key.
 */
class Fd603TtcFontTest {

    private static byte[] liberationSans() throws Exception {
        return PdfFontEmbedder.bundledProgram("LiberationSans-Regular.ttf.xz");
    }

    private static byte[] liberationSerif() throws Exception {
        return PdfFontEmbedder.bundledProgram("LiberationSerif-Regular.ttf.xz");
    }

    private static byte[] dejavuSerif() throws Exception {
        try (InputStream in = Fd603TtcFontTest.class.getResourceAsStream("/fonts/DejaVuSerif.ttf")) {
            assertNotNull(in, "DejaVuSerif test font");
            return in.readAllBytes();
        }
    }

    /** Wrap standalone fonts in a {@code ttcf} header, relocating each face's table offsets. */
    private static byte[] buildTtc(byte[][] faces) {
        int header = 12 + 4 * faces.length;
        int[] offsets = new int[faces.length];
        int pos = header;
        for (int i = 0; i < faces.length; i++) {
            pos = (pos + 3) & ~3;
            offsets[i] = pos;
            pos += faces[i].length;
        }
        ByteBuffer out = ByteBuffer.allocate(pos);
        out.putInt(0x74746366).putInt(0x00010000).putInt(faces.length);
        for (int offset : offsets) out.putInt(offset);
        for (int i = 0; i < faces.length; i++) {
            out.put(offsets[i], faces[i], 0, faces[i].length);
            int tables = ByteBuffer.wrap(faces[i]).getShort(4) & 0xFFFF;
            for (int t = 0; t < tables; t++) {
                int record = offsets[i] + 12 + 16 * t + 8;
                out.putInt(record, out.getInt(record) + offsets[i]);
            }
        }
        return out.array();
    }

    /** Minimal simple-font PDF whose {@code /FontFile2} stream is {@code program}. */
    private static byte[] pdfWithProgram(String baseFont, byte[] program) throws Exception {
        byte[] content = "BT /F1 24 Tf 72 700 Td (FD603TTC) Tj ET"
                .getBytes(StandardCharsets.US_ASCII);
        String widths = "600 ".repeat(95).trim();
        String[] objects = {
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R"
                    + " /Resources << /Font << /F1 5 0 R >> >> >>",
            null,
            "<< /Type /Font /Subtype /TrueType /BaseFont /" + baseFont
                    + " /Encoding /WinAnsiEncoding /FirstChar 32 /LastChar 126 /Widths [" + widths
                    + "] /FontDescriptor 6 0 R >>",
            "<< /Type /FontDescriptor /FontName /" + baseFont + " /Flags 32"
                    + " /FontBBox [0 -200 1000 900] /ItalicAngle 0 /Ascent 800 /Descent -200"
                    + " /CapHeight 700 /StemV 80 /FontFile2 7 0 R >>",
            null,
        };
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("%PDF-1.4\n".getBytes(StandardCharsets.US_ASCII));
        int[] offsets = new int[objects.length];
        for (int i = 0; i < objects.length; i++) {
            if (i == 3) {
                objects[i] = "<< /Length " + content.length + " >>\nstream\n"
                        + new String(content, StandardCharsets.US_ASCII) + "\nendstream";
            } else if (i == 6) {
                ByteArrayOutputStream head = new ByteArrayOutputStream();
                head.write(("<< /Length " + program.length + " /Length1 " + program.length
                        + " >>\nstream\n").getBytes(StandardCharsets.US_ASCII));
                head.write(program);
                head.write("\nendstream".getBytes(StandardCharsets.US_ASCII));
                objects[i] = head.toString(StandardCharsets.ISO_8859_1);
            }
            offsets[i] = out.size();
            out.write(((i + 1) + " 0 obj\n").getBytes(StandardCharsets.US_ASCII));
            out.write(objects[i].getBytes(StandardCharsets.ISO_8859_1));
            out.write("\nendobj\n".getBytes(StandardCharsets.US_ASCII));
        }
        int xref = out.size();
        StringBuilder tail = new StringBuilder("xref\n0 8\n0000000000 65535 f \n");
        for (int offset : offsets) tail.append("%010d 00000 n \n".formatted(offset));
        tail.append("trailer\n<< /Size 8 /Root 1 0 R >>\nstartxref\n")
                .append(xref)
                .append("\n%%EOF\n");
        out.write(tail.toString().getBytes(StandardCharsets.US_ASCII));
        return out.toByteArray();
    }

    private static PDTrueTypeFont trueTypeFont(byte[] pdf) throws Exception {
        PDDocument doc = Loader.loadPDF(pdf);
        PDFont font = doc.getPage(0).getResources().getFont(COSName.getPDFName("F1"));
        assertTrue(font instanceof PDTrueTypeFont, "expected PDTrueTypeFont, got " + font);
        return (PDTrueTypeFont) font;
    }

    private static byte[] embeddedProgram(byte[] pdf) throws Exception {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            PDTrueTypeFont font = (PDTrueTypeFont) doc.getPage(0).getResources()
                    .getFont(COSName.getPDFName("F1"));
            return font.getFontDescriptor().getFontFile2().toByteArray();
        }
    }

    @Test
    void multiFaceCollectionIsRejectedByRawByteApis() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real native library");
        byte[] ttc = buildTtc(new byte[][] {liberationSans(), dejavuSerif()});

        IllegalArgumentException subset = assertThrows(IllegalArgumentException.class,
                () -> FontNormalizer.subset(ttc, new int[] {'A'}, true));
        assertTrue(subset.getMessage().contains("collection"), subset.getMessage());
        assertThrows(IllegalArgumentException.class, () -> FontLib.classify(ttc));
        assertThrows(IllegalArgumentException.class,
                () -> FontLib.coversText(ttc, new int[] {'A'}));
        assertThrows(IllegalArgumentException.class, () -> FontLib.shapeText(ttc, "A", 12f));

        // Controls: the same calls succeed on a single face and on its one-face collection,
        // and the collection unwraps to exactly that face (face selection is unambiguous).
        byte[] face = dejavuSerif();
        String expected = FontLib.classify(face);
        assertTrue(expected.contains("\"family\":\"DejaVu Serif\""), expected);
        byte[] single = buildTtc(new byte[][] {face});
        assertEquals(expected, FontLib.classify(single));
        assertFalse(FontLib.shapeText(single, "A", 12f).isEmpty());
        assertTrue(FontLib.coversText(single, new int[] {'A'})[0]);
        byte[] subsetted = FontNormalizer.subset(single, new int[] {'A'}, true);
        assertTrue(FontLib.classify(subsetted).contains("\"family\":\"DejaVu Serif\""));
    }

    @Test
    void embedSelectsTheNamedFaceFromACollection() throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font embedding unavailable");
        byte[] face = dejavuSerif();
        byte[] ttc = buildTtc(new byte[][] {liberationSans(), face});
        byte[] pdf = pdfWithProgram("DejaVuSerif", face);

        byte[] out = PdfFontEmbedder.embed(pdf, Map.of("DejaVuSerif", ttc));
        byte[] program = embeddedProgram(out);
        assertFalse(Arrays.equals(program, ttc), "the collection itself must not be embedded");
        assertTrue(program.length >= 4 && program[0] == 0 && program[1] == 1,
                "embedded program must be a standalone sfnt, not a ttcf header");
        String info = FontLib.classify(program);
        assertTrue(info.contains("\"family\":\"DejaVu Serif\""),
                "embed must select the DejaVuSerif face (index 1), got " + info);
        assertTrue(info.contains("\"num_glyphs\":3528"), info);
    }

    @Test
    void embedRefusesACollectionWithNoMatchingFace() throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font embedding unavailable");
        byte[] ttc = buildTtc(new byte[][] {liberationSans(), liberationSerif()});
        byte[] pdf = pdfWithProgram("DejaVuSerif", dejavuSerif());

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> PdfFontEmbedder.embed(pdf, Map.of("DejaVuSerif", ttc)));
        assertTrue(failure.getMessage().contains("DejaVuSerif"), failure.getMessage());
        assertTrue(failure.getMessage().contains("no face matching"), failure.getMessage());
    }

    @Test
    void embeddedCollectionTrio() throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font embedding unavailable");
        assumeTrue(NativeRuntime.isFull(), "needs real native library for classify control");
        byte[] face = dejavuSerif();
        byte[] ttc = buildTtc(new byte[][] {liberationSans(), face});

        // Control: a standalone face as FontFile2 parses as the embedded font.
        byte[] control = pdfWithProgram("DejaVuSerif", face);
        try (PDDocument doc = Loader.loadPDF(control)) {
            PDTrueTypeFont font = (PDTrueTypeFont) doc.getPage(0).getResources()
                    .getFont(COSName.getPDFName("F1"));
            assertFalse(font.isDamaged(), "single-face FontFile2 must parse in PDFBox");
            assertNotNull(font.getTrueTypeFont());
        }

        // Damaged: the whole collection as FontFile2. PDFBox cannot read an sfnt at a ttcf
        // header (no picker by /BaseFont), and PDFium/MuPDF silently take face 0 instead.
        byte[] damaged = pdfWithProgram("DejaVuSerif", ttc);
        try (PDDocument doc = Loader.loadPDF(damaged)) {
            PDTrueTypeFont font = (PDTrueTypeFont) doc.getPage(0).getResources()
                    .getFont(COSName.getPDFName("F1"));
            assertTrue(font.isDamaged() || font.getTrueTypeFont() == null,
                    "ttcf FontFile2 must not parse as a single embedded font in PDFBox");
        }

        // Repaired: embed narrows the collection to the named face as a standalone program.
        byte[] repaired = PdfFontEmbedder.embed(damaged, Map.of("DejaVuSerif", ttc));
        try (PDDocument doc = Loader.loadPDF(repaired)) {
            PDTrueTypeFont font = (PDTrueTypeFont) doc.getPage(0).getResources()
                    .getFont(COSName.getPDFName("F1"));
            assertFalse(font.isDamaged(), "repaired FontFile2 must parse in PDFBox");
            byte[] program = font.getFontDescriptor().getFontFile2().toByteArray();
            assertTrue(FontLib.classify(program).contains("\"family\":\"DejaVu Serif\""));
        }
    }
}
