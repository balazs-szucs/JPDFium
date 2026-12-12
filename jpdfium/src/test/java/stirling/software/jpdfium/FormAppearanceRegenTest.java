package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import stirling.software.jpdfium.doc.PdfFormFiller;

/**
 * Filling must replace a text field's old value (not concatenate), write checkbox/radio
 * values as PDF names on the field dictionary with matching {@code /AS} states, and keep
 * widget appearance streams in step with the stored values. The fixture's widgets are
 * written as merged field+widget dictionaries with a stale {@code (OLD)} appearance.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class FormAppearanceRegenTest {

    @Test
    void fillReplacesTextWritesButtonNamesAndRegeneratesAppearances() throws Exception {
        byte[] filled;
        try (PdfDocument doc = PdfDocument.open(build())) {
            var result = PdfFormFiller.fill(doc)
                    .text("tf", "NEWVAL")
                    .check("agree")
                    .radio("choice", "B")
                    .selectMultiple("extras", List.of("Wifi", "Breakfast"))
                    .apply();
            assertTrue(result.filledFields().containsAll(List.of("tf", "agree", "choice", "extras")),
                    result.summary());
            filled = doc.saveBytes();
        }
        try (PDDocument pdf = Loader.loadPDF(filled)) {
            var form = pdf.getDocumentCatalog().getAcroForm();

            COSDictionary tf = form.getField("tf").getCOSObject();
            assertEquals("NEWVAL", ((COSString) tf.getDictionaryObject(COSName.V)).getString(),
                    "text value is replaced, not concatenated with the old one");
            String tfAp = streamText(form.getField("tf").getWidgets().getFirst().getNormalAppearanceStream());
            assertTrue(tfAp.contains("(NEWVAL)"), tfAp);
            assertFalse(tfAp.contains("(OLD)"), tfAp);

            COSBase agreeV = form.getField("agree").getCOSObject().getDictionaryObject(COSName.V);
            assertEquals("Yes", nameOf(agreeV), "checkbox /V is the /Yes name, not a string");
            var agreeWidget = form.getField("agree").getWidgets().getFirst();
            assertEquals("Yes", nameOf(agreeWidget.getCOSObject().getDictionaryObject(COSName.AS)));
            assertAppearanceStates(agreeWidget.getCOSObject(), "Yes");

            assertEquals("B", nameOf(form.getField("choice").getCOSObject().getDictionaryObject(COSName.V)),
                    "radio group /V is the selected export name");
            var kids = form.getField("choice").getWidgets();
            assertEquals(2, kids.size());
            assertEquals("Off", nameOf(kids.get(0).getCOSObject().getDictionaryObject(COSName.AS)));
            assertEquals("B", nameOf(kids.get(1).getCOSObject().getDictionaryObject(COSName.AS)));
            assertAppearanceStates(kids.get(0).getCOSObject(), "A");
            assertAppearanceStates(kids.get(1).getCOSObject(), "B");

            COSDictionary extras = form.getField("extras").getCOSObject();
            COSArray extrasV = (COSArray) extras.getDictionaryObject(COSName.V);
            assertEquals(2, extrasV.size(), "multi-select /V keeps every selection");
            assertEquals("Wifi", ((COSString) extrasV.get(0)).getString());
            assertEquals("Breakfast", ((COSString) extrasV.get(1)).getString());
            COSArray extrasI = (COSArray) extras.getDictionaryObject(COSName.I);
            assertEquals(2, extrasI.size());
            assertEquals(0, ((org.apache.pdfbox.cos.COSInteger) extrasI.get(0)).intValue());
            assertEquals(2, ((org.apache.pdfbox.cos.COSInteger) extrasI.get(1)).intValue());
        }
    }

    @Test
    void clearingTextAndUncheckingWriteEmptyAndOffNames() throws Exception {
        byte[] filled;
        try (PdfDocument doc = PdfDocument.open(build())) {
            PdfFormFiller.fill(doc).text("tf", "NEWVAL").check("agree").apply();
            filled = doc.saveBytes();
        }
        try (PdfDocument doc = PdfDocument.open(filled)) {
            var result = PdfFormFiller.fill(doc).uncheck("agree").text("tf", "").apply();
            assertTrue(result.filledFields().containsAll(List.of("tf", "agree")), result.summary());
            filled = doc.saveBytes();
        }
        try (PDDocument pdf = Loader.loadPDF(filled)) {
            var form = pdf.getDocumentCatalog().getAcroForm();
            assertEquals("", ((COSString) form.getField("tf").getCOSObject()
                    .getDictionaryObject(COSName.V)).getString(), "clearing empties the text value");
            assertEquals("Off", nameOf(form.getField("agree").getCOSObject().getDictionaryObject(COSName.V)));
            assertEquals("Off", nameOf(form.getField("agree").getWidgets().getFirst()
                    .getCOSObject().getDictionaryObject(COSName.AS)));
        }
    }

    @Test
    void flattenedFillBakesTheNewTextNotTheStaleAppearance() throws Exception {
        byte[] flattened;
        try (PdfDocument doc = PdfDocument.open(buildTextOnly())) {
            PdfFormFiller.fill(doc).text("tf", "NEWVAL").flatten().apply();
            flattened = doc.saveBytes();
        }
        try (PDDocument pdf = Loader.loadPDF(flattened)) {
            String text = new PDFTextStripper().getText(pdf);
            assertTrue(text.contains("NEWVAL"), text);
            assertFalse(text.contains("OLD"), text);
        }
    }

    /** Single text field whose stale appearance shows (OLD). */
    private static byte[] buildTextOnly() throws Exception {
        try (PDDocument pdf = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(600, 400));
            pdf.addPage(page);
            PDAcroForm form = new PDAcroForm(pdf);
            pdf.getDocumentCatalog().setAcroForm(form);
            PDResources res = new PDResources();
            res.put(COSName.getPDFName("Helv"), new PDType1Font(Standard14Fonts.FontName.HELVETICA));
            form.setDefaultResources(res);
            form.setDefaultAppearance("/Helv 12 Tf 0 g");
            COSDictionary tf = new COSDictionary();
            tf.setName(COSName.TYPE, "Annot");
            tf.setName(COSName.SUBTYPE, "Widget");
            tf.setName(COSName.FT, "Tx");
            tf.setString(COSName.T, "tf");
            tf.setString(COSName.V, "OLD");
            tf.setString(COSName.DA, "/Helv 12 Tf 0 g");
            tf.setItem(COSName.RECT, new PDRectangle(50, 300, 200, 30).getCOSObject());
            tf.setItem(COSName.P, page);
            COSDictionary tap = new COSDictionary();
            tap.setItem(COSName.N, stream(pdf, res, 200, 30, "BT /Helv 12 Tf 2 10 Td (OLD) Tj ET"));
            tf.setItem(COSName.AP, tap);
            COSArray fields = new COSArray();
            fields.add(tf);
            form.getCOSObject().setItem(COSName.FIELDS, fields);
            COSArray annots = new COSArray();
            annots.add(tf);
            page.getCOSObject().setItem(COSName.ANNOTS, annots);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            pdf.save(out);
            return out.toByteArray();
        }
    }

    private static String nameOf(COSBase base) {
        assertNotNull(base, "expected a name object");
        assertTrue(base instanceof COSName, "expected a PDF name, got " + base.getClass().getSimpleName());
        return ((COSName) base).getName();
    }

    private static void assertAppearanceStates(COSDictionary widget, String on) throws Exception {
        COSDictionary ap = (COSDictionary) widget.getDictionaryObject(COSName.AP);
        COSDictionary normal = (COSDictionary) ap.getDictionaryObject(COSName.N);
        assertNotNull(normal.getDictionaryObject(COSName.getPDFName(on)), on + " state stream kept");
        assertNotNull(normal.getDictionaryObject(COSName.Off), "Off state stream kept");
        assertTrue(normal.getDictionaryObject(COSName.getPDFName(on)) instanceof org.apache.pdfbox.cos.COSStream,
                "on-state is a stream, not null");
    }

    private static String streamText(PDAppearanceStream stream) throws Exception {
        assertNotNull(stream, "widget appearance regenerated");
        try (var in = stream.getContentStream().createInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    private static PDAppearanceStream stream(PDDocument pdf, PDResources res, float w, float h, String ops)
            throws Exception {
        PDAppearanceStream s = new PDAppearanceStream(pdf);
        s.setBBox(new PDRectangle(w, h));
        s.setResources(res);
        try (var out = s.getContentStream().createOutputStream()) {
            out.write(ops.getBytes(StandardCharsets.US_ASCII));
        }
        return s;
    }

    private static COSDictionary states(PDDocument pdf, PDResources res, String onName, String onOps)
            throws Exception {
        COSDictionary n = new COSDictionary();
        n.setItem(COSName.getPDFName(onName), stream(pdf, res, 20, 20, onOps));
        n.setItem(COSName.Off, stream(pdf, res, 20, 20, ""));
        COSDictionary ap = new COSDictionary();
        ap.setItem(COSName.N, n);
        return ap;
    }

    static byte[] buildForSynth() throws Exception {
        return build();
    }

    private static byte[] build() throws Exception {
        try (PDDocument pdf = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(600, 400));
            pdf.addPage(page);
            PDAcroForm form = new PDAcroForm(pdf);
            pdf.getDocumentCatalog().setAcroForm(form);
            PDResources res = new PDResources();
            res.put(COSName.getPDFName("Helv"), new PDType1Font(Standard14Fonts.FontName.HELVETICA));
            form.setDefaultResources(res);
            form.setDefaultAppearance("/Helv 12 Tf 0 g");
            COSArray fields = new COSArray();
            COSArray annots = new COSArray();
            form.getCOSObject().setItem(COSName.FIELDS, fields);
            page.getCOSObject().setItem(COSName.ANNOTS, annots);

            COSDictionary tf = new COSDictionary();
            tf.setName(COSName.TYPE, "Annot");
            tf.setName(COSName.SUBTYPE, "Widget");
            tf.setName(COSName.FT, "Tx");
            tf.setString(COSName.T, "tf");
            tf.setString(COSName.V, "OLD");
            tf.setString(COSName.DA, "/Helv 12 Tf 0 g");
            tf.setItem(COSName.RECT, new PDRectangle(50, 300, 200, 30).getCOSObject());
            tf.setItem(COSName.P, page);
            COSDictionary tap = new COSDictionary();
            tap.setItem(COSName.N, stream(pdf, res, 200, 30, "BT /Helv 12 Tf 2 10 Td (OLD) Tj ET"));
            tf.setItem(COSName.AP, tap);
            fields.add(tf);
            annots.add(tf);

            COSDictionary cb = new COSDictionary();
            cb.setName(COSName.TYPE, "Annot");
            cb.setName(COSName.SUBTYPE, "Widget");
            cb.setName(COSName.FT, "Btn");
            cb.setString(COSName.T, "agree");
            cb.setName(COSName.V, "Off");
            cb.setName(COSName.AS, "Off");
            cb.setString(COSName.DA, "/Helv 12 Tf 0 g");
            cb.setItem(COSName.RECT, new PDRectangle(50, 250, 20, 20).getCOSObject());
            cb.setItem(COSName.P, page);
            cb.setItem(COSName.AP, states(pdf, res, "Yes", "1 1 m 10 15 l 18 2 l S"));
            fields.add(cb);
            annots.add(cb);

            COSDictionary rg = new COSDictionary();
            rg.setName(COSName.FT, "Btn");
            rg.setString(COSName.T, "choice");
            rg.setInt(COSName.FF, 1 << 15);
            rg.setName(COSName.V, "Off");
            rg.setString(COSName.DA, "/Helv 12 Tf 0 g");
            COSArray kids = new COSArray();
            rg.setItem(COSName.KIDS, kids);
            for (String[] kid : new String[][]{{"A", "330"}, {"B", "290"}}) {
                COSDictionary w = new COSDictionary();
                w.setName(COSName.TYPE, "Annot");
                w.setName(COSName.SUBTYPE, "Widget");
                float y = Float.parseFloat(kid[1]);
                w.setItem(COSName.RECT, new PDRectangle(50, y, 20, 20).getCOSObject());
                w.setItem(COSName.P, page);
                w.setItem(COSName.PARENT, rg);
                w.setName(COSName.AS, "Off");
                w.setItem(COSName.AP, states(pdf, res, kid[0], "10 10 3 0 re f"));
                kids.add(w);
                annots.add(w);
            }
            fields.add(rg);

            COSDictionary lb = new COSDictionary();
            lb.setName(COSName.TYPE, "Annot");
            lb.setName(COSName.SUBTYPE, "Widget");
            lb.setName(COSName.FT, "Ch");
            lb.setString(COSName.T, "extras");
            lb.setInt(COSName.FF, 1 << 21);
            lb.setString(COSName.DA, "/Helv 12 Tf 0 g");
            COSArray opt = new COSArray();
            for (String o : List.of("Wifi", "Parking", "Breakfast")) {
                opt.add(new COSString(o));
            }
            lb.setItem(COSName.OPT, opt);
            lb.setItem(COSName.RECT, new PDRectangle(50, 100, 150, 60).getCOSObject());
            lb.setItem(COSName.P, page);
            fields.add(lb);
            annots.add(lb);

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            pdf.save(out);
            return out.toByteArray();
        }
    }
}
