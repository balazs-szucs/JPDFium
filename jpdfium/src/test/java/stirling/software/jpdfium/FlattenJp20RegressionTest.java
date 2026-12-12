package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntPredicate;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;
import org.apache.pdfbox.pdmodel.interactive.form.PDSignatureField;
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.doc.AnnotationType;
import stirling.software.jpdfium.doc.PdfAnnotationBuilder;
import stirling.software.jpdfium.doc.PdfAnnotations;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.model.FlattenMode;
import stirling.software.jpdfium.model.RenderResult;
import stirling.software.jpdfium.panama.NativeRuntime;

@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class FlattenJp20RegressionTest {

    private static final int NO_VIEW = 1 << 5;

    private static void assumeFull() {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                NativeRuntime.isFull(), "flattening needs the real PDFium natives");
    }

    private static PDResources helvResources() {
        PDResources resources = new PDResources();
        resources.put(
                COSName.getPDFName("Helv"),
                new PDType1Font(Standard14Fonts.FontName.HELVETICA));
        return resources;
    }

    private static PDAppearanceStream textAppearance(PDDocument pdf, String text, int w, int h)
            throws Exception {
        PDAppearanceStream stream = new PDAppearanceStream(pdf);
        stream.setBBox(new PDRectangle(0, 0, w, h));
        stream.setResources(helvResources());
        try (var output = stream.getContentStream().createOutputStream()) {
            output.write(
                    ("q BT /Helv 12 Tf 0 g 2 10 Td (" + text + ") Tj ET Q")
                            .getBytes(StandardCharsets.US_ASCII));
        }
        return stream;
    }

    private static byte[] signedFixture(boolean signed) throws Exception {
        try (PDDocument pdf = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(300, 300));
            pdf.addPage(page);
            PDAcroForm form = new PDAcroForm(pdf);
            pdf.getDocumentCatalog().setAcroForm(form);
            form.setDefaultResources(helvResources());
            form.setDefaultAppearance("/Helv 12 Tf 0 g");

            PDSignatureField sigField = new PDSignatureField(form);
            sigField.setPartialName("sig");
            PDAnnotationWidget widget = new PDAnnotationWidget();
            widget.setRectangle(new PDRectangle(50, 150, 250, 50));
            widget.setPage(page);
            page.getAnnotations().add(widget);
            sigField.setWidgets(List.of(widget));
            form.getFields().add(sigField);
            PDAppearanceDictionary appearance = new PDAppearanceDictionary();
            appearance.setNormalAppearance(textAppearance(pdf, "SEALTEXT", 200, 50));
            widget.setAppearance(appearance);
            if (signed) {
                PDSignature sig = new PDSignature();
                sig.setFilter(COSName.getPDFName("Adobe.PPKLS"));
                sig.setSubFilter(COSName.getPDFName("adbe.pkcs7.detached"));
                sig.setByteRange(new int[] {0, 100000, 100200, 5000});
                sig.setContents(new byte[64]);
                sig.setName("Tester");
                sigField.setValue(sig);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            pdf.save(out);
            return out.toByteArray();
        }
    }

    @Test
    void signedDocumentRefusesEveryFlattenPath() throws Exception {
        assumeFull();
        byte[] input = signedFixture(true);
        try (PdfDocument doc = PdfDocument.open(input)) {
            assertTrue(
                    doc.signatureCount() > 0,
                    "fixture must read as signed, count=" + doc.signatureCount());
            assertTrue(
                    doc.signatureDetails(0).signed(),
                    "fixture signature must report signed=true");
            assertThrows(JPDFiumException.class, () -> doc.flatten(FlattenMode.ANNOTATIONS));
            assertThrows(JPDFiumException.class, () -> doc.flatten(FlattenMode.FULL, 100));
            assertThrows(
                    JPDFiumException.class, () -> doc.flattenPage(0, FlattenMode.ANNOTATIONS));
            assertThrows(JPDFiumException.class, () -> doc.flattenPage(0, FlattenMode.FULL, 100));
            try (PdfPage page = doc.page(0)) {
                assertThrows(JPDFiumException.class, page::flatten);
            }
        }
    }

    @Test
    void unsignedSignatureFieldDoesNotBlockFlatten() throws Exception {
        assumeFull();
        byte[] input = signedFixture(false);
        byte[] out;
        try (PdfDocument doc = PdfDocument.open(input)) {
            assertTrue(doc.signatureCount() >= 1, "fixture must carry a Sig field");
            assertTrue(
                    !doc.signatureDetails(0).signed(),
                    "unsigned Sig field must report signed=false");
            doc.flatten(FlattenMode.ANNOTATIONS);
            out = doc.saveBytes();
        }
        try (PdfDocument doc = PdfDocument.open(out); PdfPage page = doc.page(0)) {
            assertEquals(0, PdfAnnotations.count(page.rawHandleForRead()));
        }
    }

    @Test
    void perPageFlattenBakesNoViewMarkup(@TempDir Path dir) throws Exception {
        assumeFull();
        Path fixture = dir.resolve("page-noview.pdf");
        Path base = dir.resolve("base.pdf");
        try (PDDocument pdf = new PDDocument()) {
            pdf.addPage(new PDPage(new PDRectangle(300, 300)));
            pdf.save(base.toFile());
        }
        try (PdfDocument doc = PdfDocument.open(base)) {
            try (PdfPage page = doc.page(0)) {
                PdfAnnotationBuilder.on(page.rawHandle())
                        .type(AnnotationType.HIGHLIGHT)
                        .rect(20, 200, 100, 40)
                        .color(255, 200, 0)
                        .generateAppearance()
                        .build();
                int noView = PdfAnnotationBuilder.on(page.rawHandle())
                        .type(AnnotationType.HIGHLIGHT)
                        .rect(20, 100, 100, 40)
                        .color(255, 0, 0)
                        .generateAppearance()
                        .build();
                PdfAnnotations.setFlags(page.rawHandle(), noView, NO_VIEW);
            }
            doc.save(fixture);
        }
        try (PdfDocument doc = PdfDocument.open(fixture)) {
            doc.flattenPage(0, FlattenMode.ANNOTATIONS);
            try (PdfPage page = doc.page(0)) {
                assertEquals(0, PdfAnnotations.count(page.rawHandleForRead()));
                assertTrue(
                        countPixels(
                                        page.renderAt(72),
                                        rgb ->
                                                (rgb >> 16) > 200
                                                        && ((rgb >> 8) & 255) < 90
                                                        && (rgb & 255) < 90)
                                > 0,
                        "per-page ANNOTATIONS flatten must bake no-view markup (doc contract)");
            }
        }
        try (PdfDocument doc = PdfDocument.open(fixture)) {
            try (PdfPage page = doc.page(0)) {
                page.flatten();
            }
            try (PdfPage page = doc.page(0)) {
                assertEquals(0, PdfAnnotations.count(page.rawHandleForRead()));
                assertTrue(
                        countPixels(
                                        page.renderAt(72),
                                        rgb ->
                                                (rgb >> 16) > 200
                                                        && ((rgb >> 8) & 255) < 90
                                                        && (rgb & 255) < 90)
                                > 0,
                        "PdfPage.flatten must bake no-view markup (its documented contract)");
            }
        }
    }

    private static int countPixels(RenderResult page, IntPredicate match) {
        byte[] px = page.rgba();
        int matched = 0;
        for (int i = 0; i + 3 < px.length; i += 4) {
            int rgb = ((px[i] & 0xFF) << 16) | ((px[i + 1] & 0xFF) << 8) | (px[i + 2] & 0xFF);
            if (match.test(rgb)) matched++;
        }
        return matched;
    }

    @Test
    void pageFullFlattenBakesWidgetValue() throws Exception {
        assumeFull();
        byte[] input;
        try (PDDocument pdf = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(300, 300));
            pdf.addPage(page);
            PDAcroForm form = new PDAcroForm(pdf);
            pdf.getDocumentCatalog().setAcroForm(form);
            PDResources resources = helvResources();
            form.setDefaultResources(resources);
            form.setDefaultAppearance("/Helv 12 Tf 0 g");
            PDTextField field = new PDTextField(form);
            field.setPartialName("tf");
            field.setDefaultAppearance("/Helv 12 Tf 0 g");
            PDAnnotationWidget widget = new PDAnnotationWidget();
            widget.setRectangle(new PDRectangle(50, 100, 200, 30));
            widget.setPage(page);
            page.getAnnotations().add(widget);
            field.setWidgets(List.of(widget));
            form.getFields().add(field);
            field.setValue("FILLEDVALUE");
            PDAppearanceDictionary appearance = new PDAppearanceDictionary();
            appearance.setNormalAppearance(textAppearance(pdf, "FILLEDVALUE", 200, 30));
            widget.setAppearance(appearance);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            pdf.save(out);
            input = out.toByteArray();
        }
        byte[] docFull;
        try (PdfDocument doc = PdfDocument.open(input)) {
            doc.flatten(FlattenMode.FULL, 100);
            docFull = doc.saveBytes();
        }
        int docDark = darkPixels(docFull);
        byte[] pageFull;
        try (PdfDocument doc = PdfDocument.open(input)) {
            try (PdfPage page = doc.page(0)) {
                page.flatten(FlattenMode.FULL, 100);
            }
            pageFull = doc.saveBytes();
        }
        int pageDark = darkPixels(pageFull);
        assertTrue(docDark > 50, "control doc FULL must paint value: dark=" + docDark);
        assertTrue(
                pageDark > 50,
                "page FULL must bake widget appearance before rasterizing: dark="
                        + pageDark
                        + " docDark="
                        + docDark);
        try (PDDocument pdf = Loader.loadPDF(pageFull)) {
            PDAcroForm form = pdf.getDocumentCatalog().getAcroForm();
            assertTrue(
                    form == null || form.getFields().isEmpty(),
                    "single-page page-FULL must not leave a dangling AcroForm");
        }
        assertNotNull(new ArrayList<>());
    }

    private static int darkPixels(byte[] pdfBytes) throws Exception {
        try (PdfDocument doc = PdfDocument.open(pdfBytes); PdfPage page = doc.page(0)) {
            BufferedImage image = page.renderImage(100);
            int dark = 0;
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    int rgb = image.getRGB(x, y) & 0xFFFFFF;
                    if ((rgb >> 16 & 255) < 80 && (rgb >> 8 & 255) < 80 && (rgb & 255) < 80) {
                        dark++;
                    }
                }
            }
            return dark;
        }
    }
}
