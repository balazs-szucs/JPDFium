package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.cos.COSBoolean;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import stirling.software.jpdfium.doc.DocInfo;
import stirling.software.jpdfium.doc.FormField;
import stirling.software.jpdfium.doc.PdfFormReader;
import stirling.software.jpdfium.doc.PdfFormRenderer;
import stirling.software.jpdfium.doc.PdfXfa;
import stirling.software.jpdfium.model.FlattenMode;

/**
 * XFA honesty: this build has no XFA engine, so XFA widgets must be surfaced
 * (flagged fields, DocInfo XFA presence + warnings) instead of silently
 * dropped, while static widget appearances keep rendering.
 *
 * <p>Synthetic hybrid document: page text, a static widget with a stored
 * {@code /AP}, a bare widget without one, an {@code /XFAWidget} annotation,
 * and (in the full variant) an {@code /AcroForm/XFA} stream.
 */
class XfaFormHandlingTest {

    // Rects (PDF points, bottom-left origin): static, bare, xfa-only widget.
    private static final double[] STATIC_RECT = {72, 650, 250, 30};
    private static final double[] BARE_RECT = {72, 590, 250, 30};
    private static final double[] XFA_RECT = {72, 530, 250, 30};

    @Test
    void xfaStreamTokenScan() {
        assertTrue(PdfXfa.hasXfaStream(
                "<</AcroForm<</Fields[]/XFA 5 0 R>>>>".getBytes(StandardCharsets.US_ASCII)));
        assertTrue(PdfXfa.hasXfaStream(
                "/AcroForm<</XFA[(config) 6 0 R]>>".getBytes(StandardCharsets.US_ASCII)));
        // /XFAWidget alone is an annotation subtype, not an XFA stream entry.
        assertFalse(PdfXfa.hasXfaStream(
                "/AcroForm<</Fields[]>>/Subtype/XFAWidget".getBytes(StandardCharsets.US_ASCII)));
        assertFalse(PdfXfa.hasXfaStream("/XFA 5 0 R".getBytes(StandardCharsets.US_ASCII)));
        assertFalse(PdfXfa.hasXfaStream(null));
        assertFalse(PdfXfa.hasXfaStream(new byte[0]));
    }

    @Test
    @EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
    void xfaWidgetsSurfacedAndStaticsRender() throws Exception {
        byte[] pdf = synth(true, true, true);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            List<FormField> fields = readFields(doc);
            assertEquals(3, fields.size(), "all widgets incl. XFA widget enumerated: " + fields);

            FormField statik = byName(fields, "staticField");
            assertFalse(statik.xfaWidget());
            assertTrue(statik.hasAppearance(), "stored /AP must be reported");
            assertEquals("STATIC-VALUE", statik.value());

            FormField bare = byName(fields, "bareField");
            assertFalse(bare.xfaWidget());
            // No hasAppearance assertion: PDFium/PDFBox may synthesize an /AP for a
            // bare valued widget at page/form load; the static-vs-XFA contrast below is the robust one.
            assertEquals("BARE-VALUE", bare.value());

            FormField xfa = fields.stream().filter(FormField::xfaWidget).findFirst().orElseThrow();
            assertFalse(xfa.hasAppearance(), "synthetic XFA widget carries no /AP");

            DocInfo info = DocInfo.analyze(doc);
            assertTrue(info.hasXfa(), info.summary());
            assertEquals(1, info.xfaWidgetCount());
            assertEquals(3, info.formFieldCount(), "XFA widget counts as a form field");
            assertTrue(info.hasFormFields());
            assertTrue(info.warnings().stream().anyMatch(w -> w.contains("XFA")), info.warnings().toString());
            assertTrue(info.summary().contains("XFA"), info.summary());
            assertTrue(info.toJson().contains("\"hasXfa\":true"), info.toJson());
            assertTrue(info.toJson().contains("\"warnings\":["), info.toJson());

            // Form-aware render: static + generated bare values draw, XFA widget stays blank.
            BufferedImage formImg = PdfFormRenderer.renderPage(doc, 0, 100).toBufferedImage();
            assertTrue(darkAlpha(formImg, STATIC_RECT) > 50, "static appearance must render");
            assertTrue(darkAlpha(formImg, BARE_RECT) > 50, "bare widget value must render via form draw");
            assertEquals(0, darkAlpha(formImg, XFA_RECT), "XFA widget has no engine/AP: blank");

            // Flatten bakes static appearances; XFA widget remains blank.
            doc.flatten(FlattenMode.ANNOTATIONS);
            BufferedImage flat = doc.renderImage(0, 100);
            assertTrue(darkAlpha(flat, STATIC_RECT) > 50, "flattened static appearance must render");
            assertEquals(0, darkAlpha(flat, XFA_RECT));
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
    void controlWithoutXfaIsClean() throws Exception {
        byte[] pdf = synth(false, false, false);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            List<FormField> fields = readFields(doc);
            assertEquals(2, fields.size());
            assertTrue(fields.stream().noneMatch(FormField::xfaWidget));

            DocInfo info = DocInfo.analyze(doc);
            assertFalse(info.hasXfa(), info.summary());
            assertEquals(0, info.xfaWidgetCount());
            assertEquals(2, info.formFieldCount());
            assertTrue(info.warnings().isEmpty(), info.warnings().toString());
        }
    }

