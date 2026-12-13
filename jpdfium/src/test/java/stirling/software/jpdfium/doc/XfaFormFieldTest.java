package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfImageConverter;
import stirling.software.jpdfium.PdfPage;

/**
 * XFA-backed forms (synth fixtures in {@code pdfs/xfa-form/}): detection via
 * {@link PdfFormReader#formKind}, field enumeration over {@code XFAWidget}
 * annotations, and honest empty results for a pure-XFA document (the shipped
 * native has no XFA engine, so XFA-only content renders blank and yields no
 * fields -- {@code hasXfa()} is how callers tell that apart from "no form").
 *
 * <p>Integration-gated: requires the real PDFium native.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class XfaFormFieldTest {

    private static Path xfaResource(String name) throws Exception {
        var url = XfaFormFieldTest.class.getResource("/pdfs/xfa-form/" + name);
        assertNotNull(url, name + " test resource missing");
        return Path.of(url.toURI());
    }

    private static Path generalResource(String name) throws Exception {
        var url = XfaFormFieldTest.class.getResource("/pdfs/general/" + name);
        assertNotNull(url, name + " test resource missing");
        return Path.of(url.toURI());
    }

    private static List<FormField> readAllFields(PdfDocument doc) {
        List<MemorySegment> raws = new ArrayList<>();
        List<PdfPage> open = new ArrayList<>();
        try {
            for (int p = 0; p < doc.pageCount(); p++) {
                PdfPage page = doc.page(p);
                open.add(page);
                raws.add(page.rawHandle());
            }
            return PdfFormReader.readAll(doc.rawHandle(), raws);
        } finally {
            for (PdfPage page : open) page.close();
        }
    }

    private static int nonWhitePixels(BufferedImage img) {
        int n = 0;
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                if ((img.getRGB(x, y) & 0xFFFFFF) != 0xFFFFFF) n++;
            }
        }
        return n;
    }

    @Test
    void hybridWidgetPlusXfaStreamEnumeratesShellField() throws Exception {
        try (PdfDocument doc = PdfDocument.open(xfaResource("fd521_hybrid_widget_xfa.pdf"))) {
            assertEquals(FormKind.XFA, PdfFormReader.formKind(doc.rawHandle()));

            List<FormField> fields = readAllFields(doc);
            assertEquals(1, fields.size(), fields.toString());
            FormField f = fields.get(0);
            assertEquals("hybridField", f.name());
            assertEquals(FormFieldType.TEXT, f.type());
            assertEquals("hybridVal", f.value());
            assertFalse(f.xfaWidget(), "plain Widget annot must not be marked xfaWidget");

            DocInfo info = DocInfo.analyze(doc);
            assertEquals(FormKind.XFA, info.formKind());
            assertTrue(info.hasXfa());
            assertTrue(info.hasFormFields());
            assertEquals(1, info.formFieldCount());
            assertTrue(info.summary().contains("XFA form"), info.summary());
            assertTrue(info.toJson().contains("\"hasXfa\":true"), info.toJson());
            assertTrue(info.toJson().contains("\"formKind\":\"XFA\""), info.toJson());
        }
    }

    @Test
    void hybridXfaArrayFormIsDetectedAsXfa() throws Exception {
        try (PdfDocument doc = PdfDocument.open(xfaResource("fd521_hybrid_xfa_array.pdf"))) {
            assertEquals(FormKind.XFA, PdfFormReader.formKind(doc.rawHandle()));
            List<FormField> fields = readAllFields(doc);
            assertEquals(1, fields.size(), fields.toString());
            assertEquals("hybridField", fields.get(0).name());
            assertTrue(DocInfo.analyze(doc).hasXfa());
        }
    }

    @Test
    void xfaWidgetAnnotIsEnumeratedAndMarked() throws Exception {
        try (PdfDocument doc = PdfDocument.open(xfaResource("fd521_xfawidget.pdf"))) {
            assertEquals(FormKind.XFA, PdfFormReader.formKind(doc.rawHandle()));

            List<FormField> fields = readAllFields(doc);
            assertEquals(1, fields.size(), fields.toString());
            FormField f = fields.get(0);
            assertEquals("xfaWidgetField", f.name());
            assertEquals(FormFieldType.TEXT, f.type());
            assertEquals("xfaVal", f.value());
            assertEquals("xfaWidgetField tooltip", f.tooltip());
            assertTrue(f.xfaWidget(), "XFAWidget annot must be marked xfaWidget");

            DocInfo info = DocInfo.analyze(doc);
            assertTrue(info.hasFormFields(), "XFAWidget annots count as form fields");
            assertEquals(1, info.formFieldCount());
            assertEquals(1, info.annotationCounts().getOrDefault(AnnotationType.XFA_WIDGET, 0));

            String xfdf = PdfAnnotationExchange.exportFormXfdf(doc);
            assertTrue(xfdf.contains("<field name=\"xfaWidgetField\">"), xfdf);
            assertTrue(xfdf.contains("<value>xfaVal</value>"), xfdf);

            String fdf = new String(PdfAnnotationExchange.exportFdf(doc), StandardCharsets.UTF_8);
            assertTrue(fdf.contains("/Subtype /XFAWidget"), fdf);
        }
    }

    @Test
    void pureXfaHasNoFieldsButIsDetectedAndRendersBlank() throws Exception {
        try (PdfDocument doc = PdfDocument.open(xfaResource("fd521_pure_xfa.pdf"))) {
            assertEquals(FormKind.XFA, PdfFormReader.formKind(doc.rawHandle()));
            assertTrue(readAllFields(doc).isEmpty(),
                    "no on-disk widget annots -> no enumerable fields");

            DocInfo info = DocInfo.analyze(doc);
            assertTrue(info.hasXfa());
            assertFalse(info.hasFormFields());
            assertEquals(0, info.formFieldCount());

            BufferedImage img = PdfImageConverter.pageToImage(doc, 0, 72);
            assertEquals(0, nonWhitePixels(img),
                    "pure-XFA page content must stay blank (no XFA engine), "
                            + "not silently pass as a blank-page document");
        }
    }

    @Test
    void widgetOnlyInAcroFormFieldsIsNotEnumeratedFromPages() throws Exception {
        try (PdfDocument doc = PdfDocument.open(xfaResource("fd521_orphan_widget.pdf"))) {
            assertEquals(FormKind.XFA, PdfFormReader.formKind(doc.rawHandle()));
            try (PdfPage page = doc.page(0)) {
                assertTrue(page.annotations().isEmpty());
            }
            assertTrue(readAllFields(doc).isEmpty(),
                    "enumeration is per-page annots; a /Fields-only widget has no page widget");
            assertFalse(DocInfo.analyze(doc).hasFormFields());
        }
    }

    @Test
    void nonXfaAcroFormReportsAcroformKind() throws Exception {
        try (PdfDocument doc = PdfDocument.open(generalResource("all_form_fields.pdf"))) {
            assertEquals(FormKind.ACROFORM, PdfFormReader.formKind(doc.rawHandle()));
            assertFalse(DocInfo.analyze(doc).hasXfa());
        }
    }

    @Test
    void formlessDocumentReportsNoneKind() throws Exception {
        try (PdfDocument doc = PdfDocument.open(generalResource("basic-text.pdf"))) {
            assertEquals(FormKind.NONE, PdfFormReader.formKind(doc.rawHandle()));
            DocInfo info = DocInfo.analyze(doc);
            assertEquals(FormKind.NONE, info.formKind());
            assertFalse(info.hasXfa());
            assertFalse(info.hasFormFields());
        }
    }
}
