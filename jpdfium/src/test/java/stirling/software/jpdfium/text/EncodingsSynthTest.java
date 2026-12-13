package stirling.software.jpdfium.text;

import stirling.software.jpdfium.PdfDocument;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Encoding default resolution for simple fonts with no
 * {@code /Encoding} entry. Integration case uses the synth trio under
 * {@code synth/encodings/}; unit cases pin the Standard-&gt;WinAnsi remap.
 */
class EncodingsSynthTest {

    // ---------- integration: synth trio ----------

    @Test
    void synthEncodingsPdfExtractsExpectedPlainText() throws Exception {
        byte[] pdf;
        String expected;
        try (InputStream in = EncodingsSynthTest.class.getResourceAsStream("/synth/encodings/input.pdf")) {
            assertNotNull(in, "synth/encodings/input.pdf missing from test resources");
            pdf = in.readAllBytes();
        }
        try (InputStream in = EncodingsSynthTest.class.getResourceAsStream("/synth/encodings/output.txt")) {
            assertNotNull(in, "synth/encodings/output.txt missing from test resources");
            expected = new String(in.readAllBytes(), StandardCharsets.UTF_8).stripTrailing();
        }
        String actual;
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            actual = PdfTextExtractor.extractPage(doc, 0).plainText();
        }
        assertEquals(expected.replace("\r\n", "\n"), actual.replace("\r\n", "\n"));
    }

    // ---------- unit: remap tables ----------

    @Test
    void winAnsiBytesReadThroughStandardComeBackAsWinAnsi() {
        // 0xE9 delivered as Oslash and 0xA9 as quotesingle by the Standard default.
        List<TextChar> chars = List.of(
                ch(0x00D8, "Times-Roman"), ch(0x0027, "Times-Roman"), ch(0x20AC, "Times-Roman"));
        List<TextChar> remapped = PdfTextExtractor.remapAbsentEncodingHighChars(
                chars, Set.of("Times-Roman"));
        assertEquals(0x00E9, remapped.get(0).unicode());
        assertEquals(0x00A9, remapped.get(1).unicode());
        assertEquals(0x20AC, remapped.get(2).unicode()); // 0x80 in both tables: unchanged
    }

    @Test
    void undefinedStandardSlotIdentityFallbackIsReDecoded() {
        // 0x8E is undefined in Standard; PDFium delivers U+008E, WinAnsi 0x8E is Zcaron.
        List<TextChar> remapped = PdfTextExtractor.remapAbsentEncodingHighChars(
                List.of(ch(0x008E, "Helvetica-Bold")), Set.of("Helvetica-Bold"));
        assertEquals(0x017D, remapped.get(0).unicode());
    }

    @Test
    void standardPayloadUnderAbsentEncodingReadsAsWinAnsi() {
        // Documented trade-off: Standard bytes E1 F1 F9 delivered as Æ æ ø
        // re-decode through WinAnsi to á ñ ù when /Encoding is absent.
        List<TextChar> chars = List.of(
                ch(0x00C6, "Courier-Bold"), ch(0x00E6, "Courier-Bold"), ch(0x00F8, "Courier-Bold"));
        List<TextChar> remapped = PdfTextExtractor.remapAbsentEncodingHighChars(
                chars, Set.of("Courier-Bold"));
        assertEquals(0x00E1, remapped.get(0).unicode());
        assertEquals(0x00F1, remapped.get(1).unicode());
        assertEquals(0x00F9, remapped.get(2).unicode());
    }

    @Test
    void nonCandidateFontsAndAsciiAreUntouched() {
        List<TextChar> chars = List.of(
                ch(0x00D8, "Helvetica"),        // /Encoding present: not a candidate
                ch(0x0061, "Times-Roman"),      // ASCII in a candidate font
                ch(0x00E9, "Times-Roman"));     // already correct unicode (WinAnsi-present shape)
        List<TextChar> remapped = PdfTextExtractor.remapAbsentEncodingHighChars(
                chars, Set.of("Times-Roman"));
        assertEquals(chars, remapped);
    }

    @Test
    void subsetPrefixIsNormalizedForMatching() {
        assertEquals("Arial", PdfTextExtractor.normalizeFontName("ABCDEF+Arial"));
        assertEquals("Helvetica", PdfTextExtractor.normalizeFontName("Helvetica"));
        List<TextChar> remapped = PdfTextExtractor.remapAbsentEncodingHighChars(
                List.of(ch(0x00D8, "ABCDEF+Arial")), Set.of("Arial"));
        assertEquals(0x00E9, remapped.get(0).unicode());
    }

    @Test
    void winAnsiTableEdgesMatchPdfium() {
        assertEquals(0x20AC, PdfTextExtractor.winAnsiUnicode(0x80));
        assertEquals(0x0178, PdfTextExtractor.winAnsiUnicode(0x9F));
        assertEquals(0x0020, PdfTextExtractor.winAnsiUnicode(0xA0));
        assertEquals(0x002D, PdfTextExtractor.winAnsiUnicode(0xAD));
        assertEquals(0x00A9, PdfTextExtractor.winAnsiUnicode(0xA9));
    }

    private static TextChar ch(int unicode, String fontName) {
        return new TextChar(0, unicode, 72f, 100f, 6f, 12f, fontName, 12f);
    }
}