    private static List<FormField> readFields(PdfDocument doc) {
        List<MemorySegment> pages = new ArrayList<>();
        List<PdfPage> open = new ArrayList<>();
        try {
            for (int p = 0; p < doc.pageCount(); p++) {
                PdfPage pg = doc.page(p);
                open.add(pg);
                pages.add(pg.rawHandle());
            }
            return PdfFormReader.readAll(doc.rawHandle(), pages);
        } finally {
            for (PdfPage pg : open) pg.close();
        }
    }

    private static FormField byName(List<FormField> fields, String name) {
        return fields.stream().filter(f -> name.equals(f.name())).findFirst().orElseThrow();
    }

    /** Dark pixels with alpha > 128 inside a PDF rect (page 612x792pt) at the given image DPI=100. */
    private static int darkAlpha(BufferedImage img, double[] rect) {
        double s = 100.0 / 72.0;
        int x0 = (int) (rect[0] * s), x1 = (int) ((rect[0] + rect[2]) * s);
        int y0 = (int) ((792 - (rect[1] + rect[3])) * s), y1 = (int) ((792 - rect[1]) * s);
        int dark = 0;
        for (int y = Math.max(0, y0); y < Math.min(img.getHeight(), y1); y++) {
            for (int x = Math.max(0, x0); x < Math.min(img.getWidth(), x1); x++) {
                int argb = img.getRGB(x, y);
                if ((argb >>> 24) <= 128) continue;
                int rgb = argb & 0xFFFFFF;
                if ((rgb >> 16 & 255) < 80 && (rgb >> 8 & 255) < 80 && (rgb & 255) < 80) dark++;
            }
        }
        return dark;
    }

    static byte[] synth(boolean withXfaStream, boolean withNeedsRendering, boolean withXfaWidget)
            throws Exception {
        try (PDDocument pdf = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(612, 792));
            pdf.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(pdf, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                cs.newLineAtOffset(72, 750);
                cs.showText("PAGE-TEXT");
                cs.endText();
            }
            PDAcroForm form = new PDAcroForm(pdf);
            pdf.getDocumentCatalog().setAcroForm(form);
            PDResources resources = new PDResources();
            resources.put(COSName.getPDFName("Helv"),
                    new PDType1Font(Standard14Fonts.FontName.HELVETICA));
            form.setDefaultResources(resources);
            form.setDefaultAppearance("/Helv 12 Tf 0 g");

            PDTextField staticField = textField(pdf, form, page, resources,
                    "staticField", "STATIC-VALUE", STATIC_RECT, true);
            textField(pdf, form, page, resources, "bareField", "BARE-VALUE", BARE_RECT, false);

            if (withXfaWidget) {
                PDAnnotationWidget xfaWidget = new PDAnnotationWidget();
                xfaWidget.setRectangle(new PDRectangle((float) XFA_RECT[0], (float) XFA_RECT[1],
                        (float) XFA_RECT[2], (float) XFA_RECT[3]));
                xfaWidget.setPage(page);
                xfaWidget.getCOSObject().setItem(COSName.getPDFName("Subtype"),
                        COSName.getPDFName("XFAWidget"));
                page.getAnnotations().add(xfaWidget);
            }

            if (withXfaStream) {
                COSStream xfaStream = pdf.getDocument().createCOSStream();
                try (var out = xfaStream.createOutputStream()) {
                    out.write(("<xdp><template><subform><field name=\"xfaOnlyField\">"
                            + "<ui><textEdit/></ui></field></subform></template>"
                            + "<datasets><xfaOnlyField>XFA-VALUE</xfaOnlyField></datasets></xdp>")
                            .getBytes(StandardCharsets.UTF_8));
                }
                form.getCOSObject().setItem(COSName.getPDFName("XFA"), xfaStream);
            }
            if (withNeedsRendering) {
                pdf.getDocumentCatalog().getCOSObject()
                        .setItem(COSName.getPDFName("NeedsRendering"), COSBoolean.TRUE);
            }

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            pdf.save(out);
            return out.toByteArray();
        }
    }

    private static PDTextField textField(PDDocument pdf, PDAcroForm form, PDPage page,
                                         PDResources resources, String name, String value,
                                         double[] rect, boolean withAppearance) throws Exception {
        PDTextField field = new PDTextField(form);
        field.setPartialName(name);
        PDAnnotationWidget widget = new PDAnnotationWidget();
        widget.setRectangle(new PDRectangle((float) rect[0], (float) rect[1],
                (float) rect[2], (float) rect[3]));
        widget.setPage(page);
        page.getAnnotations().add(widget);
        field.setWidgets(List.of(widget));
        form.getFields().add(field);
        field.setValue(value);
        if (withAppearance) {
            PDAppearanceDictionary appearance = new PDAppearanceDictionary();
            PDAppearanceStream stream = new PDAppearanceStream(pdf);
            stream.setBBox(new PDRectangle(0, 0, (float) rect[2], (float) rect[3]));
            stream.setResources(resources);
            try (var out = stream.getContentStream().createOutputStream()) {
                out.write(("BT /Helv 12 Tf 2 10 Td (" + value + ") Tj ET")
                        .getBytes(StandardCharsets.US_ASCII));
            }
            appearance.setNormalAppearance(stream);
            widget.setAppearance(appearance);
        }
        return field;
    }
}
