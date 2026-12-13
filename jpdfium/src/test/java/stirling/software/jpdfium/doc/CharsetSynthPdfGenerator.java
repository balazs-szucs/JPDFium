package stirling.software.jpdfium.doc;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.PDStream;

/**
 * Writes the synth trio consumed by {@link PdfFontEmbedderCharSetTest}:
 * a non-embedded simple font whose descriptor carries a stale /CharSet, an
 * already-embedded font poisoned with a bogus /CharSet, and an Identity-H
 * CID font whose descriptor carries a bogus /CIDSet. Run via the {@code run}
 * task with {@code -PmainClass=stirling.software.jpdfium.doc.CharsetSynthPdfGenerator};
 * output goes to {@code -Dcharset.outdir} or {@code src/test/resources/synth/charset}.
 */
final class CharsetSynthPdfGenerator {

    private CharsetSynthPdfGenerator() {}

    public static void main(String[] args) throws Exception {
        Path outDir = Path.of(System.getProperty(
                "charset.outdir", "src/test/resources/synth/charset"));
        Files.createDirectories(outDir);

        Files.write(outDir.resolve("subset-stale-charset.pdf"),
                simpleFontPdf("Cambria", "/H/e/l/o/Zebra"));

        // Embedded (whole program, subset discarded by the embedder's glyph
        // equivalence check), then poisoned with a glyph it does not carry.
        PdfFontEmbedder.Result embedded =
                PdfFontEmbedder.embedMissing(simpleFontPdf("Helvetica", null));
        if (!embedded.embedded().contains("Helvetica")) {
            throw new IllegalStateException("fixture embedder left Helvetica out: " + embedded);
        }
        try (PDDocument pdf = Loader.loadPDF(embedded.pdf())) {
            COSDictionary descriptor = pdf.getPage(0).getResources()
                    .getFont(COSName.getPDFName("F1")).getFontDescriptor().getCOSObject();
            descriptor.setString(COSName.getPDFName("CharSet"), "/Zebra");
            pdf.save(outDir.resolve("whole-replace-stale-charset.pdf").toFile());
        }

        Files.write(outDir.resolve("cid-stale-cidset.pdf"), identityCidPdfWithBogusCidSet());
        System.out.println("wrote synth trio to " + outDir.toAbsolutePath());
    }

    static byte[] simpleFontPdf(String baseFont, String charSet) throws Exception {
        try (PDDocument pdf = new PDDocument()) {
            PDPage page = new PDPage();
            pdf.addPage(page);
            COSDictionary descriptor = new COSDictionary();
            descriptor.setItem(COSName.TYPE, COSName.FONT_DESC);
            descriptor.setName(COSName.FONT_NAME, baseFont);
            descriptor.setInt(COSName.FLAGS, 32);
            if (charSet != null) {
                descriptor.setString(COSName.getPDFName("CharSet"), charSet);
            }
            descriptor.setDirect(false);
            COSDictionary font = new COSDictionary();
            font.setItem(COSName.TYPE, COSName.FONT);
            font.setItem(COSName.SUBTYPE, COSName.TYPE1);
            font.setName(COSName.BASE_FONT, baseFont);
            font.setItem(COSName.ENCODING, COSName.WIN_ANSI_ENCODING);
            font.setItem(COSName.FONT_DESC, descriptor);
            COSDictionary fonts = new COSDictionary();
            fonts.setItem("F1", font);
            COSDictionary resources = new COSDictionary();
            resources.setItem(COSName.FONT, fonts);
            page.setResources(new PDResources(resources));
            page.setContents(new PDStream(pdf, new ByteArrayInputStream(
                    "BT /F1 12 Tf 40 700 Td (Hello) Tj ET".getBytes(StandardCharsets.US_ASCII))));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            pdf.save(out);
            return out.toByteArray();
        }
    }

    static byte[] identityCidPdfWithBogusCidSet() throws Exception {
        try (PDDocument pdf = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            pdf.addPage(page);
            COSDictionary descriptor = new COSDictionary();
            descriptor.setItem(COSName.TYPE, COSName.FONT_DESC);
            descriptor.setName(COSName.FONT_NAME, "ArialMT");
            descriptor.setInt(COSName.FLAGS, 4);
            descriptor.setItem(COSName.FONT_BBOX, new COSArray());
            descriptor.setInt(COSName.ITALIC_ANGLE, 0);
            descriptor.setInt(COSName.ASCENT, 900);
            descriptor.setInt(COSName.DESCENT, -200);
            descriptor.setInt(COSName.CAP_HEIGHT, 700);
            descriptor.setInt(COSName.STEM_V, 80);
            // Bogus CIDSet: only CID 500 claimed present; the font draws CID 1.
            byte[] bogus = new byte[64];
            bogus[500 / 8] = (byte) (0x80 >> (500 % 8));
            COSStream cidSet = new COSStream();
            try (OutputStream out = cidSet.createOutputStream()) {
                out.write(bogus);
            }
            descriptor.setItem(COSName.getPDFName("CIDSet"), cidSet);
            COSDictionary cidSystemInfo = new COSDictionary();
            cidSystemInfo.setString(COSName.REGISTRY, "Adobe");
            cidSystemInfo.setString(COSName.ORDERING, "Identity");
            cidSystemInfo.setInt(COSName.SUPPLEMENT, 0);
            COSDictionary descendant = new COSDictionary();
            descendant.setItem(COSName.TYPE, COSName.FONT);
            descendant.setItem(COSName.SUBTYPE, COSName.CID_FONT_TYPE2);
            descendant.setName(COSName.BASE_FONT, "ArialMT");
            descendant.setItem(COSName.CIDSYSTEMINFO, cidSystemInfo);
            descendant.setInt(COSName.DW, 1000);
            descendant.setItem(COSName.FONT_DESC, descriptor);
            COSArray descendants = new COSArray();
            descendants.add(descendant);
            COSDictionary font = new COSDictionary();
            font.setItem(COSName.TYPE, COSName.FONT);
            font.setItem(COSName.SUBTYPE, COSName.TYPE0);
            font.setName(COSName.BASE_FONT, "ArialMT");
            font.setItem(COSName.ENCODING, COSName.IDENTITY_H);
            font.setItem(COSName.DESCENDANT_FONTS, descendants);
            COSStream toUnicode = new COSStream();
            try (OutputStream out = toUnicode.createOutputStream()) {
                out.write(("""
                        /CIDInit /ProcSet findresource begin
                        12 dict begin
                        begincmap
                        /CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def
                        /CMapName /Adobe-Identity-UCS def
                        /CMapType 2 def
                        1 begincodespacerange
                        <0000> <FFFF>
                        endcodespacerange
                        1 beginbfchar
                        <0001> <0041>
                        endbfchar
                        endcmap
                        CMapName currentdict /CMap defineresource pop
                        end
                        end
                        """).getBytes(StandardCharsets.US_ASCII));
            }
            font.setItem(COSName.TO_UNICODE, toUnicode);
            COSDictionary fonts = new COSDictionary();
            fonts.setItem("F1", font);
            COSDictionary resources = new COSDictionary();
            resources.setItem(COSName.FONT, fonts);
            page.setResources(new PDResources(resources));
            page.setContents(new PDStream(pdf, new ByteArrayInputStream(
                    "BT /F1 12 Tf 72 700 Td <0001> Tj ET".getBytes(StandardCharsets.US_ASCII))));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            pdf.save(out);
            return out.toByteArray();
        }
    }
}
