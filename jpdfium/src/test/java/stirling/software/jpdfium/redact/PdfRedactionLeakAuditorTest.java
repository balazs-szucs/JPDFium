package stirling.software.jpdfium.redact;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.zip.Deflater;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure-Java tests for {@link PdfRedactionLeakAuditor}; no native libraries are used.
 */
class PdfRedactionLeakAuditorTest {

    private static final List<String> FIXTURE_TERMS =
            List.of("secret@example.com", "Confidential", "Redwood Project");

    @Test
    void detectsMailtoLinkUriWithOctalEscapedLiteralString() {
        var objects = baseOnePageObjects();
        objects.set(2, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] "
                + "/Contents 4 0 R /Annots [5 0 R] >>");
        objects.add("<< /Type /Annot /Subtype /Link /Rect [10 10 120 30] "
                + "/A << /S /URI /URI (mailto:secret\\100example.com) >> >>");

        var report = PdfRedactionLeakAuditor.audit(buildPdf(objects, 1, null),
                List.of("secret@example.com"));

        assertFalse(report.clean());
        assertTrue(report.hasHighSeverityLeaks());
        assertTrue(report.checkedVectors().contains(
                PdfRedactionLeakAuditor.LeakVector.LINK_URI));
        assertTrue(report.findings().stream().anyMatch(f ->
                f.vector() == PdfRedactionLeakAuditor.LeakVector.LINK_URI
                        && "secret@example.com".equals(f.termMatched())));
    }

    @Test
    void detectsActualTextInsideContentStreamMarkedContent() {
        var objects = baseOnePageObjects();
        objects.set(3, contentObject(
                "BT /Span << /ActualText (Top Secret) >> BDC (Visible) Tj EMC ET"));

        var report = PdfRedactionLeakAuditor.audit(buildPdf(objects, 1, null),
                List.of("top secret"));

        assertTrue(report.findings().stream().anyMatch(f ->
                f.vector() == PdfRedactionLeakAuditor.LeakVector.ACTUAL_TEXT
                        && "top secret".equals(f.termMatched())));
    }

    @Test
    void detectsUtf16BeHexOutlineTitle() {
        var objects = baseOnePageObjects();
        objects.set(0, "<< /Type /Catalog /Pages 2 0 R /Outlines 5 0 R >>");
        objects.add("<< /Type /Outlines /First 6 0 R /Last 6 0 R /Count 1 >>");
        objects.add("<< /Title <FEFF0043006F006E0066006900640065006E007400690061006C> "
                + "/Parent 5 0 R >>");

        var report = PdfRedactionLeakAuditor.audit(buildPdf(objects, 1, null),
                List.of("confidential"));

        assertTrue(report.findings().stream().anyMatch(f ->
                f.vector() == PdfRedactionLeakAuditor.LeakVector.OUTLINE_TITLE
                        && f.objectNumber() == 6
                        && "confidential".equals(f.termMatched())));
    }

    @Test
    void detectsInfoDictionaryAuthorAndTitle() {
        var objects = baseOnePageObjects();
        objects.set(0, "<< /Type /Catalog /Pages 2 0 R /Info 5 0 R >>");
        objects.add("<< /Author (Alice Example) /Title (Confidential Plan) >>");

        var report = PdfRedactionLeakAuditor.audit(buildPdf(objects, 1, 5),
                List.of("alice example", "confidential plan"));

        assertTrue(report.findings().stream().anyMatch(f ->
                f.vector() == PdfRedactionLeakAuditor.LeakVector.INFO_DICT
                        && "alice example".equals(f.termMatched())));
        assertTrue(report.findings().stream().anyMatch(f ->
                f.vector() == PdfRedactionLeakAuditor.LeakVector.INFO_DICT
                        && "confidential plan".equals(f.termMatched())));
    }

    @Test
    void detectsFlateCompressedXmpMetadataLeak() {
        var objects = baseOnePageObjects();
        objects.set(0, "<< /Type /Catalog /Pages 2 0 R /Metadata 5 0 R >>");
        String xmp = "<?xpacket begin=\"\"?><x:xmpmeta xmlns:x=\"adobe:ns:meta/\">"
                + "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">"
                + "<rdf:Description xmlns:dc=\"http://purl.org/dc/elements/1.1/\" "
                + "dc:title=\"Confidential XMP Secret\"/></rdf:RDF></x:xmpmeta>"
                + "<?xpacket end=\"w\"?>";
        objects.add(streamObject("/Type /Metadata /Subtype /XML /Filter /FlateDecode",
                deflate(xmp.getBytes(StandardCharsets.UTF_8))));

        var report = PdfRedactionLeakAuditor.audit(buildPdf(objects, 1, null),
                List.of("confidential xmp secret"));

        assertTrue(report.findings().stream().anyMatch(f ->
                f.vector() == PdfRedactionLeakAuditor.LeakVector.XMP_METADATA
                        && "confidential xmp secret".equals(f.termMatched())));
    }

    @Test
    void rejectsXmpDoctypeXxeWithoutExternalAccess() {
        var objects = baseOnePageObjects();
        objects.set(0, "<< /Type /Catalog /Pages 2 0 R /Metadata 5 0 R >>");
        String xmp = "<?xml version=\"1.0\"?><!DOCTYPE xmp ["
                + "<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>"
                + "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">"
                + "<body>&xxe; Confidential</body></x:xmpmeta>";
        objects.add(streamObject("/Type /Metadata /Subtype /XML",
                xmp.getBytes(StandardCharsets.UTF_8)));

        var report = PdfRedactionLeakAuditor.audit(buildPdf(objects, 1, null),
                List.of("confidential"));

        assertTrue(report.findings().stream().anyMatch(f ->
                f.vector() == PdfRedactionLeakAuditor.LeakVector.XMP_METADATA
                        && "DOCTYPE".equals(f.termMatched())));
        assertTrue(report.findings().stream().anyMatch(f ->
                f.vector() == PdfRedactionLeakAuditor.LeakVector.XMP_METADATA
                        && "confidential".equals(f.termMatched())));
        assertTrue(report.findings().stream().noneMatch(f ->
                f.evidence().contains("root:")));
    }

    @Test
    void detectsAcroFormValue() {
        var objects = baseOnePageObjects();
        objects.set(0, "<< /Type /Catalog /Pages 2 0 R /AcroForm 5 0 R >>");
        objects.set(2, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] "
                + "/Contents 4 0 R /Annots [6 0 R] >>");
        objects.add("<< /Fields [6 0 R] >>");
        objects.add("<< /Type /Annot /Subtype /Widget /FT /Tx /T (email) "
                + "/V (secret@example.com) /Rect [0 0 100 20] >>");

        var report = PdfRedactionLeakAuditor.audit(buildPdf(objects, 1, null),
                List.of("secret@example.com"));

        assertTrue(report.findings().stream().anyMatch(f ->
                f.vector() == PdfRedactionLeakAuditor.LeakVector.FORM_FIELD
                        && "secret@example.com".equals(f.termMatched())));
    }

    @Test
    void detectsAnnotationContentsSubjAndPopup() {
        var objects = baseOnePageObjects();
        objects.set(2, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] "
                + "/Contents 4 0 R /Annots [5 0 R] >>");
        objects.add("<< /Type /Annot /Subtype /Text /Rect [0 0 20 20] "
                + "/Contents (Note: Confidential) /Subj (Confidential subject) "
                + "/Popup 6 0 R >>");
        objects.add("<< /Type /Annot /Subtype /Popup /Rect [0 0 20 20] "
                + "/Contents (Popup Confidential) /Parent 5 0 R >>");

        var report = PdfRedactionLeakAuditor.audit(buildPdf(objects, 1, null),
                List.of("confidential"));

        assertTrue(report.findings().stream().anyMatch(f ->
                f.vector() == PdfRedactionLeakAuditor.LeakVector.ANNOTATION
                        && "confidential".equals(f.termMatched())));
        assertTrue(report.findings().stream().anyMatch(f ->
                f.vector() == PdfRedactionLeakAuditor.LeakVector.ANNOTATION
                        && f.evidence().contains("Popup")));
    }

    @Test
    void thumbnailPresenceIsWarningAndStillNotClean() {
        var objects = baseOnePageObjects();
        objects.set(2, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] "
                + "/Contents 4 0 R /Thumb 5 0 R >>");
        objects.add(streamObject("/Type /XObject /Subtype /Image /Width 1 /Height 1 "
                + "/ColorSpace /DeviceGray /BitsPerComponent 8", new byte[]{0}));

        var report = PdfRedactionLeakAuditor.audit(buildPdf(objects, 1, null),
                List.of("confidential"));

        assertFalse(report.clean());
        assertFalse(report.hasHighSeverityLeaks());
        assertEquals(1, report.findings().size());
        var finding = report.findings().get(0);
        assertEquals(PdfRedactionLeakAuditor.LeakVector.THUMBNAIL_PRESENT, finding.vector());
        assertEquals(PdfRedactionLeakAuditor.Severity.WARNING, finding.severity());
    }

    @Test
    void detectsLeakInEarlierIncrementalRevision() {
        var objects = baseOnePageObjects();
        objects.set(0, "<< /Type /Catalog /Pages 2 0 R /Info 5 0 R >>");
        objects.add("<< /Title (Confidential Draft) >>");
        byte[] base = buildPdf(objects, 1, 5);

        var cleanBefore = PdfRedactionLeakAuditor.audit(base, List.of("Confidential"));
        assertTrue(cleanBefore.findings().stream().anyMatch(f ->
                f.vector() == PdfRedactionLeakAuditor.LeakVector.INFO_DICT));

        byte[] updated = appendIncremental(base,
                Map.of(5, "<< /Title (Public Summary) >>"), 1, 5, 6);
        var report = PdfRedactionLeakAuditor.audit(updated, List.of("Confidential"));

        assertFalse(report.clean());
        assertTrue(report.findings().stream().anyMatch(f ->
                f.vector() == PdfRedactionLeakAuditor.LeakVector.INCREMENTAL_HISTORY
                        && "Confidential".equals(f.termMatched())));
        assertTrue(report.findings().stream().noneMatch(f ->
                f.vector() == PdfRedactionLeakAuditor.LeakVector.INFO_DICT));
    }

    @Test
    void detectsFlateCompressedContentStreamLeak() {
        var objects = baseOnePageObjects();
        objects.set(3, streamObject("/Filter /FlateDecode",
                deflate("BT (Confidential Stream) Tj ET".getBytes(StandardCharsets.UTF_8))));

        var report = PdfRedactionLeakAuditor.audit(buildPdf(objects, 1, null),
                List.of("confidential stream"));

        assertTrue(report.findings().stream().anyMatch(f ->
                f.vector() == PdfRedactionLeakAuditor.LeakVector.CONTENT_STREAM
                        && "confidential stream".equals(f.termMatched())));
    }

    @Test
    void decodesAsciiHexContentStream() {
        var objects = baseOnePageObjects();
        String hex = "(Confidential Hex) Tj".chars()
                .collect(StringBuilder::new,
                        (sb, c) -> sb.append(String.format(Locale.ROOT, "%02X", c)),
                        StringBuilder::append).toString();
        objects.set(3, streamObject("/Filter /ASCIIHexDecode",
                (hex + ">").getBytes(StandardCharsets.US_ASCII)));

        var report = PdfRedactionLeakAuditor.audit(buildPdf(objects, 1, null),
                List.of("confidential hex"));

        assertTrue(report.findings().stream().anyMatch(f ->
                f.vector() == PdfRedactionLeakAuditor.LeakVector.CONTENT_STREAM
                        && "confidential hex".equals(f.termMatched())));
    }

    @Test
    void decodesAscii85ContentStream() {
        var objects = baseOnePageObjects();
        String encoded = "<~6<#'U6Z6jSBk1dmFD50\"+@.tE.3MT)+@T6~>";
        objects.set(3, streamObject("/Filter /ASCII85Decode",
                encoded.getBytes(StandardCharsets.US_ASCII)));

        var report = PdfRedactionLeakAuditor.audit(buildPdf(objects, 1, null),
                List.of("confidential a85"));

        assertTrue(report.findings().stream().anyMatch(f ->
                f.vector() == PdfRedactionLeakAuditor.LeakVector.CONTENT_STREAM
                        && "confidential a85".equals(f.termMatched())));
    }

    @Test
    void detectsRegexPatternInContentStream() {
        var objects = baseOnePageObjects();
        objects.set(3, contentObject("BT (SSN 123-45-6789) Tj ET"));
        Pattern ssn = Pattern.compile("\\b\\d{3}-\\d{2}-\\d{4}\\b");

        var report = PdfRedactionLeakAuditor.audit(buildPdf(objects, 1, null),
                List.of(), List.of(ssn));

        assertTrue(report.findings().stream().anyMatch(f ->
                f.vector() == PdfRedactionLeakAuditor.LeakVector.CONTENT_STREAM
                        && ssn.pattern().equals(f.termMatched())));
    }

    @Test
    void encryptedPdfReportsEncryptedUninspected() {
        var objects = baseOnePageObjects();
        objects.add("<< /Filter /Standard /V 1 /R 2 /O <00000000000000000000000000000000> "
                + "/U <00000000000000000000000000000000> /P -4 >>");
        byte[] pdf = buildPdf(objects, 1, null, "/Encrypt 5 0 R");
        var report = PdfRedactionLeakAuditor.audit(pdf, List.of("confidential"));

        assertFalse(report.clean());
        assertTrue(report.hasHighSeverityLeaks());
        assertTrue(report.uninspectedVectors().contains(
                PdfRedactionLeakAuditor.LeakVector.ENCRYPTED_UNINSPECTED));
        assertFalse(report.checkedVectors().contains(
                PdfRedactionLeakAuditor.LeakVector.ENCRYPTED_UNINSPECTED));
        assertTrue(report.findings().stream().anyMatch(f ->
                f.vector() == PdfRedactionLeakAuditor.LeakVector.ENCRYPTED_UNINSPECTED));
    }

    @Test
    void objectStreamPresenceReportsObjStmUninspected() {
        var objects = baseOnePageObjects();
        objects.add(streamObject("/Type /ObjStm /N 0 /First 0", new byte[0]));

        var report = PdfRedactionLeakAuditor.audit(buildPdf(objects, 1, null),
                List.of("confidential"));

        assertFalse(report.clean());
        assertTrue(report.uninspectedVectors().contains(
                PdfRedactionLeakAuditor.LeakVector.OBJSTM_UNINSPECTED));
        assertTrue(report.findings().stream().anyMatch(f ->
                f.vector() == PdfRedactionLeakAuditor.LeakVector.OBJSTM_UNINSPECTED));
    }

    @Test
    void evidenceIsSanitizedAndTruncatedTo120Characters() {
        var objects = baseOnePageObjects();
        objects.set(0, "<< /Type /Catalog /Pages 2 0 R /Info 5 0 R >>");
        String longTitle = "A".repeat(150) + "\nConfidential\r\n" + "B".repeat(150);
        objects.add("<< /Title (" + longTitle + ") >>");

        var report = PdfRedactionLeakAuditor.audit(buildPdf(objects, 1, 5),
                List.of("confidential"));

        assertFalse(report.findings().isEmpty());
        for (var finding : report.findings()) {
            assertTrue(finding.evidence().length() <= 120, finding.evidence());
            assertTrue(finding.termMatched().length() <= 120, finding.termMatched());
            assertTrue(finding.evidence().indexOf('\n') < 0);
            assertTrue(finding.evidence().indexOf('\r') < 0);
        }
    }

    @Test
    void fixtureInputLeaksEveryExpectedVector() throws IOException {
        byte[] input = readFixture("input.pdf");
        var report = PdfRedactionLeakAuditor.audit(input, FIXTURE_TERMS);
        Set<PdfRedactionLeakAuditor.LeakVector> vectors =
                EnumSet.noneOf(PdfRedactionLeakAuditor.LeakVector.class);
        for (var finding : report.findings()) {
            vectors.add(finding.vector());
        }

        assertFalse(report.clean());
        assertTrue(report.hasHighSeverityLeaks());
        assertTrue(report.uninspectedVectors().isEmpty());
        assertTrue(vectors.containsAll(EnumSet.of(
                PdfRedactionLeakAuditor.LeakVector.CONTENT_STREAM,
                PdfRedactionLeakAuditor.LeakVector.ACTUAL_TEXT,
                PdfRedactionLeakAuditor.LeakVector.LINK_URI,
                PdfRedactionLeakAuditor.LeakVector.ANNOTATION,
                PdfRedactionLeakAuditor.LeakVector.INFO_DICT,
                PdfRedactionLeakAuditor.LeakVector.XMP_METADATA,
                PdfRedactionLeakAuditor.LeakVector.OUTLINE_TITLE,
                PdfRedactionLeakAuditor.LeakVector.FORM_FIELD,
                PdfRedactionLeakAuditor.LeakVector.STRUCT_TREE)), vectors.toString());
        assertValidClassicXrefOffsets(input);
    }

    @Test
    void fixtureOutputIsClean() throws IOException {
        byte[] output = readFixture("output.pdf");
        var report = PdfRedactionLeakAuditor.audit(output, FIXTURE_TERMS);

        assertTrue(report.clean(), report.findings().toString());
        assertTrue(report.findings().isEmpty());
        assertFalse(report.hasHighSeverityLeaks());
        assertTrue(report.uninspectedVectors().isEmpty());
        assertValidClassicXrefOffsets(output);
    }

    private static List<String> baseOnePageObjects() {
        List<String> objects = new ArrayList<>();
        objects.add("<< /Type /Catalog /Pages 2 0 R >>");
        objects.add("<< /Type /Pages /Kids [3 0 R] /Count 1 >>");
        objects.add("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] "
                + "/Contents 4 0 R >>");
        objects.add(contentObject("BT (safe) Tj ET"));
        return objects;
    }

    private static String contentObject(String content) {
        return streamObject("", content.getBytes(StandardCharsets.UTF_8));
    }

    private static String streamObject(String dictEntries, byte[] data) {
        String dictStart = dictEntries == null || dictEntries.isEmpty()
                ? "<<" : "<< " + dictEntries;
        return dictStart + " /Length " + data.length + " >>\nstream\n"
                + new String(data, StandardCharsets.ISO_8859_1) + "\nendstream";
    }

    private static byte[] deflate(byte[] input) {
        Deflater deflater = new Deflater();
        try {
            deflater.setInput(input);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            while (!deflater.finished()) {
                int count = deflater.deflate(buffer);
                out.write(buffer, 0, count);
            }
            return out.toByteArray();
        } finally {
            deflater.end();
        }
    }

    private static byte[] buildPdf(List<String> objects, int root, Integer info) {
        return buildPdf(objects, root, info, "");
    }

    private static byte[] buildPdf(List<String> objects, int root, Integer info,
                                   String extraTrailer) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, "%PDF-1.7\n% synthetic test pdf\n");
        int[] offsets = new int[objects.size() + 1];
        for (int i = 0; i < objects.size(); i++) {
            offsets[i + 1] = out.size();
            write(out, (i + 1) + " 0 obj\n" + objects.get(i) + "\nendobj\n");
        }
        int xrefOffset = out.size();
        write(out, "xref\n0 " + (objects.size() + 1) + "\n");
        write(out, "0000000000 65535 f \n");
        for (int i = 1; i <= objects.size(); i++) {
            write(out, String.format(Locale.ROOT, "%010d 00000 n \n", offsets[i]));
        }
        write(out, "trailer\n<< /Size " + (objects.size() + 1)
                + " /Root " + root + " 0 R");
        if (info != null) {
            write(out, " /Info " + info + " 0 R");
        }
        if (extraTrailer != null && !extraTrailer.isEmpty()) {
            write(out, " " + extraTrailer);
        }
        write(out, " >>\nstartxref\n" + xrefOffset + "\n%%EOF\n");
        return out.toByteArray();
    }

    private static byte[] appendIncremental(byte[] base, Map<Integer, String> updates,
                                            int root, Integer info, int size) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(base);
        Map<Integer, Integer> offsets = new TreeMap<>();
        for (Map.Entry<Integer, String> update : updates.entrySet()) {
            offsets.put(update.getKey(), out.size());
            write(out, update.getKey() + " 0 obj\n" + update.getValue() + "\nendobj\n");
        }
        int xrefOffset = out.size();
        write(out, "xref\n");
        for (Map.Entry<Integer, Integer> offset : offsets.entrySet()) {
            write(out, offset.getKey() + " 1\n");
            write(out, String.format(Locale.ROOT, "%010d 00000 n \n", offset.getValue()));
        }
        write(out, "trailer\n<< /Size " + size + " /Root " + root + " 0 R");
        if (info != null) {
            write(out, " /Info " + info + " 0 R");
        }
        write(out, " /Prev " + lastStartXref(base) + " >>\nstartxref\n"
                + xrefOffset + "\n%%EOF\n");
        return out.toByteArray();
    }

    private static int lastStartXref(byte[] pdf) {
        String text = new String(pdf, StandardCharsets.ISO_8859_1);
        int index = text.lastIndexOf("startxref");
        assertTrue(index >= 0);
        int pos = index + "startxref".length();
        while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) {
            pos++;
        }
        int start = pos;
        while (pos < text.length() && Character.isDigit(text.charAt(pos))) {
            pos++;
        }
        return Integer.parseInt(text.substring(start, pos));
    }

    private static void write(ByteArrayOutputStream out, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.ISO_8859_1);
        out.write(bytes, 0, bytes.length);
    }

    private static byte[] readFixture(String name) throws IOException {
        String resource = "/synth/redaction-leak-auditor/" + name;
        try (InputStream in = PdfRedactionLeakAuditorTest.class.getResourceAsStream(resource)) {
            assertNotNull(in, resource);
            return in.readAllBytes();
        }
    }

    private static void assertValidClassicXrefOffsets(byte[] pdf) {
        String text = new String(pdf, StandardCharsets.ISO_8859_1);
        int startxrefIndex = text.lastIndexOf("startxref");
        assertTrue(startxrefIndex >= 0);
        int xrefOffset = lastStartXref(pdf);
        assertTrue(xrefOffset > 0 && xrefOffset + 4 <= pdf.length);
        assertEquals("xref", text.substring(xrefOffset, xrefOffset + 4));

        String[] lines = text.substring(xrefOffset).split("\n");
        assertTrue(lines[0].trim().equals("xref"));
        int lineIndex = 1;
        int objectCount = 0;
        while (lineIndex < lines.length) {
            String line = lines[lineIndex].trim();
            if (line.startsWith("trailer")) {
                break;
            }
            String[] header = line.split("\\s+");
            assertTrue(header.length == 2, line);
            int first = Integer.parseInt(header[0]);
            int count = Integer.parseInt(header[1]);
            lineIndex++;
            for (int i = 0; i < count; i++) {
                String[] entry = lines[lineIndex++].trim().split("\\s+");
                assertEquals(3, entry.length, lines[lineIndex - 1]);
                int offset = Integer.parseInt(entry[0]);
                String flag = entry[2];
                if ("n".equals(flag) && (first + i) > 0) {
                    assertTrue(offset > 0 && offset < pdf.length);
                    String headerText = text.substring(offset,
                            Math.min(pdf.length, offset + 24));
                    assertTrue(headerText.contains(" 0 obj"), headerText);
                    objectCount++;
                }
            }
        }
        assertTrue(objectCount > 0);
    }
}
