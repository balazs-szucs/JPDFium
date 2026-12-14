package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfPageLabelEditorTest {

    @Test
    void writesRomanDecimalAndPrefixedRanges() throws Exception {
        assumeTrue(NativeRuntime.isFull());
        byte[] input = Files.readAllBytes(fixtureInput());
        byte[] labelled = PdfPageLabelEditor.setLabels(input, ranges());
        try (PdfDocument doc = PdfDocument.open(labelled)) {
            assertEquals(List.of("i", "ii", "1", "2", "App-1"), PdfPageLabels.list(doc));
        }
        assertTrue(labelled.length > input.length);
    }

    @Test
    void labelsThroughDocumentAndFile() throws Exception {
        assumeTrue(NativeRuntime.isFull());
        Path input = fixtureInput();
        try (PdfDocument doc = PdfDocument.open(input)) {
            byte[] labelled = PdfPageLabelEditor.setLabels(doc, ranges());
            try (PdfDocument reopened = PdfDocument.open(labelled)) {
                assertEquals(List.of("i", "ii", "1", "2", "App-1"), PdfPageLabels.list(reopened));
            }
            assertTrue(PdfPageLabels.list(doc).stream().allMatch(String::isEmpty),
                    "the open source document must not gain labels");
        }
        Path output = Path.of("build/page-labels-file-output.pdf");
        Files.createDirectories(output.getParent());
        PdfPageLabelEditor.setLabels(input, output, ranges());
        try (PdfDocument reopened = PdfDocument.open(output)) {
            assertEquals(List.of("i", "ii", "1", "2", "App-1"), PdfPageLabels.list(reopened));
        }
    }

    @Test
    void rejectsEmptyDuplicatesAndOutOfRangeRanges() throws Exception {
        assumeTrue(NativeRuntime.isFull());
        Path input = fixtureInput();
        assertThrows(IllegalArgumentException.class,
                () -> PdfPageLabelEditor.setLabels(Files.readAllBytes(input), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> PdfPageLabelEditor.setLabels(Files.readAllBytes(input), List.of(
                        new PdfPageLabelEditor.Range(0, PdfPageLabelEditor.Style.DECIMAL),
                        new PdfPageLabelEditor.Range(0, PdfPageLabelEditor.Style.ROMAN_LOWER))));
        assertThrows(IllegalArgumentException.class,
                () -> new PdfPageLabelEditor.Range(-1, PdfPageLabelEditor.Style.DECIMAL));
        assertThrows(IllegalArgumentException.class,
                () -> new PdfPageLabelEditor.Range(0, PdfPageLabelEditor.Style.NONE));
        try (PdfDocument doc = PdfDocument.open(input)) {
            assertThrows(IllegalArgumentException.class, () -> PdfPageLabelEditor.setLabels(doc,
                    List.of(new PdfPageLabelEditor.Range(5, PdfPageLabelEditor.Style.DECIMAL))));
        }
    }

    @Test
    void rejectsMalformedPdfBytes() {
        List<PdfPageLabelEditor.Range> ranges = List.of(
                new PdfPageLabelEditor.Range(0, PdfPageLabelEditor.Style.DECIMAL));
        assertThrows(JPDFiumException.class, () -> PdfPageLabelEditor.setLabels(new byte[0], ranges));
        assertThrows(JPDFiumException.class,
                () -> PdfPageLabelEditor.setLabels("not a pdf".getBytes(), ranges));
    }

    @Test
    void labelsHonorStartNumber(@TempDir Path ignored) throws Exception {
        assumeTrue(NativeRuntime.isFull());
        byte[] input = Files.readAllBytes(fixtureInput());
        byte[] labelled = PdfPageLabelEditor.setLabels(input, List.of(
                new PdfPageLabelEditor.Range(0, PdfPageLabelEditor.Style.DECIMAL, "", 7)));
        try (PdfDocument doc = PdfDocument.open(labelled)) {
            assertEquals(List.of("7", "8", "9", "10", "11"), PdfPageLabels.list(doc));
        }
    }

    private static List<PdfPageLabelEditor.Range> ranges() {
        return List.of(
                new PdfPageLabelEditor.Range(0, PdfPageLabelEditor.Style.ROMAN_LOWER),
                new PdfPageLabelEditor.Range(2, PdfPageLabelEditor.Style.DECIMAL),
                new PdfPageLabelEditor.Range(4, PdfPageLabelEditor.Style.DECIMAL, "App-", 1));
    }

    private static Path fixtureInput() throws Exception {
        URL url = PdfPageLabelEditorTest.class.getResource("/synth/page-label-editor/input.pdf");
        assertNotNull(url, "page label fixture missing");
        return Path.of(url.toURI());
    }
}
