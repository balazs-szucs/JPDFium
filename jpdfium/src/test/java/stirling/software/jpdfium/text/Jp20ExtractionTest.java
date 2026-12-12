package stirling.software.jpdfium.text;

import stirling.software.jpdfium.PdfDocument;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class Jp20ExtractionTest {

    private static final String JP = "日本語のテキストです";
    private static final String MONGO = "ᠮᠣᠩᠭᠣᠯᠪᠢᠴᠢᠭ";

    private static Path fixture(String name) throws Exception {
        var url = Jp20ExtractionTest.class.getResource("/pdfs/jp20/" + name);
        assertNotNull(url, "missing fixture " + name);
        return Path.of(url.toURI());
    }

    private static String plain(String name) throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture(name))) {
            return PdfTextExtractor.extractPage(doc, 0).plainText();
        }
    }

    private static String plainRecovered(String name) throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture(name))) {
            return PdfTextExtractor.extractPageWithUnicodeRecovery(doc, 0).plainText();
        }
    }

    @Test
    void controlHorizontalTextUnchanged() throws Exception {
        assertEquals(JP + "\nHello World", plain("jp20-control-h.pdf"));
        assertEquals(JP + "\nHello World", plainRecovered("jp20-control-h.pdf"));
    }

    @Test
    void puaToUnicodeRecoversViaFontCmap() throws Exception {
        String nativeText = plain("jp20-pua-tounicode.pdf");
        assertTrue(nativeText.chars().anyMatch(cp -> cp >= 0xE000 && cp <= 0xF8FF), nativeText);
        assertEquals(JP, plainRecovered("jp20-pua-tounicode.pdf"));
    }

    @Test
    void missingToUnicodeRecoversViaFontCmap() throws Exception {
        assertFalse(plain("jp20-no-tounicode.pdf").equals(JP));
        assertEquals(JP, plainRecovered("jp20-no-tounicode.pdf"));
    }

    @Test
    void partialToUnicodeRecoversPuaCharsOnly() throws Exception {
        String recovered = plainRecovered("jp20-partial-tounicode.pdf");
        assertFalse(recovered.chars().anyMatch(cp -> cp >= 0xE000 && cp <= 0xF8FF), recovered);
        assertEquals("日本語テテキストです", recovered);
    }

    @Test
    void verticalColumnsGroupByColumn() throws Exception {
        assertEquals("縦書きのテ\nスト123", plain("jp20-vertical-h.pdf"));
        assertEquals("縦書きのテ\nスト123", plain("jp20-vertical-v.pdf"));
    }

    @Test
    void rotatedCjkIsOneLine() throws Exception {
        assertEquals(JP, plain("jp20-rotated-cjk.pdf"));
    }

    @Test
    void mongolianVerticalIsOneLine() throws Exception {
        assertEquals(MONGO, plain("jp20-mongolian-v.pdf"));
    }

    @Test
    void recoveryCoversAllPagesApi() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture("jp20-pua-tounicode.pdf"))) {
            var pages = PdfTextExtractor.extractAllWithUnicodeRecovery(doc);
            assertEquals(1, pages.size());
            assertEquals(JP, pages.get(0).plainText());
        }
    }
}
