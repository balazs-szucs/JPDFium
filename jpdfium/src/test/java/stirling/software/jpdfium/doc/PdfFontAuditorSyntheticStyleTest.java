package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.PdfDocument;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Descriptor-claims-vs-program checks for faux bold/italic. The sfnt/CFF
 * cases are pure Java and run without natives; the PDF cases build a real
 * document embedding the regular DejaVu Serif test font under a lying
 * descriptor and skip when PDFium natives are unavailable.
 */
class PdfFontAuditorSyntheticStyleTest {

    private static final int FLAGS_REGULAR = 32;
    private static final int FLAGS_ITALIC = FLAGS_REGULAR | PdfFontAuditor.FLAG_ITALIC;
    private static final int FLAGS_BOLD = FLAGS_REGULAR | PdfFontAuditor.FLAG_FORCE_BOLD;

    // --- pure program-style parsing -------------------------------------

    @Test
    void regularProgramUnderBoldClaimIsSyntheticBold() {
        byte[] program = sfnt(400, 0x40, 0, 0);
        assertTrue(FontProgramStyle.syntheticBold(program, FLAGS_BOLD));
        assertFalse(FontProgramStyle.syntheticItalic(program, FLAGS_BOLD, 0));
    }

    @Test
    void boldProgramUnderBoldClaimIsNotSynthetic() {
        byte[] program = sfnt(700, 0x20, 1, 0);
        assertFalse(FontProgramStyle.syntheticBold(program, FLAGS_BOLD));
    }

    @Test
    void forceBoldFlagIsTheOnlyBoldClaim() {
        // PDFium's weight is StemV-derived (regular italics in the corpus
        // report 610-2140), so it must never claim bold on its own; only
        // the descriptor ForceBold flag does.
        byte[] program = sfnt(400, 0x40, 0, 0);
        assertFalse(FontProgramStyle.claimsBold(FLAGS_REGULAR));
        assertTrue(FontProgramStyle.claimsBold(FLAGS_BOLD));
        assertFalse(FontProgramStyle.claimsBold(-1));
        assertFalse(FontProgramStyle.syntheticBold(program, FLAGS_REGULAR));
    }

    @Test
    void headAndPostWithoutOs2AreUnknownNotSynthetic() {
        // Subsetters that strip OS/2 also zero head.macStyle, so a
        // head/post-only program cannot prove it is regular/upright.
        byte[] program = sfntWithoutOs2(0, 0);
        assertFalse(FontProgramStyle.syntheticBold(program, FLAGS_BOLD));
        assertFalse(FontProgramStyle.syntheticItalic(program, FLAGS_ITALIC, -12));
    }

    @Test
    void regularProgramUnderItalicClaimIsSyntheticItalic() {
        byte[] program = sfnt(400, 0x40, 0, 0);
        assertTrue(FontProgramStyle.syntheticItalic(program, FLAGS_ITALIC, -12));
        // A non-zero ItalicAngle alone is also a claim.
        assertTrue(FontProgramStyle.syntheticItalic(program, FLAGS_REGULAR, -12));
        assertFalse(FontProgramStyle.syntheticItalic(program, FLAGS_REGULAR, 0));
    }

    @Test
    void italicProgramUnderItalicClaimIsNotSynthetic() {
        byte[] program = sfnt(400, 0x1, 2, -12);
        assertFalse(FontProgramStyle.syntheticItalic(program, FLAGS_ITALIC, -12));
    }

    @Test
    void italicAngleAloneInProgramCountsAsItalic() {
        byte[] program = sfnt(400, 0x40, 0, -9);
        assertFalse(FontProgramStyle.syntheticItalic(program, FLAGS_ITALIC, -9));
    }

    @Test
    void anyProgramBoldIndicatorCounts() {
        // OS/2 says regular but macStyle says bold: trust the program.
        byte[] program = sfnt(400, 0x40, 1, 0);
        assertFalse(FontProgramStyle.syntheticBold(program, FLAGS_BOLD));
    }

    @Test
    void unclaimedStylesAreNeverSynthetic() {
        byte[] boldItalic = sfnt(700, 0x21, 3, -12);
        assertFalse(FontProgramStyle.syntheticBold(boldItalic, FLAGS_REGULAR));
        assertFalse(FontProgramStyle.syntheticItalic(boldItalic, FLAGS_REGULAR, 0));
    }

    @Test
    void unknownProgramsAreNeverSynthetic() {
        assertFalse(FontProgramStyle.syntheticBold(null, FLAGS_BOLD));
        assertFalse(FontProgramStyle.syntheticItalic(new byte[0], FLAGS_ITALIC, -12));
        assertFalse(FontProgramStyle.syntheticBold(new byte[] {1, 2, 3, 4}, FLAGS_BOLD));
        byte[] truncated = sfnt(400, 0x40, 0, 0);
        assertFalse(FontProgramStyle.syntheticItalic(
                java.util.Arrays.copyOf(truncated, 20), FLAGS_ITALIC, -12));
    }

