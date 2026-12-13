package stirling.software.jpdfium.text;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Korean eojeol preservation on synthetic PDFs (see
 * {@code src/test/resources/synth/eojeol/generate_eojeol_synth.py}).
 * Each fixture is a trio: PDF, expected extracted text, and the generator.
 */
class EojeolSynthPdfTest {

    private static byte[] resourceBytes(String path) throws Exception {
        try (InputStream in = EojeolSynthPdfTest.class.getResourceAsStream(path)) {
            assertNotNull(in, "missing test resource " + path);
            return in.readAllBytes();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"explicit-spaces", "justified-tj", "justified-runs"})
    void eojeolBoundariesPreserved(String name) throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        byte[] pdf = resourceBytes("/synth/eojeol/" + name + ".pdf");
        String expected = new String(
                        resourceBytes("/synth/eojeol/" + name + ".expected.txt"),
                        StandardCharsets.UTF_8)
                .strip();
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            List<PageText> pages = PdfTextExtractor.extractAll(doc);
            assertEquals(1, pages.size());
            assertEquals(expected, pages.getFirst().plainText());
        }
    }

    @Test
    void justifiedPdfYieldsOneWordPerEojeol() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        byte[] pdf = resourceBytes("/synth/eojeol/justified-tj.pdf");
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            PageText page = PdfTextExtractor.extractAll(doc).getFirst();
            assertEquals(
                    List.of("나는", "한국어를", "공부한다", "나는", "한국어를", "공부한다"),
                    page.allWords().stream().map(TextWord::text).toList());
        }
    }
}
