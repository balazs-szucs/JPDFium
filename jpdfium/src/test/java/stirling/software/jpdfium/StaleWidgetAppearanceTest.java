package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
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
import stirling.software.jpdfium.doc.PdfFormRenderer;
import stirling.software.jpdfium.model.FlattenMode;

/* Regression (upstream #7863): with /NeedAppearances true and a stale stored appearance (draws CHAR while /V is CHARLIE DELTA ECHO), form rendering and annotation flattening must show the field value, regenerated from /V. Without the flag the stored appearance stays authoritative. */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class StaleWidgetAppearanceTest {

    private static byte[] staleFixture(boolean needAppearances) throws Exception {
        try (PDDocument pdf = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(400, 300));
            pdf.addPage(page);
            PDAcroForm form = new PDAcroForm(pdf);
            pdf.getDocumentCatalog().setAcroForm(form);
            PDResources resources = new PDResources();
            resources.put(COSName.getPDFName("Helv"),
                    new PDType1Font(Standard14Fonts.FontName.HELVETICA));
            form.setDefaultResources(resources);
            form.setDefaultAppearance("/Helv 12 Tf 0 g");
            form.setNeedAppearances(needAppearances);

            PDTextField field = new PDTextField(form);
            field.setPartialName("name");
            field.setDefaultAppearance("/Helv 12 Tf 0 g");
            PDAnnotationWidget widget = new PDAnnotationWidget();
            widget.setRectangle(new PDRectangle(50, 100, 200, 30));
            widget.setPage(page);
            page.getAnnotations().add(widget);
            field.setWidgets(List.of(widget));
            form.getFields().add(field);
            field.setValue("CHARLIE DELTA ECHO");

            PDAppearanceDictionary appearance = new PDAppearanceDictionary();
            PDAppearanceStream stream = new PDAppearanceStream(pdf);
            stream.setBBox(new PDRectangle(0, 0, 200, 30));
            stream.setResources(resources);
            try (var output = stream.getContentStream().createOutputStream()) {
                output.write("q BT /Helv 12 Tf 2 10 Td (CHAR) Tj ET Q".getBytes(StandardCharsets.US_ASCII));
            }
            appearance.setNormalAppearance(stream);
            widget.setAppearance(appearance);

            ByteArrayOutputStream output = new ByteArrayOutputStream();
            pdf.save(output);
            return output.toByteArray();
        }
    }

    private static int inkInWidget(BufferedImage image) {
        // Widget rect is (50,100)-(250,130) PDF points on a 400x300 page.
        double scale = image.getHeight() / 300.0;
        int x0 = (int) (50 * scale), x1 = (int) (260 * scale);
        int yTop = (int) ((300 - 140) * scale), yBot = (int) ((300 - 90) * scale);
        int dark = 0;
        for (int y = yTop; y < yBot && y < image.getHeight(); y++) {
            for (int x = x0; x < x1 && x < image.getWidth(); x++) {
                int rgb = image.getRGB(x, y) & 0xFFFFFF;
                if ((rgb >> 16 & 255) < 100 && (rgb >> 8 & 255) < 100 && (rgb & 255) < 100) dark++;
            }
        }
        return dark;
    }

    // Known limitation (upstream #7867 analog): JP text extraction does not include widget appearances at all - neither the stored stream nor the value - so a filled field's text is absent from extracted text. JP has no display-copy of the document to regenerate from; flatten and form rendering do regenerate (see below).
    @Test
    void textExtractionOmitsWidgetText() throws Exception {
        byte[] input = staleFixture(true);
        try (PdfDocument doc = PdfDocument.open(input); PdfPage page = doc.page(0)) {
            String text = page.extractText();
            assertTrue(!text.contains("CHARLIE") && !text.contains("CHAR"),
                    "extraction omits widget text (documented limitation), got: " + text);
        }
    }

    @Test
    void storedAppearanceKeptWithoutNeedAppearances() throws Exception {
        byte[] input = staleFixture(false);
        byte[] flattened;
        try (PdfDocument doc = PdfDocument.open(input)) {
            doc.flatten(FlattenMode.ANNOTATIONS, 100);
            flattened = doc.saveBytes();
        }
        try (PdfDocument doc = PdfDocument.open(flattened); PdfPage page = doc.page(0)) {
            String text = page.extractText();
            assertTrue(text.contains("CHAR") && !text.contains("CHARLIE"),
                    "without /NeedAppearances the stored appearance is authoritative, got: " + text);
        }
    }

    @Test
    void formRendererShowsValue() throws Exception {
        byte[] input = staleFixture(true);
        try (PdfDocument doc = PdfDocument.open(input)) {
            var rendered = PdfFormRenderer.renderPage(doc, 0, 100);
            int dark = inkInWidget(rendered.toBufferedImage());
            assertTrue(dark > 250, "FFLDraw must paint the value, ink=" + dark);
        }
    }

    @Test
    void annotationsFlattenShowsValue() throws Exception {
        byte[] input = staleFixture(true);
        byte[] flattened;
        try (PdfDocument doc = PdfDocument.open(input)) {
            doc.flatten(FlattenMode.ANNOTATIONS, 100);
            flattened = doc.saveBytes();
        }
        try (PdfDocument doc = PdfDocument.open(flattened); PdfPage page = doc.page(0)) {
            String text = page.extractText();
            int dark = inkInWidget(page.renderImage(100));
            assertTrue(text.contains("CHARLIE") && dark > 250,
                    "ANNOTATIONS flatten must bake /V not stale AP, text=" + text + " ink=" + dark);
        }
    }
}
