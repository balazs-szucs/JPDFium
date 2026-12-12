package stirling.software.jpdfium;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.doc.FillResult;
import stirling.software.jpdfium.doc.FormField;
import stirling.software.jpdfium.doc.PdfFormFiller;
import stirling.software.jpdfium.doc.PdfFormReader;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.lang.foreign.MemorySegment;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A radio fill naming an export value no kid carries must be skipped without
 * touching the group: deselecting every kid while leaving the parent value in
 * place produces a split-brain field that still reports the old selection.
 * Fixture: {@code pdfs/general/acroform-jrel13-probe.pdf} (generator:
 * {@code subagents/jrel13-forms/make_probe.py}).
 */
class PdfFormRadioGuardTest {

    private static final Path PROBE = Path.of("src/test/resources/pdfs/general/acroform-jrel13-probe.pdf");

    private static List<FormField> readRadios(Path pdf) throws Exception {
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            List<PdfPage> openPages = new ArrayList<>();
            List<MemorySegment> rawPages = new ArrayList<>();
            try {
                for (int i = 0; i < doc.pageCount(); i++) {
                    PdfPage page = doc.page(i);
                    openPages.add(page);
                    rawPages.add(page.rawHandle());
                }
                return PdfFormReader.readAll(doc.rawHandle(), rawPages).stream()
                        .filter(f -> "radioGrp".equals(f.name())).toList();
            } finally {
                for (PdfPage page : openPages) page.close();
            }
        }
    }

    private static void assertChoice2Selected(List<FormField> radios) {
        assertEquals(3, radios.size());
        for (FormField kid : radios) {
            assertEquals("Choice2", kid.value(), kid.toString());
            assertEquals("Choice2".equals(kid.exportValue()), kid.checked(), kid.toString());
        }
    }

    @Test
    void nonexistentExportLeavesGroupUntouched(@TempDir Path dir) throws Exception {
        assumeTrue(NativeRuntime.isFull(), "form filling needs the real PDFium natives");
        Path out = dir.resolve("radio-bad.pdf");
        FillResult result;
        try (PdfDocument doc = PdfDocument.open(PROBE)) {
            result = PdfFormFiller.fill(doc).radio("radioGrp", "Nope").applyAndSave(out);
        }
        assertTrue(result.skippedFields().contains("radioGrp"), result.summary());
        assertFalse(result.filledFields().contains("radioGrp"), result.summary());
        assertChoice2Selected(readRadios(out));
    }

    @Test
    void nullExportLeavesGroupUntouchedAndDoesNotThrow(@TempDir Path dir) throws Exception {
        assumeTrue(NativeRuntime.isFull(), "form filling needs the real PDFium natives");
        Path out = dir.resolve("radio-null.pdf");
        FillResult result;
        try (PdfDocument doc = PdfDocument.open(PROBE)) {
            result = PdfFormFiller.fill(doc).radio("radioGrp", null).applyAndSave(out);
        }
        assertTrue(result.skippedFields().contains("radioGrp"), result.summary());
        assertChoice2Selected(readRadios(out));
    }

    @Test
    void validExportStillSelects(@TempDir Path dir) throws Exception {
        assumeTrue(NativeRuntime.isFull(), "form filling needs the real PDFium natives");
        Path out = dir.resolve("radio-good.pdf");
        FillResult result;
        try (PdfDocument doc = PdfDocument.open(PROBE)) {
            result = PdfFormFiller.fill(doc).radio("radioGrp", "Choice3").applyAndSave(out);
        }
        assertTrue(result.filledFields().contains("radioGrp"), result.summary());
        for (FormField kid : readRadios(out)) {
            assertEquals("Choice3", kid.value(), kid.toString());
            assertEquals("Choice3".equals(kid.exportValue()), kid.checked(), kid.toString());
        }
    }
}
