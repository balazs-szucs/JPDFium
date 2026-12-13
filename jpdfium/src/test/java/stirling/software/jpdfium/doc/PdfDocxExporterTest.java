package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.text.TextChar;
import stirling.software.jpdfium.text.TextWord;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.xml.parsers.DocumentBuilderFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DOCX {@code <w:spacing>} emission from extracted tracking.
 * Fixtures are the hand-built trio in {@code synth/docx-spacing/}
 * (Tc 3 / Tc 0 / Tc -1, see its README).
 */
class PdfDocxExporterTest {

    private static final Path SYNTH = Path.of("src/test/resources/synth/docx-spacing");

    // ---- pure detector (hand-built chars, no native code) ----

    /** Chars of one word at 16pt whose tight-box gaps are {@code gaps} each. */
    private static TextWord wordWithGaps(float fontSize, double... gaps) {
        List<TextChar> chars = new ArrayList<>();
        float x = 72f;
        for (int i = 0; i <= gaps.length; i++) {
            float width = 8f;
            chars.add(new TextChar(i, 'A' + i, x, 700f, width, fontSize * 0.7f, "Helvetica", fontSize));
            if (i < gaps.length) {
                x += width + (float) gaps[i];
            }
        }
        return new TextWord(chars, 72f, 700f, x - 72f, fontSize * 0.7f);
    }

    @Test
    void uniformPositiveTrackingIsReportedInTwips() {
        // Median gap 4.5 at 16pt -> estimate 4.5 - 1.6 = 2.9pt -> 58 twips.
        TextWord word = wordWithGaps(16f, 4.6, 3.8, 3.9, 4.9, 4.4, 5.6);
        int twips = PdfDocxExporter.detectSpacingTwips(List.of(word));
        assertEquals(58, twips);
    }

    @Test
    void untrackedTextReportsNoSpacing() {
        // Median gap 1.75 at 16pt -> estimate ~0.15pt, below threshold.
        TextWord word = wordWithGaps(16f, 1.6, 0.8, 0.9, 1.9, 1.4, 2.6);
        assertEquals(0, PdfDocxExporter.detectSpacingTwips(List.of(word)));
    }

    @Test
    void tightTrackingIsReportedNegative() {
        // Median gap 0.5 at 16pt -> estimate -1.1pt -> -22 twips.
        TextWord word = wordWithGaps(16f, 0.6, -0.2, -0.1, 0.9, 0.4, 1.6);
        int twips = PdfDocxExporter.detectSpacingTwips(List.of(word));
        assertTrue(twips < 0, "expected negative twips, got " + twips);
        assertEquals(-22, twips);
    }

    @Test
    void nonUniformGapsReportNoSpacing() {
        // Alternating 0 / 8pt gaps: median is large but the run is not uniform tracking.
        TextWord word = wordWithGaps(16f, 0.0, 8.0, 0.0, 8.0, 0.0, 8.0, 0.0, 8.0);
        assertEquals(0, PdfDocxExporter.detectSpacingTwips(List.of(word)));
    }

    @Test
    void shortWordsReportNoSpacing() {
        TextWord word = wordWithGaps(16f, 9.0, 9.0, 9.0);
        assertEquals(0, PdfDocxExporter.detectSpacingTwips(List.of(word)));
    }

    @Test
    void verticalTextReportsNoSpacing() {
        List<TextChar> chars = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            chars.add(new TextChar(i, 'A' + i, 100f, 700f - i * 20f, 8f, 11f, "Helvetica", 16f));
        }
        TextWord word = new TextWord(chars, 100f, 560f, 8f, 140f);
        assertEquals(0, PdfDocxExporter.detectSpacingTwips(List.of(word)));
    }

    // ---- DOCX package from the synth trio (native extraction) ----

    @Test
    void trackedPdfEmitsSpacingOnTrackedRunsOnly() throws Exception {
        Map<String, String> parts;
        try (PdfDocument doc = PdfDocument.open(SYNTH.resolve("tracked.pdf"))) {
            parts = unzip(PdfDocxExporter.export(doc));
        }
        assertEquals(List.of("[Content_Types].xml", "_rels/.rels", "word/document.xml"),
                List.copyOf(parts.keySet()));
        String xml = parts.get("word/document.xml");
        assertWellFormedDocumentXml(xml);
        assertTrue(xml.contains("TRACKED HEADING"), xml);
        assertTrue(xml.contains("Normal body text here"), xml);
        assertTrue(xml.contains("MMMMMMMM"), xml);
        List<Integer> spacings = spacingValues(xml);
        // Heading (Tc 3 at 16pt) and MMMMMMMM (Tc 3 at 12pt); body line has none.
        assertEquals(2, spacings.size(), xml);
        assertTrue(spacings.get(0) >= 50 && spacings.get(0) <= 75, "heading twips=" + spacings);
        assertTrue(spacings.get(1) >= 55 && spacings.get(1) <= 85, "MMMM twips=" + spacings);
        // Runs carry font and half-point size (16pt -> sz 32).
        assertTrue(xml.contains("w:ascii=\"Helvetica\""), xml);
        assertTrue(xml.contains("<w:sz w:val=\"32\"/>"), xml);
    }

    @Test
    void untrackedPdfEmitsNoSpacing() throws Exception {
        String xml;
        try (PdfDocument doc = PdfDocument.open(SYNTH.resolve("untracked.pdf"))) {
            xml = unzip(PdfDocxExporter.export(doc)).get("word/document.xml");
        }
        assertWellFormedDocumentXml(xml);
        assertTrue(xml.contains("TRACKED HEADING"), xml);
        assertFalse(xml.contains("<w:spacing"), xml);
    }

    @Test
    void tightPdfEmitsNegativeSpacingOnHeadingOnly() throws Exception {
        String xml;
        try (PdfDocument doc = PdfDocument.open(SYNTH.resolve("tight.pdf"))) {
            xml = unzip(PdfDocxExporter.export(doc)).get("word/document.xml");
        }
        assertWellFormedDocumentXml(xml);
        List<Integer> spacings = spacingValues(xml);
        assertEquals(1, spacings.size(), xml);
        assertTrue(spacings.get(0) < 0, "expected negative twips, got " + spacings);
        assertTrue(spacings.get(0) >= -30 && spacings.get(0) <= -10, "tight twips=" + spacings);
    }

    // ---- helpers ----

    private static Map<String, String> unzip(byte[] docx) throws Exception {
        Map<String, String> ordered = new java.util.LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(docx), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                ordered.put(entry.getName(), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return ordered;
    }

    private static List<Integer> spacingValues(String xml) {
        List<Integer> values = new ArrayList<>();
        int from = 0;
        while (true) {
            int start = xml.indexOf("<w:spacing w:val=\"", from);
            if (start < 0) {
                return values;
            }
            int valueStart = start + "<w:spacing w:val=\"".length();
            int valueEnd = xml.indexOf('"', valueStart);
            values.add(Integer.parseInt(xml.substring(valueStart, valueEnd)));
            from = valueEnd;
        }
    }

    private static void assertWellFormedDocumentXml(String xml) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        var document = factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        assertNotNull(document.getDocumentElement());
        assertEquals("document", document.getDocumentElement().getLocalName());
        assertFalse(document.getElementsByTagNameNS("*", "p").getLength() == 0);
    }
}