    @Test
    void ttcProgramIsParsedFromFirstFace() {
        byte[] face = sfnt(400, 0x40, 0, 0);
        byte[] ttc = new byte[16 + face.length];
        put32(ttc, 0, 0x74746366);
        put16(ttc, 4, 1);
        put32(ttc, 12, 16);
        System.arraycopy(face, 0, ttc, 16, face.length);
        assertTrue(FontProgramStyle.syntheticBold(ttc, FLAGS_BOLD));
    }

    @Test
    void rawCffWithoutShearIsUnknownNotSynthetic() throws Exception {
        assertFalse(FontProgramStyle.syntheticItalic(cff(false), FLAGS_ITALIC, -12));
        assertFalse(FontProgramStyle.syntheticBold(cff(false), FLAGS_BOLD));
    }

    @Test
    void rawCffWithShearedFontMatrixIsRealOblique() throws Exception {
        FontProgramStyle.Style style = FontProgramStyle.fromProgram(cff(true));
        assertTrue(style.italicKnown());
        assertTrue(style.italic());
        assertFalse(FontProgramStyle.syntheticItalic(cff(true), FLAGS_ITALIC, -12));
    }

    // --- end-to-end audit over synthetic PDFs ----------------------------

    @Test
    void auditFlagsDescriptorLiesOverRegularProgram() throws Exception {
        assumeTrue(PdfFontAuditor.isSupported(), "font audit requires real PDFium natives");
        byte[] font;
        try (var in = PdfFontAuditorSyntheticStyleTest.class.getResourceAsStream(
                "/fonts/DejaVuSerif.ttf")) {
            assumeTrue(in != null, "DejaVu Serif test font missing from test resources");
            font = in.readAllBytes();
        }
        assumeTrue(font.length > 0, "DejaVu Serif test font missing");

        PdfFontAuditor.FontInfo faux = auditOne(pdf(font, FLAGS_BOLD | PdfFontAuditor.FLAG_ITALIC, -12));
        assertTrue(faux.embedded(), "test font should be embedded");
        assertTrue(faux.syntheticBold(), "ForceBold over a regular program must be synthetic bold");
        assertTrue(faux.syntheticItalic(), "Italic claim over an upright program must be synthetic italic");

        PdfFontAuditor.FontInfo honest = auditOne(pdf(font, FLAGS_REGULAR, 0));
        assertFalse(honest.syntheticBold());
        assertFalse(honest.syntheticItalic());

        PdfFontAuditor.FontInfo italicOnly = auditOne(pdf(font, FLAGS_ITALIC, -12));
        assertFalse(italicOnly.syntheticBold());
        assertTrue(italicOnly.syntheticItalic());
    }

