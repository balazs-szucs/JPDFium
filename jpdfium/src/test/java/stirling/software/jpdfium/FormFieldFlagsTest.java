package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import stirling.software.jpdfium.doc.FormField;
import stirling.software.jpdfium.doc.FormFieldType;
import stirling.software.jpdfium.doc.PdfFormReader;
import stirling.software.jpdfium.model.Rect;

/**
 * Raw {@code /Ff} decoding on {@link FormField} (ISO 32000-1 Tables 220-222;
 * spec bit numbers are 1-based, mask = {@code 1 << (bit - 1)}). Pure unit
 * tests plus one gated integration test proving the reader passes the native
 * flags through unchanged.
 */
class FormFieldFlagsTest {

    private static FormField withFlags(FormFieldType type, int flags) {
        return new FormField(0, "f", type, "", "", false, false, false, "",
                List.of(), List.of(), new Rect(0, 0, 10, 10), flags);
    }

    @Test
    void readOnlyAndRequiredAreDerivedFromRawFlags() {
        FormField f = withFlags(FormFieldType.TEXT, 0b011);
        assertTrue(f.readOnly());
        assertTrue(f.required());
        assertEquals(0b011, f.fieldFlags());

        // Inconsistent legacy-style booleans cannot survive the canonical ctor.
        FormField inconsistent = withFlags(FormFieldType.TEXT, 0);
        assertFalse(inconsistent.readOnly());
        assertFalse(inconsistent.required());
    }

    @Test
    void legacyConstructorRecomposesOnlyBitsOneAndTwo() {
        FormField f = new FormField(0, "f", FormFieldType.TEXT, "", "", false,
                true, false, "", List.of(), List.of(), new Rect(0, 0, 10, 10));
        assertEquals(1, f.fieldFlags());
        assertTrue(f.readOnly());
        assertFalse(f.required());
        assertFalse(f.password());
        assertFalse(f.noExport());
    }

    @Test
    void commonNoExportBit() {
        assertTrue(withFlags(FormFieldType.TEXT, 1 << 2).noExport());
        assertFalse(withFlags(FormFieldType.TEXT, 0).noExport());
    }

    @Test
    void textFieldBits() {
        FormField f = withFlags(FormFieldType.TEXT,
                (1 << 12) | (1 << 13) | (1 << 20) | (1 << 22) | (1 << 23) | (1 << 24) | (1 << 25));
        assertTrue(f.multiline());
        assertTrue(f.password());
        assertTrue(f.fileSelect());
        assertTrue(f.doNotSpellCheck());
        assertTrue(f.doNotScroll());
        assertTrue(f.comb());
        assertTrue(f.richText());
        assertFalse(f.radio());
        assertFalse(f.edit());
    }

    @Test
    void buttonFieldBitsShareMasksWithTextBitsByDesign() {
        // Bit 26 is RichText for Tx and RadiosInUnison for Btn, same mask,
        // per-type meaning. Both accessors read the same raw bit.
        FormField f = withFlags(FormFieldType.RADIO, (1 << 14) | (1 << 15) | (1 << 25));
        assertTrue(f.noToggleToOff());
        assertTrue(f.radio());
        assertTrue(f.radiosInUnison());
        assertTrue(f.richText()); // same mask; only meaningful when type() == TEXT
        assertTrue(withFlags(FormFieldType.PUSHBUTTON, 1 << 16).pushButton());
        assertFalse(withFlags(FormFieldType.CHECKBOX, 0).radio());
    }

    @Test
    void choiceFieldBits() {
        // Edit is bit 19 (1 << 18), the same mask PdfFormFiller acts on.
        FormField f = withFlags(FormFieldType.COMBOBOX,
                (1 << 17) | (1 << 18) | (1 << 19) | (1 << 21) | (1 << 22) | (1 << 26));
        assertTrue(f.combo());
        assertTrue(f.edit());
        assertTrue(f.sort());
        assertTrue(f.multiSelect());
        assertTrue(f.doNotSpellCheck());
        assertTrue(f.commitOnSelChange());
        assertFalse(f.multiline());
    }

    @Test
    void hasFieldFlagReadsRawMask() {
        FormField f = withFlags(FormFieldType.TEXT, (1 << 13) | 2);
        assertTrue(f.hasFieldFlag(1 << 13));
        assertTrue(f.hasFieldFlag(2));
        assertFalse(f.hasFieldFlag(1));
    }

    @Test
    @EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
    void readerPassesNativeFlagsThrough() throws Exception {
        // Required (bit 2) + Multiline (bit 13) + Password (bit 14).
        int wanted = 2 | (1 << 12) | (1 << 13);
        byte[] input;
        try (PDDocument pdf = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(300, 300));
            pdf.addPage(page);
            PDAcroForm form = new PDAcroForm(pdf);
            pdf.getDocumentCatalog().setAcroForm(form);
            PDResources resources = new PDResources();
            resources.put(COSName.getPDFName("Helv"),
                    new PDType1Font(Standard14Fonts.FontName.HELVETICA));
            form.setDefaultResources(resources);
            form.setDefaultAppearance("/Helv 12 Tf 0 g");

            PDTextField field = new PDTextField(form);
            field.setPartialName("secret");
            field.setDefaultAppearance("/Helv 12 Tf 0 g");
            field.getCOSObject().setInt(COSName.FF, wanted);
            PDAnnotationWidget widget = new PDAnnotationWidget();
            widget.setRectangle(new PDRectangle(50, 100, 200, 30));
            widget.setPage(page);
            page.getAnnotations().add(widget);
            field.setWidgets(List.of(widget));
            form.getFields().add(field);
            field.setValue("s3cret");

            ByteArrayOutputStream output = new ByteArrayOutputStream();
            pdf.save(output);
            input = output.toByteArray();
        }
        // PDFBox wrote the flags we asked for (guards the fixture assumption,
        // independent of how the serialized form lays out the dictionary).
        try (PDDocument check = org.apache.pdfbox.Loader.loadPDF(input)) {
            var fields = check.getDocumentCatalog().getAcroForm().getFields();
            assertEquals(1, fields.size());
            assertEquals(wanted, fields.get(0).getCOSObject().getInt(COSName.FF));
        }

        try (PdfDocument doc = PdfDocument.open(input)) {
            List<PdfPage> openPages = new ArrayList<>();
            List<java.lang.foreign.MemorySegment> pages = new ArrayList<>();
            try {
                for (int p = 0; p < doc.pageCount(); p++) {
                    PdfPage page = doc.page(p);
                    openPages.add(page);
                    pages.add(page.rawHandle());
                }
                List<FormField> fields = PdfFormReader.readAll(doc.rawHandle(), pages);
                assertEquals(1, fields.size(), "expected one widget field: " + fields);
                FormField f = fields.get(0);
                assertEquals(wanted, f.fieldFlags());
                assertTrue(f.required());
                assertTrue(f.multiline());
                assertTrue(f.password());
                assertFalse(f.comb());
                assertFalse(f.noExport());
            } finally {
                for (PdfPage page : openPages) page.close();
            }
        }
    }
}
