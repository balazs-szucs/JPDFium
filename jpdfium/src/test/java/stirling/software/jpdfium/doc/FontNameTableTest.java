package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import stirling.software.jpdfium.PdfDocument;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.Deflater;

import org.junit.jupiter.api.Test;

class FontNameTableTest {

    private record Rec(int nameId, int platform, int encoding, int language, String value) {}

    private static Rec r(int nameId, int platform, int encoding, int language, String value) {
        return new Rec(nameId, platform, encoding, language, value);
    }

    /** Minimal sfnt holding only a 'name' table with the given records. */
    private static byte[] sfnt(List<Rec> records) {
        return sfnt(records, false);
    }

    private static byte[] sfnt(List<Rec> records, boolean ttcWrapper) {
        List<byte[]> encoded = new ArrayList<>();
        int storage = 0;
        for (Rec rec : records) {
            byte[] bytes = encode(rec);
            encoded.add(bytes);
            storage += bytes.length;
        }
        int nameTableLength = 6 + records.size() * 12 + storage;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int faceOffset = ttcWrapper ? 16 : 0;
        if (ttcWrapper) {
            out.writeBytes(new byte[] {'t', 't', 'c', 'f'});
            writeU32(out, 0x00020000);
            writeU32(out, 1);
            writeU32(out, 16);
        }
        writeU32(out, 0x00010000);
        writeU16(out, 1);
        writeU16(out, 0);
        writeU16(out, 0);
        writeU16(out, 0);
        out.writeBytes(new byte[] {'n', 'a', 'm', 'e'});
        writeU32(out, 0);
        writeU32(out, faceOffset + 12 + 16);
        writeU32(out, nameTableLength);
        writeU16(out, 0);
        writeU16(out, records.size());
        writeU16(out, 6 + records.size() * 12);
        int stringOffset = 0;
        for (int i = 0; i < records.size(); i++) {
            Rec rec = records.get(i);
            writeU16(out, rec.platform());
            writeU16(out, rec.encoding());
            writeU16(out, rec.language());
            writeU16(out, rec.nameId());
            writeU16(out, encoded.get(i).length);
            writeU16(out, stringOffset);
            stringOffset += encoded.get(i).length;
        }
        for (byte[] bytes : encoded) {
            out.writeBytes(bytes);
        }
        return out.toByteArray();
    }

    private static byte[] encode(Rec rec) {
        if (rec.platform() == 0 || rec.platform() == 2 && rec.encoding() == 1) {
            return rec.value().getBytes(StandardCharsets.UTF_16BE);
        }
        if (rec.platform() == 3 && rec.encoding() == 10) {
            return rec.value().getBytes(StandardCharsets.UTF_32BE);
        }
        if (rec.platform() == 3 && (rec.encoding() == 0 || rec.encoding() == 1)) {
            return rec.value().getBytes(StandardCharsets.UTF_16BE);
        }
        return rec.value().getBytes(StandardCharsets.ISO_8859_1);
    }

