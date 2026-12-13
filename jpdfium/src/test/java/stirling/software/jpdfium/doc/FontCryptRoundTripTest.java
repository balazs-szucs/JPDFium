package stirling.software.jpdfium.doc;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSNumber;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Type 1 eexec/CharString encryption must survive embedding byte-for-byte.
 *
 * <p>The synthetic donor below builds a real (tiny) Type 1 program in test code: the cleartext
 * header, an eexec section encrypted with the Type 1 cipher (key 55665, 4-byte lenIV) and
 * CharStrings encrypted with the CharString key 4330. Two encodings of the same program are
 * embedded: a
 * hex-encoded PFA whose ciphertext happens to end in a {@code 0} nibble, and a PFB carrying the
 * identical clear/ciphertext/tail segments. Both must produce the identical FontFile stream,
 * with /Length1-3 describing that stream, the decrypted eexec plaintext intact, and identical
 * widths and rendering. The PFA case is the regression: the native splitter used to strip the
 * trailing hex {@code 0} together with the 512 cleartext padding zeros before cleartomark,
 * truncating the encrypted section by one byte.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class FontCryptRoundTripTest {

    private static final byte[] CLEAR =
            ("%!PS-AdobeFont-1.0: ProbeSans 1.0\n"
                            + "11 dict begin\n"
                            + "/FontType 1 def\n"
                            + "/FontMatrix [0.001 0 0 0.001 0 0] readonly def\n"
                            + "/FontName /ProbeSans def\n"
                            + "/FontBBox {0 0 500 700} readonly def\n"
                            + "/Encoding StandardEncoding def\n"
                            + "currentdict end\n"
                            + "currentfile eexec\n")
                    .getBytes(StandardCharsets.ISO_8859_1);

    private static final byte[] TAIL =
            ("\n" + "0".repeat(512) + "\ncleartomark\n{0 restore}if\n%%EOF\n")
                    .getBytes(StandardCharsets.ISO_8859_1);

    /** The eexec ciphertext shared by the PFA and PFB donors; its last byte ends in a 0 nibble. */
    private static byte[] ciphertext() {
        byte[] plain = eexecPlain();
        for (int trial = 0; trial < 10000; trial++) {
            byte[] prefix = {(byte) trial, (byte) (trial >> 8), 0x11, 0x22};
            byte[] joined = new byte[prefix.length + plain.length];
            System.arraycopy(prefix, 0, joined, 0, prefix.length);
            System.arraycopy(plain, 0, joined, prefix.length, plain.length);
            byte[] encrypted = type1Cipher(joined, 55665);
            if ((encrypted[encrypted.length - 1] & 0x0f) == 0) {
                return encrypted;
            }
        }
        throw new AssertionError("no lenIV prefix makes the ciphertext end in a 0 nibble");
    }

    private static byte[] eexecPlain() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeAscii(out, "dup\n/Private 8 dict dup begin\n"
                + "/RD{string currentfile exch readstring pop}executeonly def\n"
                + "/ND{noaccess def}executeonly def\n"
                + "/NP{noaccess put}executeonly def\n"
                + "/lenIV 4 def\nend\nreadonly put\n"
                + "/CharStrings 3 dict dup begin\n");
        writeCharString(out, ".notdef", glyph(500, false));
        writeCharString(out, "space", glyph(250, false));
        writeCharString(out, "A", glyph(500, true));
        writeAscii(out, "end\nend\nreadonly pop\n"
                + "dup /FontName get exch definefont pop\n"
                + "mark currentfile closefile\n");
        return out.toByteArray();
    }

    private static void writeCharString(ByteArrayOutputStream out, String name, byte[] plain) {
        byte[] lenIv = {(byte) 0xAA, (byte) 0xBB, (byte) 0xCC, (byte) 0xDD};
        byte[] joined = new byte[lenIv.length + plain.length];
        System.arraycopy(lenIv, 0, joined, 0, lenIv.length);
        System.arraycopy(plain, 0, joined, lenIv.length, plain.length);
        // CharStrings use key 4330 under a 4-byte lenIV; the eexec key 55665 is a different key.
        byte[] encrypted = type1Cipher(joined, 4330);
        writeAscii(out, "/" + name + " " + encrypted.length + " RD ");
        out.writeBytes(encrypted);
        writeAscii(out, " ND\n");
    }

    /** Type 1 charstring: sbx wx hsbw, then either endchar or one closed triangular outline. */
    private static byte[] glyph(int width, boolean outline) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeNumber(out, 0);
        writeNumber(out, width);
        out.write(13); // hsbw
        if (outline) {
            writeNumber(out, 0);
            writeNumber(out, 0);
            out.write(21); // rmoveto
            writeNumber(out, 250);
            writeNumber(out, 700);
            out.write(5); // rlineto
            writeNumber(out, 250);
            writeNumber(out, -700);
            out.write(5); // rlineto
            out.write(9); // closepath
        }
        out.write(14); // endchar
        return out.toByteArray();
    }

    /** Type 1 charstring number encoding (255 introduces a plain 32-bit integer, not fixed point). */
    private static void writeNumber(ByteArrayOutputStream out, int value) {
        if (value >= -107 && value <= 107) {
            out.write(value + 139);
        } else if (value >= 108 && value <= 1131) {
            int v = value - 108;
            out.write(247 + (v >> 8));
            out.write(v & 0xff);
        } else if (value >= -1131 && value <= -108) {
            int v = -108 - value;
            out.write(251 + (v >> 8));
            out.write(v & 0xff);
        } else {
            out.write(255);
            out.write(value >>> 24);
            out.write(value >>> 16);
            out.write(value >>> 8);
            out.write(value);
        }
    }

    /** Type 1 encryption: each byte is XORed with the high byte of a rolling 16-bit state. */
    private static byte[] type1Cipher(byte[] data, int key) {
        byte[] out = new byte[data.length];
        int r = key;
        for (int i = 0; i < data.length; i++) {
            int cipher = (data[i] & 0xff) ^ (r >> 8);
            out[i] = (byte) cipher;
            r = ((cipher + r) * 52845 + 22719) & 0xffff;
        }
        return out;
    }

    private static byte[] type1Decipher(byte[] data, int key) {
        byte[] out = new byte[data.length];
        int r = key;
        for (int i = 0; i < data.length; i++) {
            int cipher = data[i] & 0xff;
            out[i] = (byte) (cipher ^ (r >> 8));
            r = ((cipher + r) * 52845 + 22719) & 0xffff;
        }
        return out;
    }

    private static byte[] pfaDonor(byte[] ciphertext) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(CLEAR);
        for (int i = 0; i < ciphertext.length; i += 30) {
            if (i > 0) out.write('\n');
            for (int j = i; j < Math.min(i + 30, ciphertext.length); j++) {
                out.write(Character.forDigit((ciphertext[j] >> 4) & 0xf, 16));
                out.write(Character.forDigit(ciphertext[j] & 0xf, 16));
            }
        }
        out.writeBytes(TAIL);
        return out.toByteArray();
    }

    private static byte[] pfbDonor(byte[] ciphertext) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeSegment(out, 1, CLEAR);
        writeSegment(out, 2, ciphertext);
        writeSegment(out, 1, TAIL);
        out.write(0x80);
        out.write(3);
        return out.toByteArray();
    }

    private static void writeSegment(ByteArrayOutputStream out, int type, byte[] payload) {
        out.write(0x80);
        out.write(type);
        out.write(payload.length);
        out.write(payload.length >>> 8);
        out.write(payload.length >>> 16);
        out.write(payload.length >>> 24);
        out.writeBytes(payload);
    }

    private static void writeAscii(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.ISO_8859_1));
    }

    /** Helvetica text with no widths or descriptor, so the embedder must derive both. */
    private static byte[] probePdf() throws Exception {
        byte[] pdf;
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 24);
                content.newLineAtOffset(72, 720);
                content.showText("A A");
                content.endText();
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            pdf = out.toByteArray();
        }
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            COSName fontName = doc.getPage(0).getResources().getFontNames().iterator().next();
            COSDictionary font = doc.getPage(0).getResources().getFont(fontName).getCOSObject();
            font.removeItem(COSName.WIDTHS);
            font.removeItem(COSName.FIRST_CHAR);
            font.removeItem(COSName.LAST_CHAR);
            font.removeItem(COSName.FONT_DESC);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private record Embedded(
            byte[] program, int length1, int length2, int length3, COSArray widths, String streamSubtype) {}

    private static Embedded embeddedFont(byte[] pdf) throws Exception {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            var font = doc.getPage(0).getResources()
                    .getFont(doc.getPage(0).getResources().getFontNames().iterator().next());
            var descriptor = font.getFontDescriptor();
            assertNotNull(descriptor, "embedder must add a font descriptor");
            var programStream = descriptor.getFontFile3() != null
                    ? descriptor.getFontFile3()
                    : descriptor.getFontFile() != null
                            ? descriptor.getFontFile()
                            : descriptor.getFontFile2();
            assertNotNull(programStream, "font program must be embedded");
            COSDictionary stream = (COSDictionary) programStream.getCOSObject();
            byte[] program;
            try (var in = programStream.createInputStream()) {
                program = in.readAllBytes();
            }
            COSArray widths = (COSArray) font.getCOSObject().getDictionaryObject(COSName.WIDTHS);
            COSName subtype = stream.getCOSName(COSName.SUBTYPE);
            return new Embedded(
                    program,
                    stream.getInt(COSName.LENGTH1),
                    stream.getInt(COSName.LENGTH2),
                    stream.getInt(COSName.LENGTH3),
                    widths,
                    subtype == null ? "" : subtype.getName());
        }
    }

    private static long differingPixels(BufferedImage a, BufferedImage b) {
        if (a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) return Long.MAX_VALUE;
        int[] pa = a.getRGB(0, 0, a.getWidth(), a.getHeight(), null, 0, a.getWidth());
        int[] pb = b.getRGB(0, 0, b.getWidth(), b.getHeight(), null, 0, b.getWidth());
        long diff = 0;
        for (int i = 0; i < pa.length; i++) {
            if (pa[i] != pb[i]) diff++;
        }
        return diff;
    }

    @Test
    void pfaEndingInZeroNibbleEmbedsIdenticallyToPfb() throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font embedding unavailable");
        byte[] ciphertext = ciphertext();
        assertEquals(0, ciphertext[ciphertext.length - 1] & 0x0f, "donor must end in a 0 nibble");

        byte[] input = probePdf();
        byte[] expected = new byte[CLEAR.length + ciphertext.length + TAIL.length];
        System.arraycopy(CLEAR, 0, expected, 0, CLEAR.length);
        System.arraycopy(ciphertext, 0, expected, CLEAR.length, ciphertext.length);
        System.arraycopy(TAIL, 0, expected, CLEAR.length + ciphertext.length, TAIL.length);

        Embedded fromPfa =
                embeddedFont(PdfFontEmbedder.embed(input, Map.of("Helvetica", pfaDonor(ciphertext))));
        Embedded fromPfb =
                embeddedFont(PdfFontEmbedder.embed(input, Map.of("Helvetica", pfbDonor(ciphertext))));

        assertArrayEquals(expected, fromPfa.program(), "PFA FontFile must be clear+ciphertext+tail");
        assertArrayEquals(fromPfb.program(), fromPfa.program(), "PFA and PFB programs must coincide");
        assertEquals(CLEAR.length, fromPfa.length1(), "/Length1");
        assertEquals(ciphertext.length, fromPfa.length2(), "/Length2 must keep the final nibble");
        assertEquals(TAIL.length, fromPfa.length3(), "/Length3");
        assertEquals(
                fromPfa.program().length,
                fromPfa.length1() + fromPfa.length2() + fromPfa.length3(),
                "segment lengths must describe the whole stream");

        byte[] encrypted =
                Arrays.copyOfRange(fromPfa.program(), fromPfa.length1(), fromPfa.length1() + fromPfa.length2());
        byte[] plain = type1Decipher(encrypted, 55665);
        String eexecTail = new String(plain, 4, plain.length - 4, StandardCharsets.ISO_8859_1);
        assertTrue(
                eexecTail.endsWith("mark currentfile closefile\n"),
                "decrypted eexec plaintext must not be truncated: ...%s"
                        .formatted(eexecTail.substring(Math.max(0, eexecTail.length() - 30))));

        assertNotNull(fromPfa.widths(), "embedder must derive /Widths from the donor");
        assertEquals(500, ((COSNumber) fromPfa.widths().getObject(65)).intValue(), "width of A");
        assertEquals(250, ((COSNumber) fromPfa.widths().getObject(32)).intValue(), "width of space");
        assertEquals(
                ((COSNumber) fromPfb.widths().getObject(65)).intValue(),
                ((COSNumber) fromPfa.widths().getObject(65)).intValue(),
                "PFA and PFB widths for A");

        byte[] pfaPdf = PdfFontEmbedder.embed(input, Map.of("Helvetica", pfaDonor(ciphertext)));
        byte[] pfbPdf = PdfFontEmbedder.embed(input, Map.of("Helvetica", pfbDonor(ciphertext)));
        try (PdfDocument a = PdfDocument.open(pfaPdf); PdfDocument b = PdfDocument.open(pfbPdf)) {
            try (PdfPage pa = a.page(0); PdfPage pb = b.page(0)) {
                assertEquals(
                        0,
                        differingPixels(pa.renderImage(72), pb.renderImage(72)),
                        "PFA- and PFB-embedded pages must render identically");
            }
        }
    }

    /**
     * Bare CFF (Type1C) CharStrings carry no encryption: Type 2 charstrings are stored plain.
     * The embedder must embed a bare CFF donor whole (FontFile3 /Type1C, bytes unchanged) rather
     * than subsetting or re-encoding it, with widths and rendering matching the equivalent
     * Type 1 donor above (same outlines and advances).
     */
    @Test
    void bareCffEmbedsWholeWithIdenticalMetricsAndRendering() throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font embedding unavailable");
        byte[] donor = bareCff();
        byte[] input = probePdf();

        byte[] cffPdf = PdfFontEmbedder.embed(input, Map.of("Helvetica", donor));
        Embedded fromCff = embeddedFont(cffPdf);
        assertArrayEquals(donor, fromCff.program(), "bare CFF must be embedded byte-for-byte");
        assertEquals("Type1C", fromCff.streamSubtype(), "FontFile3 subtype");
        assertNotNull(fromCff.widths(), "embedder must derive /Widths from the donor");
        assertEquals(500, ((COSNumber) fromCff.widths().getObject(65)).intValue(), "width of A");
        assertEquals(250, ((COSNumber) fromCff.widths().getObject(32)).intValue(), "width of space");

        byte[] type1Pdf =
                PdfFontEmbedder.embed(input, Map.of("Helvetica", pfbDonor(ciphertext())));
        try (PdfDocument a = PdfDocument.open(cffPdf); PdfDocument b = PdfDocument.open(type1Pdf)) {
            try (PdfPage pa = a.page(0); PdfPage pb = b.page(0)) {
                assertEquals(
                        0,
                        differingPixels(pa.renderImage(72), pb.renderImage(72)),
                        "Type1C and Type 1 donors with the same outlines must render identically");
            }
        }
    }

    /** Minimal bare CFF: .notdef/space/A with plain Type 2 charstrings, built per the CFF spec. */
    private static byte[] bareCff() {
        byte[] charStrings =
                cffIndex(
                        cffGlyph(500, false),
                        cffGlyph(250, false),
                        cffGlyph(500, true));
        // Charset format 0: standard-string SIDs for gid 1 (space=1) and gid 2 (A=34).
        byte[] charset = {0, 0, 1, 0, 34};
        byte[] privateDict = concat(cffDictNumber(0), new byte[] {20}); // defaultWidthX 0
        byte[] nameIndex = cffIndex("ProbeSans".getBytes(StandardCharsets.US_ASCII));

        int charsetOffset = 0;
        int charStringsOffset = 0;
        int privateOffset = 0;
        byte[] prefix = null;
        for (int iteration = 0; iteration < 10; iteration++) {
            byte[] topDict =
                    concat(
                            cffDictNumber(0),
                            cffDictNumber(0),
                            cffDictNumber(500),
                            cffDictNumber(700),
                            new byte[] {5}, // FontBBox
                            cffDictNumber(charsetOffset),
                            new byte[] {15}, // charset
                            cffDictNumber(charStringsOffset),
                            new byte[] {17}, // CharStrings
                            cffDictNumber(privateDict.length),
                            cffDictNumber(privateOffset),
                            new byte[] {18}); // Private
            // Header (1.0, header size 4, offSize 2) + Name + TopDICT + empty String/GlobalSubr.
            prefix =
                    concat(
                            new byte[] {1, 0, 4, 2},
                            nameIndex,
                            cffIndex(topDict),
                            new byte[] {0, 0},
                            new byte[] {0, 0});
            int newCharsetOffset = prefix.length;
            int newCharStringsOffset = newCharsetOffset + charset.length;
            int newPrivateOffset = newCharStringsOffset + charStrings.length;
            if (newCharsetOffset == charsetOffset
                    && newCharStringsOffset == charStringsOffset
                    && newPrivateOffset == privateOffset) {
                break;
            }
            charsetOffset = newCharsetOffset;
            charStringsOffset = newCharStringsOffset;
            privateOffset = newPrivateOffset;
        }
        return concat(prefix, charset, charStrings, privateDict);
    }

    /** Type 2 charstring: nominal-width operand, then endchar or one closed triangular outline. */
    private static byte[] cffGlyph(int width, boolean outline) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeCffNumber(out, width);
        if (outline) {
            writeCffNumber(out, 0);
            writeCffNumber(out, 0);
            out.write(21); // rmoveto
            writeCffNumber(out, 250);
            writeCffNumber(out, 700);
            out.write(5); // rlineto
            writeCffNumber(out, 250);
            writeCffNumber(out, -700);
            out.write(5); // rlineto
            out.write(9); // closepath
        }
        out.write(14); // endchar
        return out.toByteArray();
    }

    private static void writeCffNumber(ByteArrayOutputStream out, int value) {
        byte[] encoded = cffDictNumber(value);
        out.writeBytes(encoded);
    }

    /** DICT/Type 2 integer encoding; wide values use the 28-prefixed signed 16-bit form. */
    private static byte[] cffDictNumber(int value) {
        if (value >= -107 && value <= 107) {
            return new byte[] {(byte) (value + 139)};
        }
        if (value >= 108 && value <= 1131) {
            int v = value - 108;
            return new byte[] {(byte) (247 + (v >> 8)), (byte) v};
        }
        if (value >= -1131 && value <= -108) {
            int v = -108 - value;
            return new byte[] {(byte) (251 + (v >> 8)), (byte) v};
        }
        return new byte[] {28, (byte) (value >> 8), (byte) value};
    }

    private static byte[] cffIndex(byte[]... items) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(items.length >>> 8);
        out.write(items.length);
        if (items.length == 0) {
            return out.toByteArray();
        }
        int total = 1;
        for (byte[] item : items) {
            total += item.length;
        }
        int offSize = total < 256 ? 1 : 2;
        out.write(offSize);
        int offset = 1;
        for (byte[] item : items) {
            writeOffset(out, offset, offSize);
            offset += item.length;
        }
        writeOffset(out, offset, offSize);
        for (byte[] item : items) {
            out.writeBytes(item);
        }
        return out.toByteArray();
    }

    private static void writeOffset(ByteArrayOutputStream out, int offset, int offSize) {
        if (offSize == 2) {
            out.write(offset >>> 8);
        }
        out.write(offset);
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }
}
