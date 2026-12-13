package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.lang.foreign.MemorySegment;
import java.nio.file.Path;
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
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.panama.NativeRuntime;

/**
 * Generation-stamped AcroForm enumeration cache on {@link PdfDocument}:
 * repeat reads must not re-walk the native field tree, must return lists
 * identical to the live segment read, and must never serve a field value
 * written by a typed mutator (form filling, any content mutation).
 */
class FormFieldCacheTest {

    private static Path resource(String name) throws Exception {
        var url = FormFieldCacheTest.class.getResource("/pdfs/general/" + name);
        assertNotNull(url, name + " test resource missing");
        return Path.of(url.toURI());
    }

    /** Live segment read, the pre-cache behaviour, for equality comparison. */
    private static List<FormField> liveReadAll(PdfDocument doc) {
        List<PdfPage> openPages = new ArrayList<>();
        try {
            List<MemorySegment> pages = new ArrayList<>();
            for (int p = 0; p < doc.pageCount(); p++) {
                PdfPage page = doc.page(p);
                openPages.add(page);
                pages.add(page.rawHandleForRead());
            }
            return PdfFormReader.readAll(doc.rawHandleForRead(), pages);
        } finally {
            for (PdfPage page : openPages) page.close();
        }
    }

    @Test
    void repeatEnumerationIsServedFromCacheWithoutNativeReread() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        try (PdfDocument doc = PdfDocument.open(resource("all_form_fields.pdf"))) {
            List<FormField> first = doc.formFields();
            assertTrue(!first.isEmpty(), "fixture must carry form fields");
            assertEquals(first, liveReadAll(doc),
                    "cached enumeration must match the live native read field for field");

            long before = PdfFormReader.nativeReadCount();
            for (int i = 0; i < 50; i++) {
                assertSame(first, doc.formFields());
            }
            assertSame(first, PdfFormReader.readAll(doc),
                    "the document overload of PdfFormReader must share the cache");
            assertEquals(before, PdfFormReader.nativeReadCount(),
                    "repeat enumeration must not re-run the native field walk");

            assertThrows(UnsupportedOperationException.class,
                    () -> first.add(first.get(0)),
                    "the cached list must be unmodifiable");
            assertThrows(UnsupportedOperationException.class,
                    () -> first.get(0).options().add("x"),
                    "field option lists must be unmodifiable so callers cannot pollute the cache");
        }
    }

    @Test
    void pageSliceIsServedFromCacheAndMatchesLiveRead() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        try (PdfDocument doc = PdfDocument.open(resource("all_form_fields.pdf"))) {
            List<FormField> onPage;
            try (PdfPage page = doc.page(0)) {
                onPage = PdfFormReader.readPage(doc.rawHandleForRead(), page.rawHandleForRead(), 0);
            }
            assertEquals(onPage, doc.formFields(0));
            assertEquals(onPage, PdfFormReader.readPage(doc, 0));

            long before = PdfFormReader.nativeReadCount();
            for (int i = 0; i < 10; i++) {
                assertEquals(onPage, doc.formFields(0));
            }
            assertEquals(before, PdfFormReader.nativeReadCount(),
                    "page reads from a warm cache must not re-run the native field walk");

            assertThrows(IllegalArgumentException.class, () -> doc.formFields(-1));
            assertThrows(IllegalArgumentException.class, () -> doc.formFields(doc.pageCount()));
        }
    }

    @Test
    void fillInvalidatesCacheAndNextReadSeesNewValue() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        try (PdfDocument doc = PdfDocument.open(resource("all_form_fields.pdf"))) {
            FormField textField = doc.formFields().stream()
                    .filter(f -> f.type() == FormFieldType.TEXT && !f.name().isEmpty())
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("fixture must carry a text field"));
            String beforeValue = textField.value();
            List<FormField> cachedBeforeFill = doc.formFields();
            assertSame(textField, cachedBeforeFill.stream()
                    .filter(f -> f.name().equals(textField.name()))
                    .findFirst().orElseThrow());

            FillResult result = PdfFormFiller.fill(doc)
                    .text(textField.name(), "fd185-filled").apply();
            assertTrue(result.filledFields().contains(textField.name()),
                    "the text field must accept a value, got: " + result);

            long before = PdfFormReader.nativeReadCount();
            List<FormField> afterFill = doc.formFields();
            assertEquals(before + 1, PdfFormReader.nativeReadCount(),
                    "the first enumeration after a fill must re-read the native field tree");
            assertNotSame(cachedBeforeFill, afterFill);
            String afterValue = afterFill.stream()
                    .filter(f -> f.name().equals(textField.name()))
                    .map(FormField::value)
                    .findFirst()
                    .orElseThrow();
            assertNotEquals(beforeValue, afterValue,
                    "a stale cached value survived the fill");
            assertTrue(afterValue.contains("fd185-filled"),
                    "filled value must be visible after invalidation, got: " + afterValue);
            assertSame(afterFill, doc.formFields());
            assertEquals(before + 1, PdfFormReader.nativeReadCount());
        }
    }

    @Test
    void contentMutationInvalidatesCache() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        try (PdfDocument doc = PdfDocument.open(resource("all_form_fields.pdf"))) {
            List<FormField> first = doc.formFields();
            // Every typed mutator funnels through markContentModified; it is
            // the hook that must drop the field snapshot.
            doc.markContentModified();

            long before = PdfFormReader.nativeReadCount();
            List<FormField> again = doc.formFields();
            assertEquals(before + 1, PdfFormReader.nativeReadCount(),
                    "enumeration after a content mutation must re-read the native field tree");
            assertNotSame(first, again);
            assertEquals(first, again, "unchanged content must re-read identically");
            assertSame(again, doc.formFields());
        }
    }

    @Test
    void closedDocumentDropsCacheAndRefusesEnumeration() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        PdfDocument doc = PdfDocument.open(resource("all_form_fields.pdf"));
        assertTrue(!doc.formFields().isEmpty());
        doc.close();
        assertThrows(IllegalStateException.class, doc::formFields);
        assertThrows(IllegalStateException.class, () -> doc.formFields(0));
    }

    @Test
    void thousandFieldEnumerationMatchesLiveAndCacheServesRepeats() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        byte[] bytes = synthThousandFields();
        try (PdfDocument doc = PdfDocument.open(bytes)) {
            // Pages stay open across the live loop, exactly as a caller of
            // the segment API would hold them, so the timing isolates the
            // field walk itself from page open/close.
            List<PdfPage> openPages = new ArrayList<>();
            List<MemorySegment> pages = new ArrayList<>();
            List<FormField> live;
            long liveMs;
            try {
                for (int p = 0; p < doc.pageCount(); p++) {
                    PdfPage page = doc.page(p);
                    openPages.add(page);
                    pages.add(page.rawHandleForRead());
                }
                live = PdfFormReader.readAll(doc.rawHandleForRead(), pages);
                assertEquals(1000, live.size());
                assertEquals("field_0", live.get(0).name());
                assertEquals("field_999", live.get(999).name());

                long liveStart = System.nanoTime();
                for (int i = 0; i < 50; i++) {
                    assertEquals(live, PdfFormReader.readAll(doc.rawHandleForRead(), pages));
                }
                liveMs = (System.nanoTime() - liveStart) / 1_000_000;
            } finally {
                for (PdfPage page : openPages) page.close();
            }

            List<FormField> first = doc.formFields();
            assertEquals(live, first);
            long before = PdfFormReader.nativeReadCount();
            long cachedStart = System.nanoTime();
            for (int i = 0; i < 50; i++) {
                assertSame(first, doc.formFields());
            }
            long cachedMs = (System.nanoTime() - cachedStart) / 1_000_000;
            assertEquals(before, PdfFormReader.nativeReadCount(),
                    "50 cached enumerations of 1000 fields must not re-run the native walk");
            System.out.printf(
                    "FD185 live 50x1000 fields=%d ms, cached 50x1000 fields=%d ms%n",
                    liveMs, cachedMs);
        }
    }

    /** 10 pages x 100 text fields, built with PDFBox independent of the reader. */
    private static byte[] synthThousandFields() throws Exception {
        try (PDDocument pdf = new PDDocument()) {
            PDAcroForm form = new PDAcroForm(pdf);
            pdf.getDocumentCatalog().setAcroForm(form);
            PDResources resources = new PDResources();
            resources.put(COSName.getPDFName("Helv"),
                    new PDType1Font(Standard14Fonts.FontName.HELVETICA));
            form.setDefaultResources(resources);
            form.setDefaultAppearance("/Helv 8 Tf 0 g");
            int idx = 0;
            for (int p = 0; p < 10; p++) {
                PDPage page = new PDPage(new PDRectangle(612, 792));
                pdf.addPage(page);
                for (int k = 0; k < 100; k++) {
                    PDTextField field = new PDTextField(form);
                    field.setPartialName("field_" + idx);
                    field.setDefaultAppearance("/Helv 8 Tf 0 g");
                    PDAnnotationWidget widget = new PDAnnotationWidget();
                    int col = k % 10;
                    int row = k / 10;
                    widget.setRectangle(new PDRectangle(
                            36 + col * 55, 720 - row * 40, 86 + col * 55, 750 - row * 40));
                    widget.setPage(page);
                    page.getAnnotations().add(widget);
                    field.setWidgets(List.of(widget));
                    form.getFields().add(field);
                    field.setValue("value_" + idx);
                    idx++;
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            pdf.save(out);
            return out.toByteArray();
        }
    }
}