    private static PdfFontAuditor.FontInfo auditOne(byte[] pdf) {
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            PdfFontAuditor.AuditReport report = PdfFontAuditor.audit(doc);
            assertFalse(report.fonts().isEmpty(), "synthetic PDF should audit one font");
            PdfFontAuditor.FontInfo font = report.fonts().get(0);
            if (font.syntheticBold() || font.syntheticItalic()) {
                assertTrue(report.syntheticFonts().contains(font));
            }
            return font;
        }
    }

    /**
     * Minimal one-page PDF drawing text in a TrueType font whose descriptor
     * carries the given flags/angle over the supplied (regular) program.
     */
    private static byte[] pdf(byte[] fontProgram, int flags, int italicAngle) throws Exception {
        String content = "BT /F1 24 Tf 72 720 Td (Hello faux) Tj ET\n";
        String widths = "600 ".repeat(95).trim();
        byte[][] objects = new byte[8][];
        objects[1] = ascii("<< /Type /Catalog /Pages 2 0 R >>");
        objects[2] = ascii("<< /Type /Pages /Kids [3 0 R] /Count 1 >>");
        objects[3] = ascii("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
                + "/Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>");
        objects[4] = ascii("<< /Type /Font /Subtype /TrueType /BaseFont /DejaVuSerif "
                + "/Encoding /WinAnsiEncoding /FirstChar 32 /LastChar 126 /Widths [" + widths
                + "] /FontDescriptor 6 0 R >>");
        objects[5] = stream(ascii(content), null);
        objects[6] = ascii("<< /Type /FontDescriptor /FontName /DejaVuSerif /Flags " + flags
                + " /FontBBox [-1000 -300 2000 1200] /ItalicAngle " + italicAngle
                + " /Ascent 900 /Descent -300 /CapHeight 700 /StemV 80 /FontFile2 7 0 R >>");
        objects[7] = stream(fontProgram, fontProgram.length);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(ascii("%PDF-1.4\n"));
        long[] offsets = new long[objects.length];
        for (int i = 1; i < objects.length; i++) {
            offsets[i] = out.size();
            out.write(ascii(i + " 0 obj\n"));
            out.write(objects[i]);
            out.write(ascii("\nendobj\n"));
        }
        long xref = out.size();
        StringBuilder tail = new StringBuilder();
        tail.append("xref\n0 ").append(objects.length).append("\n");
        tail.append("0000000000 65535 f \n");
        for (int i = 1; i < objects.length; i++) {
            tail.append(String.format("%010d 00000 n \n", offsets[i]));
        }
        tail.append("trailer\n<< /Size ").append(objects.length)
                .append(" /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        out.write(ascii(tail.toString()));
        return out.toByteArray();
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] stream(byte[] data, Integer length1) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(ascii("<< /Length " + data.length
                + (length1 == null ? "" : " /Length1 " + length1) + " >>\nstream\n"));
        out.write(data);
        out.write(ascii("\nendstream"));
        return out.toByteArray();
    }

    // --- sfnt / CFF builders ---------------------------------------------

    /** Builds a minimal sfnt with OS/2, head and post tables carrying the given style. */
    private static byte[] sfnt(int weight, int fsSelection, int macStyle, int postAngleDegrees) {
        int numTables = 3;
        int directoryEnd = 12 + numTables * 16;
        byte[] os2 = new byte[96];
        put16(os2, 4, weight);
        put16(os2, 62, fsSelection);
        byte[] head = new byte[54];
        put16(head, 44, macStyle);
        byte[] post = new byte[32];
        put32(post, 4, postAngleDegrees << 16);
        byte[][] tables = {os2, head, post};
        String[] tags = {"OS/2", "head", "post"};
        int total = directoryEnd;
        for (byte[] table : tables) total += table.length;
        byte[] out = new byte[total];
        put32(out, 0, 0x00010000);
        put16(out, 4, numTables);
        int offset = directoryEnd;
        for (int i = 0; i < numTables; i++) {
            int entry = 12 + i * 16;
            System.arraycopy(ascii(tags[i]), 0, out, entry, 4);
            put32(out, entry + 8, offset);
            put32(out, entry + 12, tables[i].length);
            System.arraycopy(tables[i], 0, out, offset, tables[i].length);
            offset += tables[i].length;
        }
        return out;
    }

    /** Builds a minimal sfnt with only head and post tables (no OS/2). */
    private static byte[] sfntWithoutOs2(int macStyle, int postAngleDegrees) {
        byte[] head = new byte[54];
        put16(head, 44, macStyle);
        byte[] post = new byte[32];
        put32(post, 4, postAngleDegrees << 16);
        byte[][] tables = {head, post};
        String[] tags = {"head", "post"};
        int numTables = tables.length;
        int directoryEnd = 12 + numTables * 16;
        int total = directoryEnd;
        for (byte[] table : tables) total += table.length;
        byte[] out = new byte[total];
        put32(out, 0, 0x00010000);
        put16(out, 4, numTables);
        int offset = directoryEnd;
        for (int i = 0; i < numTables; i++) {
            int entry = 12 + i * 16;
            System.arraycopy(ascii(tags[i]), 0, out, entry, 4);
            put32(out, entry + 8, offset);
            put32(out, entry + 12, tables[i].length);
            System.arraycopy(tables[i], 0, out, offset, tables[i].length);
            offset += tables[i].length;
        }
        return out;
    }

    /** Builds a minimal raw CFF whose Top DICT FontMatrix optionally shears x by y. */
    private static byte[] cff(boolean sheared) throws Exception {
        ByteArrayOutputStream topDict = new ByteArrayOutputStream();
        // FontMatrix operands as 16.16 fixed (type 255): [0.001 0 c 0.001 0 0]
        int[] operands = {66, 0, sheared ? 14 : 0, 66, 0, 0};
        for (int operand : operands) {
            topDict.write(255);
            topDict.write((operand >>> 24) & 0xff);
            topDict.write((operand >>> 16) & 0xff);
            topDict.write((operand >>> 8) & 0xff);
            topDict.write(operand & 0xff);
        }
        topDict.write(12);
        topDict.write(7);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[] {1, 0, 4, 1}); // version, header size 4, offset size 1
        writeIndex(out, new byte[] {'T', 'e', 's', 't'});
        writeIndex(out, topDict.toByteArray());
        writeIndex(out, new byte[0]);
        writeIndex(out, new byte[0]);
        return out.toByteArray();
    }

    private static void writeIndex(ByteArrayOutputStream out, byte[] object) {
        if (object.length == 0) {
            out.write(0);
            out.write(0);
            return;
        }
        out.write(0);
        out.write(1); // count
        out.write(1); // offset size
        out.write(1); // first offset (1-based)
        out.write(1 + object.length); // end offset
        out.write(object, 0, object.length);
    }

    private static void put16(byte[] bytes, int offset, int value) {
        bytes[offset] = (byte) ((value >>> 8) & 0xff);
        bytes[offset + 1] = (byte) (value & 0xff);
    }

    private static void put32(byte[] bytes, int offset, int value) {
        bytes[offset] = (byte) ((value >>> 24) & 0xff);
        bytes[offset + 1] = (byte) ((value >>> 16) & 0xff);
        bytes[offset + 2] = (byte) ((value >>> 8) & 0xff);
        bytes[offset + 3] = (byte) (value & 0xff);
    }
}