    private static void writeU16(ByteArrayOutputStream out, int value) {
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    private static void writeU32(ByteArrayOutputStream out, long value) {
        out.write((int) (value >>> 24) & 0xFF);
        out.write((int) (value >>> 16) & 0xFF);
        out.write((int) (value >>> 8) & 0xFF);
        out.write((int) value & 0xFF);
    }

    @Test
    void windowsEnUsUtf16BeNames() {
        FontNameTable.Names names = FontNameTable.parse(sfnt(List.of(
                r(1, 3, 1, 0x409, "WinFam"),
                r(4, 3, 1, 0x409, "Win Full"),
                r(6, 3, 1, 0x409, "WinPS"))));
        assertEquals("WinFam", names.family());
        assertEquals("Win Full", names.fullName());
        assertEquals("WinPS", names.postScriptName());
    }

    @Test
    void conflictPreferenceMatchesFontBox() {
        FontNameTable.Names names = FontNameTable.parse(sfnt(List.of(
                r(1, 1, 0, 0, "MacFam"), r(4, 1, 0, 0, "Mac Full"), r(6, 1, 0, 0, "MacPS"),
                r(1, 3, 1, 0x409, "WinFam"), r(4, 3, 1, 0x409, "Win Full"), r(6, 3, 1, 0x409, "WinPS"),
                r(1, 0, 3, 0, "Uni3Fam"), r(4, 0, 3, 0, "Uni3 Full"), r(6, 0, 3, 0, "Uni3PS"),
                r(1, 0, 4, 0, "Uni4Fam"), r(4, 0, 4, 0, "Uni4 Full"), r(6, 0, 4, 0, "Uni4PS"))));
        assertEquals("Uni4Fam", names.family());
        assertEquals("Uni4 Full", names.fullName());
        assertEquals("MacPS", names.postScriptName());
    }

    @Test
    void unicodeOnlyPostScriptNameIsUsed() {
        FontNameTable.Names names = FontNameTable.parse(sfnt(List.of(
                r(1, 0, 3, 0, "UniFam"), r(6, 0, 3, 0, "UniPS"))));
        assertEquals("UniFam", names.family());
        assertEquals("UniPS", names.postScriptName());
    }

    @Test
    void nonEnUsWindowsLanguagesAreFallbacks() {
        FontNameTable.Names gb = FontNameTable.parse(sfnt(List.of(
                r(1, 3, 1, 0x809, "GbFam"), r(6, 3, 1, 0x809, "GbPS"))));
        assertEquals("GbFam", gb.family());
        assertEquals("GbPS", gb.postScriptName());

        FontNameTable.Names ja = FontNameTable.parse(sfnt(List.of(
                r(1, 3, 1, 0x411, "和文ファミリ"),
                r(4, 3, 1, 0x411, "和文 フルネーム"),
                r(6, 3, 1, 0x411, "WinJaPS"))));
        assertEquals("和文ファミリ", ja.family());
        assertEquals("和文 フルネーム", ja.fullName());
        assertEquals("WinJaPS", ja.postScriptName());
    }

    @Test
    void symbolIsoAndUcs4EncodingsAreDecoded() {
        assertEquals("SymFam", FontNameTable.parse(sfnt(List.of(r(1, 3, 0, 0, "SymFam")))).family());
        assertEquals("IsoFam", FontNameTable.parse(sfnt(List.of(r(1, 2, 1, 0, "IsoFam")))).family());
        FontNameTable.Names ucs4 = FontNameTable.parse(sfnt(List.of(
                r(1, 3, 10, 0x409, "Ucs4Fam"), r(6, 3, 10, 0x409, "Ucs4PS"))));
        assertEquals("Ucs4Fam", ucs4.family());
        assertEquals("Ucs4PS", ucs4.postScriptName());
    }

    @Test
    void macOnlyAndTypographicFamilyFallback() {
        FontNameTable.Names mac = FontNameTable.parse(sfnt(List.of(
                r(1, 1, 0, 0, "MacFam"), r(6, 1, 0, 0, "MacPS"))));
        assertEquals("MacFam", mac.family());
        assertEquals("MacPS", mac.postScriptName());

        FontNameTable.Names typoOnly = FontNameTable.parse(sfnt(List.of(r(16, 3, 1, 0x409, "TypoFam"))));
        assertEquals("TypoFam", typoOnly.family());

        FontNameTable.Names legacyWins = FontNameTable.parse(sfnt(List.of(
                r(1, 3, 1, 0x409, "LegacyFam"), r(16, 3, 1, 0x409, "TypoFam"))));
        assertEquals("LegacyFam", legacyWins.family());
    }

    @Test
    void blankRecordDoesNotShadowUsableRecord() {
        FontNameTable.Names names = FontNameTable.parse(sfnt(List.of(
                r(1, 3, 1, 0x409, ""), r(1, 1, 0, 0, "MacFam"),
                r(6, 1, 0, 0, ""), r(6, 3, 1, 0x409, "WinPS"))));
        assertEquals("MacFam", names.family());
        assertEquals("WinPS", names.postScriptName());
    }

    @Test
    void missingOrMalformedProgramsYieldEmptyNames() {
        assertEquals(FontNameTable.Names.EMPTY, FontNameTable.parse(null));
        assertEquals(FontNameTable.Names.EMPTY, FontNameTable.parse(new byte[0]));
        assertEquals(FontNameTable.Names.EMPTY, FontNameTable.parse("%!PS-AdobeFont-1.0".getBytes(StandardCharsets.US_ASCII)));
        byte[] good = sfnt(List.of(r(1, 3, 1, 0x409, "WinFam")));
        byte[] truncated = java.util.Arrays.copyOf(good, good.length - 4);
        assertEquals(FontNameTable.Names.EMPTY, FontNameTable.parse(truncated));
        assertEquals(FontNameTable.Names.EMPTY, FontNameTable.parse(sfnt(List.of(r(2, 3, 1, 0x409, "Regular")))));
    }

    @Test
    void firstFaceOfCollectionIsRead() {
        FontNameTable.Names names = FontNameTable.parse(sfnt(List.of(r(1, 3, 1, 0x409, "WinFam")), true));
        assertEquals("WinFam", names.family());
    }

    @Test
    void auditorReadsEmbeddedNameTable() throws Exception {
        assumeTrue(PdfFontAuditor.isSupported(), "font auditor requires full PDFium natives");
        byte[] pdf = pdfWithEmbeddedFont(Files.readAllBytes(Path.of("src/test/resources/fonts/DejaVuSerif.ttf")), "SynthDejaVu");
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            PdfFontAuditor.AuditReport report = PdfFontAuditor.audit(doc);
            assertEquals(1, report.totalFontCount(), report.fonts().toString());
            PdfFontAuditor.FontInfo font = report.fonts().get(0);
            assertEquals("SynthDejaVu", font.baseName());
            assertEquals("DejaVu Serif", font.familyName());
            assertEquals("DejaVu Serif", font.fullName());
            assertEquals("DejaVuSerif", font.postScriptName());
            assertTrue(font.embedded());
            assertTrue(font.fontDataSize() > 0);
        }
    }

