package stirling.software.jpdfium;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.doc.FillResult;
import stirling.software.jpdfium.doc.FormField;
import stirling.software.jpdfium.doc.FormFieldType;
import stirling.software.jpdfium.doc.PdfFormFiller;
import stirling.software.jpdfium.doc.PdfFormReader;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.lang.foreign.MemorySegment;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PdfFormFillerZooTest {

    private static final Path ZOO = Path.of("src/test/resources/pdfs/general/acroform-zoo.pdf");

    private static List<FormField> readAll(Path pdf) throws Exception {
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            List<PdfPage> openPages = new ArrayList<>();
            List<MemorySegment> rawPages = new ArrayList<>();
            try {
                for (int i = 0; i < doc.pageCount(); i++) {
                    PdfPage page = doc.page(i);
                    openPages.add(page);
                    rawPages.add(page.rawHandle());
                }
                return PdfFormReader.readAll(doc.rawHandle(), rawPages);
            } finally {
                for (PdfPage page : openPages) page.close();
            }
        }
    }

    private static List<FormField> byName(List<FormField> fields, String name) {
        return fields.stream().filter(f -> f.name().equals(name)).toList();
    }

    private static FormField one(List<FormField> fields, String name) {
        List<FormField> matches = byName(fields, name);
        assertEquals(1, matches.size(), "expected one widget for " + name + " in " + fields);
        return matches.getFirst();
    }

    @Test
    void textFieldsAreReplacedNotInsertedInto(@TempDir Path dir) throws Exception {
        assumeTrue(NativeRuntime.isFull(), "form filling needs the real PDFium natives");
        Path out = dir.resolve("filled.pdf");
        FillResult result;
        try (PdfDocument doc = PdfDocument.open(ZOO)) {
            result = PdfFormFiller.fill(doc)
                    .text("txSimple", "FILLED-TX")
                    .text("person.name", "FILLED-NESTED")
                    .text("inherit", "FILLED-INH")
                    .text("dupTx", "FILLED-DUP")
                    .text("comboEdit", "FILLED-EDITCOMBO")
                    .applyAndSave(out);
        }
        for (String name : List.of("txSimple", "person.name", "inherit", "dupTx", "comboEdit")) {
            assertTrue(result.filledFields().contains(name), name + " must be reported filled: " + result.summary());
        }
        List<FormField> after = readAll(out);
        assertEquals("FILLED-TX", one(after, "txSimple").value());
        assertEquals("FILLED-NESTED", one(after, "person.name").value());
        assertEquals("FILLED-INH", one(after, "inherit").value());
        assertEquals("FILLED-EDITCOMBO", one(after, "comboEdit").value());
        assertEquals(2, byName(after, "dupTx").size());
        for (FormField dup : byName(after, "dupTx")) {
            assertEquals("FILLED-DUP", dup.value());
        }
    }

    @Test
    void clearingTextFieldEmptiesIt(@TempDir Path dir) throws Exception {
        assumeTrue(NativeRuntime.isFull(), "form filling needs the real PDFium natives");
        Path out = dir.resolve("cleared.pdf");
        FillResult result;
        try (PdfDocument doc = PdfDocument.open(ZOO)) {
            result = PdfFormFiller.fill(doc)
                    .text("txSimple", "")
                    .fromMap(Map.of("passwd", "newpw"))
                    .applyAndSave(out);
        }
        assertTrue(result.filledFields().contains("txSimple"), result.summary());
        assertTrue(result.filledFields().contains("passwd"), result.summary());
        List<FormField> after = readAll(out);
        assertEquals("", one(after, "txSimple").value());
        assertEquals("newpw", one(after, "passwd").value());
    }

    @Test
    void choiceAndButtonFieldsCommit(@TempDir Path dir) throws Exception {
        assumeTrue(NativeRuntime.isFull(), "form filling needs the real PDFium natives");
        Path out = dir.resolve("choices.pdf");
        FillResult result;
        try (PdfDocument doc = PdfDocument.open(ZOO)) {
            result = PdfFormFiller.fill(doc)
                    .select("combo", "Label A")
                    .selectMultiple("listMulti", List.of("Green", "Yellow"))
                    .select("inheritedChoice", "Three")
                    .radio("gender", "Choice3")
                    .check("agreeMulti")
                    .uncheck("agreeSep")
                    .applyAndSave(out);
        }
        for (String name : List.of("combo", "listMulti", "inheritedChoice", "gender", "agreeMulti", "agreeSep")) {
            assertTrue(result.filledFields().contains(name), name + " must be reported filled: " + result.summary());
        }
        List<FormField> after = readAll(out);
        FormField combo = one(after, "combo");
        assertEquals("EXP-A", combo.value());
        assertEquals(List.of(0), combo.selectedOptionIndices());
        FormField list = one(after, "listMulti");
        assertEquals(List.of(1, 3), list.selectedOptionIndices());
        assertEquals(List.of(2), one(after, "inheritedChoice").selectedOptionIndices());
        List<FormField> gender = byName(after, "gender");
        assertEquals(3, gender.size());
        for (FormField kid : gender) {
            assertEquals("Choice3", kid.value());
            assertEquals("Choice3".equals(kid.exportValue()), kid.checked(), kid.toString());
        }
        for (FormField kid : byName(after, "agreeMulti")) {
            assertEquals("Yes", kid.value());
            assertTrue(kid.checked(), "every widget of a checked multi-widget checkbox must be checked: " + kid);
        }
        FormField sep = one(after, "agreeSep");
        assertEquals("Off", sep.value());
        assertFalse(sep.checked());
    }

    @Test
    void readerReportsZooTypesValuesAndFlags() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "form reading needs the real PDFium natives");
        List<FormField> fields = readAll(ZOO);
        FormField combo = one(fields, "combo");
        assertEquals(FormFieldType.COMBOBOX, combo.type());
        assertEquals("EXP-B", combo.value());
        assertEquals(List.of("Label A", "Label B", "Label C"), combo.options());
        assertEquals(List.of(1), combo.selectedOptionIndices());
        assertEquals(FormFieldType.COMBOBOX, one(fields, "comboEdit").type());
        assertEquals("FreeText42", one(fields, "comboEdit").value());
        assertEquals(FormFieldType.LISTBOX, one(fields, "listMulti").type());
        assertEquals(List.of(0, 2), one(fields, "listMulti").selectedOptionIndices());
        assertEquals(FormFieldType.SIGNATURE, one(fields, "signature1").type());
        assertEquals(FormFieldType.PUSHBUTTON, one(fields, "pushBtn").type());
        assertTrue(one(fields, "calcTotal").readOnly());
        assertTrue(one(fields, "inherit").required());
        assertEquals("InheritV", one(fields, "inherit").value());
        assertEquals("NestedVal", one(fields, "person.name").value());
    }
}
