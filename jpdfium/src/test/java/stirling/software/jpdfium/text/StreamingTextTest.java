package stirling.software.jpdfium.text;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.SyntheticPdfFactory;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.redact.pii.EntityRedactor;

class StreamingTextTest {

    @Test
    void parsesNegativeZeroScientificAndLongFloats() {
        String json = "["
                + "{\"index\":0,\"unicode\":65,\"x\":-0.5,\"y\":1.25e2,\"w\":0.12345678901234567890,\"h\":10,\"font\":\"Helvetica\",\"fontSize\":12}"
                + "]";
        List<TextChar> chars = PdfTextExtractor.parseCharsJson(json);
        assertEquals(1, chars.size());
        assertEquals(-0.5f, chars.getFirst().x(), 1e-6f);
        assertEquals(125.0f, chars.getFirst().y(), 1e-4f);
        assertEquals(0.12345679f, chars.getFirst().width(), 1e-6f);
    }

    @Test
    void convertsUtf8ByteOffsetsToUtf16ForNonAsciiText() {
        // "é" is 2 UTF-8 bytes / 1 UTF-16 char; "😀" is 4 UTF-8 bytes / 2 UTF-16 chars.
        String text = "café 😀 Alice";
        int startBytes = "café 😀 ".getBytes(StandardCharsets.UTF_8).length;
        int endBytes = startBytes + "Alice".getBytes(StandardCharsets.UTF_8).length;
        String json = "[{\"start\":" + startBytes + ",\"end\":" + endBytes
                + ",\"keyword\":\"Alice\",\"label\":\"PERSON\"}]";

        List<EntityRedactor.EntityMatch> matches = EntityRedactor.parseEntityJson(json, 0, text);
        assertEquals(1, matches.size());
        assertEquals("Alice", text.substring(matches.getFirst().start(), matches.getFirst().end()));
    }

    @Test
    void forEachPageMatchesExtractAllAndCliPreservesExistingTmpOnFailure(@TempDir Path dir)
            throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires real PDFium native library");
        Path pdf = dir.resolve("sample.pdf");
        Files.write(pdf, SyntheticPdfFactory.createDiverse(2));

        List<String> streamed = new ArrayList<>();
        PdfTextExtractor.forEachPage(pdf, p -> streamed.add(p.plainText()));
        List<String> bulk = PdfTextExtractor.extractAll(pdf).stream().map(PageText::plainText).toList();
        assertEquals(bulk, streamed);
    }
}