    private static byte[] pdfWithEmbeddedFont(byte[] font, String baseFont) throws Exception {
        byte[] compressed = deflate(font);
        String widths = "600 ".repeat(95);
        List<byte[]> objects = new ArrayList<>();
        objects.add("<< /Type /Catalog /Pages 2 0 R >>".getBytes(StandardCharsets.ISO_8859_1));
        objects.add("<< /Type /Pages /Kids [3 0 R] /Count 1 >>".getBytes(StandardCharsets.ISO_8859_1));
        objects.add(("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R "
                + "/Resources << /Font << /F1 5 0 R >> >> >>").getBytes(StandardCharsets.ISO_8859_1));
        byte[] content = "BT /F1 24 Tf 72 720 Td (HelloName) Tj ET".getBytes(StandardCharsets.ISO_8859_1);
        objects.add(stream("<< /Length " + content.length + " >>", content));
        objects.add(("<< /Type /Font /Subtype /TrueType /BaseFont /" + baseFont
                + " /FirstChar 32 /LastChar 126 /Widths [" + widths
                + "] /Encoding /WinAnsiEncoding /FontDescriptor 6 0 R >>").getBytes(StandardCharsets.ISO_8859_1));
        objects.add(("<< /Type /FontDescriptor /FontName /" + baseFont
                + "PSinDesc /Flags 32 /FontBBox [0 -200 1000 900] /Ascent 800 /Descent -200 "
                + "/CapHeight 700 /StemV 80 /ItalicAngle 0 /FontFile2 7 0 R >>").getBytes(StandardCharsets.ISO_8859_1));
        objects.add(stream("<< /Length " + compressed.length + " /Length1 " + font.length + " /Filter /FlateDecode >>", compressed));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("%PDF-1.4\n".getBytes(StandardCharsets.ISO_8859_1));
        List<Long> offsets = new ArrayList<>();
        for (int i = 0; i < objects.size(); i++) {
            offsets.add((long) out.size());
            out.write(((i + 1) + " 0 obj\n").getBytes(StandardCharsets.ISO_8859_1));
            out.write(objects.get(i));
            out.write("\nendobj\n".getBytes(StandardCharsets.ISO_8859_1));
        }
        long xref = out.size();
        StringBuilder trailer = new StringBuilder();
        trailer.append("xref\n0 ").append(objects.size() + 1).append("\n0000000000 65535 f \n");
        for (long offset : offsets) {
            trailer.append(String.format("%010d 00000 n %n", offset));
        }
        trailer.append("trailer\n<< /Size ").append(objects.size() + 1)
                .append(" /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        out.write(trailer.toString().getBytes(StandardCharsets.ISO_8859_1));
        return out.toByteArray();
    }

    private static byte[] stream(String dictionary, byte[] body) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(dictionary.getBytes(StandardCharsets.ISO_8859_1));
        out.write("\nstream\n".getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.write("\nendstream".getBytes(StandardCharsets.ISO_8859_1));
        return out.toByteArray();
    }

    private static byte[] deflate(byte[] data) {
        Deflater deflater = new Deflater();
        deflater.setInput(data);
        deflater.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        while (!deflater.finished()) {
            int count = deflater.deflate(buffer);
            out.write(buffer, 0, count);
        }
        deflater.end();
        return out.toByteArray();
    }
}
