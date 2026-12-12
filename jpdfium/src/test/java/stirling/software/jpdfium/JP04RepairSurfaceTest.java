package stirling.software.jpdfium;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.doc.PdfRepair;
import stirling.software.jpdfium.doc.PdfSecurity;
import stirling.software.jpdfium.doc.RepairResult;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.exception.PdfCorruptException;
import stirling.software.jpdfium.exception.RedactedSaveException;
import stirling.software.jpdfium.model.FlattenMode;
import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.text.PdfTextExtractor;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JP04 repair-surface probes (port-clone HEAD af02f44e2 baseline):
 * (1) PdfRepair qpdf routes (byte / file / QDF) must all see fake-header-poisoned
 *     files de-poisoned before qpdf reconstructs the xref;
 * (2) trailer-truncated encrypted files must keep the password path
 *     (correct password recovers, no/wrong password fail typed, never garble);
 * (3) incremental save after in-place removal must refuse, and full saves of
 *     (synth) signed documents must not silently rewrite sealed bytes;
 * (4) salvage rebuild must not allocate xref entries proportional to a fake
 *     huge object number, must not let trailer-number overflow escape, and
 *     must not register fake headers after a look-alike endstream in a stream.
 */
class JP04RepairSurfaceTest {

    @TempDir Path dir;

    // ------------------------------------------------------------------ synth helpers

    private static final String POISON_STREAM =
            "BT /F1 12 Tf 72 720 Td (probe page) Tj ET\n"
            + "% fake headers inside stream data:\n"
            + "99 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 1 1] >>\nendobj\n"
            + "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 1 1] >>\nendobj\n"
            + "7 99999 obj\n<< /Fake true >>\nendobj\n"
            + "999999999 0 obj\n<< /Fake true >>\nendobj\n";

    /** Minimal PDF whose content stream embeds fake 1x1 page headers; xref entries zeroed. */
    private static byte[] poisonedPdf() {
        List<String> objs = new ArrayList<>();
        objs.add("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        objs.add("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");
        objs.add("3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R "
                + "/Resources << /Font << /F1 5 0 R >> >> >>\nendobj\n");
        objs.add("4 0 obj\n<< /Length " + POISON_STREAM.getBytes(StandardCharsets.ISO_8859_1).length
                + " >>\nstream\n" + POISON_STREAM + "\nendstream\nendobj\n");
        objs.add("5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n");
        StringBuilder body = new StringBuilder("%PDF-1.4\n");
        long[] offsets = new long[objs.size() + 1];
        for (int i = 0; i < objs.size(); i++) {
            offsets[i + 1] = body.length();
            body.append(objs.get(i));
        }
        body.append("xref\n0 6\n0000000000 65535 f \n");
        for (int i = 1; i <= 5; i++) {
            body.append("0000000000 00000 f \n"); // zeroed: forces xref reconstruction
        }
        body.append("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n0\n%%EOF\n");
        return body.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    private static void assertProbePage(byte[] repaired, String route) throws Exception {
        assertNotNull(repaired, route + ": repaired bytes must exist");
        try (PDDocument doc = Loader.loadPDF(repaired)) {
            assertEquals(1, doc.getNumberOfPages(), route);
            assertEquals(612.0, doc.getPage(0).getMediaBox().getWidth(), 0.01,
                    route + ": fake in-stream page object must not shadow the real page");
            assertEquals(792.0, doc.getPage(0).getMediaBox().getHeight(), 0.01, route);
            String text = new PDFTextStripper().getText(doc);
            assertTrue(text.contains("probe page"), route + ": content must survive, got: " + text.strip());
        }
    }

    private static String streamObj(String extra, String body) {
        return "<< /Length " + body.getBytes(StandardCharsets.ISO_8859_1).length + " " + extra
                + " >>\nstream\n" + body + "\nendstream";
    }

    private static byte[] buildObjs(List<String> objs, String trailerExtra) {
        StringBuilder sb = new StringBuilder("%PDF-1.4\n%\u00e2\u00e3\u00cf\u00d3\n");
        int[] offsets = new int[objs.size() + 1];
        for (int i = 0; i < objs.size(); i++) {
            offsets[i + 1] = sb.length();
            sb.append(i + 1).append(" 0 obj\n").append(objs.get(i)).append("\nendobj\n");
        }
        int xrefStart = sb.length();
        sb.append("xref\n0 ").append(objs.size() + 1).append('\n');
        sb.append("0000000000 65535 f \n");
        for (int i = 1; i <= objs.size(); i++) {
            sb.append(String.format("%010d 00000 n \n", offsets[i]));
        }
        sb.append("trailer\n<< /Size ").append(objs.size() + 1)
                .append(" /Root 1 0 R ").append(trailerExtra)
                .append(" >>\nstartxref\n").append(xrefStart).append("\n%%EOF\n");
        return sb.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    /** Rich PDF: text page + widget + FreeText annot (removal surface for incremental guard). */
    private static byte[] richPdf() {
        List<String> objs = new ArrayList<>();
        objs.add("<< /Type /Catalog /Pages 2 0 R /AcroForm 8 0 R >>");
        objs.add("<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 612 792] >>");
        objs.add("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources 4 0 R "
                + "/Contents 5 0 R /Annots [12 0 R 14 0 R] >>");
        objs.add("<< /Font << /F1 6 0 R >> /ProcSet [/PDF /Text] >>");
        objs.add(streamObj("", "BT /F1 24 Tf 72 700 Td (ORIGINAL-PAGE) Tj ET\n"));
        objs.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>");
        objs.add("<< /Title (BaseTitle) /Author (Ann A) >>");
        objs.add("<< /Fields [12 0 R] /DA (/F1 12 Tf 0 g) /DR << /Font << /F1 6 0 R >> >> >>");
        objs.add("<< /Unused 0 >>");
        objs.add("<< /Unused 0 >>");
        objs.add("<< /Unused 0 >>");
        objs.add("<< /Type /Annot /Subtype /Widget /FT /Tx /T (FieldOne) /V (FIELDVAL-XYZ) "
                + "/Rect [72 600 320 632] /F 4 /DA (/F1 12 Tf 0 g) /AP << /N 13 0 R >> /P 3 0 R >>");
        objs.add(streamObj("/Type /XObject /Subtype /Form /BBox [0 0 248 32] /Matrix [1 0 0 1 0 0]",
                "BT /F1 12 Tf 4 4 Td (FIELDVAL-XYZ) Tj ET\n"));
        objs.add("<< /Type /Annot /Subtype /FreeText /Rect [72 480 420 540] "
                + "/Contents (DELETEME-FREETEXT-XYZ) /DA (/F1 12 Tf 0 g) /AP << /N 15 0 R >> /F 4 >>");
        objs.add(streamObj("/Type /XObject /Subtype /Form /BBox [0 0 348 60] /Matrix [1 0 0 1 0 0]",
                "BT /F1 12 Tf 4 20 Td (DELETEME-FREETEXT-XYZ) Tj ET\n"));
        return buildObjs(objs, "/Info 7 0 R");
    }

    /** Synth signed-ish PDF: sig field + /ByteRange dict + /Perms, fake CMS contents. */
    private static byte[] signedishPdf() {
        String contents = "<" + "00".repeat(64) + ">";
        List<String> objs = new ArrayList<>();
        objs.add("<< /Type /Catalog /Pages 2 0 R /AcroForm 8 0 R /Perms << /DocMDP 10 0 R >> >>");
        objs.add("<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 612 792] >>");
        objs.add("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources 4 0 R "
                + "/Contents 5 0 R /Annots [9 0 R] >>");
        objs.add("<< /Font << /F1 6 0 R >> /ProcSet [/PDF /Text] >>");
        objs.add(streamObj("", "BT /F1 24 Tf 72 700 Td (SIGNED-PAGE) Tj ET\n"));
        objs.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>");
        objs.add("<< /Title (SignedTitle) >>");
        objs.add("<< /Fields [9 0 R] /SigFlags 3 >>");
        objs.add("<< /Type /Annot /Subtype /Widget /FT /Sig /T (SigField) /V 10 0 R "
                + "/Rect [72 600 220 632] /F 4 /P 3 0 R >>");
        objs.add("<< /Type /Sig /Filter /Adobe.PPKLite /SubFilter /adbe.pkcs7.detached "
                + "/ByteRange [0 100000 100100 100] /Contents " + contents + " >>");
        // Real signed files carry a stable /ID pair; PDFium preserves the
        // first element across saves, which the verbatim-save comparison
        // relies on (an /ID-less synth re-randomizes it and fail-closes).
        return buildObjs(objs,
                "/Info 7 0 R /ID [<0123456789ABCDEF0123456789ABCDEF>"
                        + "<0123456789ABCDEF0123456789ABCDEF>]");
    }

    /** Minimal hello PDF (same shape as PdfSalvageOpenTest) for direct PdfSalvage probes. */
    private static byte[] helloPdf() {
        String content = "BT /F1 24 Tf 100 700 Td (Hello PDF-world!) Tj ET\n";
        List<String> objs = new ArrayList<>();
        objs.add("<< /Type /Catalog /Pages 2 0 R >>");
        objs.add("<< /Type /Pages /Kids [3 0 R] /Count 1 >>");
        objs.add("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
                + "/Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>");
        objs.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>");
        objs.add(streamObj("", content));
        return buildObjs(objs, "");
    }

    private static byte[] trailerTruncatedEncryptedHelloPdf() {
        Assumptions.assumeTrue(PdfSecurity.isSupported() && NativeRuntime.isFull(),
                "encrypted synth needs the full native bridge");
        NativeLoader.ensureLoaded();
        byte[] encrypted = PdfSecurity.encryptBytes(
                helloPdf(), "userPass", "ownerPass", PdfSecurity.PERM_ALL);
        assertNotNull(encrypted, "encryption must produce bytes");
        String text = new String(encrypted, StandardCharsets.ISO_8859_1);
        assertTrue(text.lastIndexOf("/Encrypt") > 0, "encrypted synth must name an Encrypt dict");
        int cut = text.lastIndexOf("\nxref\n");
        if (cut < 0) {
            int xrefStream = text.lastIndexOf("/XRef");
            assertTrue(xrefStream > 0, "encrypted synth must have an xref section");
            int objectHeader = text.lastIndexOf(" obj", xrefStream);
            cut = text.lastIndexOf('\n', objectHeader) + 1;
        } else {
            cut = cut + 1;
        }
        assertTrue(cut > 0 && cut < encrypted.length, "truncate before the xref section");
        return Arrays.copyOf(encrypted, cut);
    }

    // ------------------------------------------------------------------ (1) qpdf routes

    @Test
    void byteRouteRepairDefeatsFakeHeadersInStream() throws Exception {
        RepairResult result = PdfRepair.builder()
                .input(poisonedPdf()).normalizeXref(true).fixStartxref(true).build().execute();
        assertTrue(result.isUsable(), "byte route must repair: " + result.status());
        assertProbePage(result.repairedPdf(), "byte route");
    }

    @Test
    void fileRouteRepairDefeatsFakeHeadersInStream() throws Exception {
        Path in = dir.resolve("poisoned-in.pdf");
        Path out = dir.resolve("poisoned-out.pdf");
        Files.write(in, poisonedPdf());
        RepairResult.Status status = PdfRepair.repairFile(in, out, 0x2 | 0x4);
        assertTrue(status == RepairResult.Status.CLEAN || status == RepairResult.Status.FIXED
                || status == RepairResult.Status.PARTIAL,
                "file route must report usable, got " + status);
        assertProbePage(Files.readAllBytes(out), "file route");
    }

    @Test
    void qdfRouteDefeatsFakeHeadersInStream() throws Exception {
        RepairResult result = PdfRepair.repairQdf(poisonedPdf());
        assertTrue(result.isUsable(), "QDF route must repair: " + result.status());
        assertProbePage(result.repairedPdf(), "QDF route");
    }

    // ------------------------------------------------------------------ (2) encrypted truncated

    @Test
    void trailerTruncatedEncryptedOpensWithCorrectPassword() {
        byte[] data = trailerTruncatedEncryptedHelloPdf();
        try (PdfDocument doc = PdfDocument.open(data, "userPass")) {
            assertEquals(1, doc.pageCount());
            String text = PdfTextExtractor.extractPage(doc, 0).plainText();
            assertTrue(text.contains("Hello PDF-world!"), text);
        }
    }

    @Test
    void trailerTruncatedEncryptedWithoutPasswordFailsTypedNotGarble() {
        byte[] data = trailerTruncatedEncryptedHelloPdf();
        assertThrows(PdfCorruptException.class, () -> PdfDocument.open(data),
                "no-password must fail typed (original corrupt, password failure suppressed), not open garbled");
    }

    @Test
    void trailerTruncatedEncryptedWithWrongPasswordFailsTypedNotGarble() {
        byte[] data = trailerTruncatedEncryptedHelloPdf();
        assertThrows(PdfCorruptException.class, () -> PdfDocument.open(data, "wrongPass"),
                "wrong-password must fail typed, not open garbled");
    }

    /**
     * V&lt;=4 probe: truncation loses /ID with the trailer, and R&lt;=4 key
     * derivation consumes the first /ID entry, so even the correct password
     * must fail closed (typed) rather than open garbled. The qpdf-backed
     * encrypt helper only emits R5/R6 (V5), so this synth is built with
     * PDFBox (128-bit AESV2, R4). Skips unless the synth produced V&lt;=4.
     */
    @Test
    void trailerTruncatedV4EncryptedFailsClosedWithoutId() throws Exception {
        Assumptions.assumeTrue(NativeRuntime.isFull(),
                "encrypted synth needs the full native bridge");
        NativeLoader.ensureLoaded();
        byte[] encrypted;
        try (PDDocument doc = new PDDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            org.apache.pdfbox.pdmodel.PDPage page =
                    new org.apache.pdfbox.pdmodel.PDPage(org.apache.pdfbox.pdmodel.common.PDRectangle.LETTER);
            doc.addPage(page);
            try (org.apache.pdfbox.pdmodel.PDPageContentStream cs =
                    new org.apache.pdfbox.pdmodel.PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(
                        org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), 24);
                cs.newLineAtOffset(100, 700);
                cs.showText("Hello PDF-world!");
                cs.endText();
            }
            var policy = new org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy(
                    "ownerPass", "userPass",
                    org.apache.pdfbox.pdmodel.encryption.AccessPermission.getOwnerAccessPermission());
            policy.setEncryptionKeyLength(128);
            policy.setPreferAES(true);
            doc.protect(policy);
            doc.save(out);
            encrypted = out.toByteArray();
        }
        assertNotNull(encrypted, "128-bit encryption must produce bytes");
        String text = new String(encrypted, StandardCharsets.ISO_8859_1);
        java.util.regex.Matcher v = java.util.regex.Pattern.compile("/V\\s+(\\d+)").matcher(text);
        assertTrue(v.find(), "encrypted synth must carry /V in its Encrypt dictionary");
        int version = Integer.parseInt(v.group(1));
        Assumptions.assumeTrue(version <= 4, "PDFBox synth produced /V " + version + ", not V<=4");
        // Control: the intact V<=4 synth opens with the correct password, so
        // the truncated failures below are attributable to /ID loss alone.
        try (PdfDocument intact = PdfDocument.open(encrypted, "userPass")) {
            assertTrue(PdfTextExtractor.extractPage(intact, 0).plainText().contains("Hello PDF-world!"),
                    "intact V<=4 control must open with the correct password");
        }
        int cut = text.lastIndexOf("\nxref\n");
        if (cut < 0) {
            int xrefStream = text.lastIndexOf("/XRef");
            int objectHeader = text.lastIndexOf(" obj", xrefStream);
            cut = text.lastIndexOf('\n', objectHeader) + 1;
        } else {
            cut = cut + 1;
        }
        byte[] truncated = Arrays.copyOf(encrypted, cut);
        assertThrows(PdfCorruptException.class, () -> PdfDocument.open(truncated, "userPass"),
                "V" + version + " truncated (no /ID): correct password must fail closed, not garble");
        assertThrows(PdfCorruptException.class, () -> PdfDocument.open(truncated),
                "V" + version + " truncated (no /ID): no password must fail closed, not garble");
    }

    @Test
    void repairRouteOnTrailerTruncatedEncryptedDoesNotProduceUsableGarbled() {
        byte[] data = trailerTruncatedEncryptedHelloPdf();
        RepairResult result = PdfRepair.builder()
                .input(data).normalizeXref(true).fixStartxref(true).build().execute();
        assertFalse(result.isUsable(),
                "PdfRepair has no password input: truncated encrypted input must fail, "
                        + "not return usable bytes over still-encrypted strings, status=" + result.status());
    }

    // ------------------------------------------------------------------ (3) incremental + signed

    @Test
    void flattenThenIncrementalSaveIsRefused() throws Exception {
        try (PdfDocument doc = PdfDocument.open(richPdf())) {
            doc.flatten(FlattenMode.ANNOTATIONS);
            assertThrows(RedactedSaveException.class, doc::saveBytesIncremental,
                    "incremental save would retain flattened (removed) content in the prefix");
            byte[] full = doc.saveBytes();
            try (PdfDocument reopened = PdfDocument.open(full); PdfPage page = reopened.page(0)) {
                assertEquals(0, page.annotations().size(), "full save must drop flattened annots");
            }
        }
    }

    @Test
    void metadataEditStillAllowsIncrementalSave() throws Exception {
        try (PdfDocument doc = PdfDocument.open(richPdf())) {
            doc.setMetadata("Title", "EDITED-TITLE-JP04");
            byte[] incr = assertDoesNotThrow(doc::saveBytesIncremental);
            try (PdfDocument reopened = PdfDocument.open(incr)) {
                assertEquals("EDITED-TITLE-JP04", reopened.metadata("Title").orElse("?"));
            }
        }
    }

    @Test
    void uneditedSignedFullSaveReturnsOpenBytesVerbatim() {
        byte[] signed = signedishPdf();
        try (PdfDocument doc = PdfDocument.open(signed)) {
            // Spot-check only: no real CMS here; byte identity proves no rewrite occurred.
            assertArrayEquals(signed, doc.saveBytes(),
                    "unedited signed document must be returned byte-for-byte, not reserialized");
        }
    }

    @Test
    void editedSignedFullSaveIsRefused() {
        try (PdfDocument doc = PdfDocument.open(signedishPdf())) {
            doc.setMetadata("Title", "TAMPERED-AFTER-SIGNING");
            JPDFiumException e = assertThrows(JPDFiumException.class, doc::saveBytes,
                    "edited signed document must not be silently reserialized (signature invalidation)");
            assertTrue(e.getMessage().contains("signature"), e.getMessage());
        }
    }

    @Test
    void signedIncrementalSaveIsAllowed() {
        byte[] signed = signedishPdf();
        try (PdfDocument doc = PdfDocument.open(signed)) {
            doc.setMetadata("Title", "INCREMENTAL-AFTER-SIGN");
            byte[] incr = assertDoesNotThrow(doc::saveBytesIncremental);
            assertTrue(incr.length >= signed.length, "incremental output must retain the sealed prefix");
            assertArrayEquals(
                    Arrays.copyOf(signed, signed.length),
                    Arrays.copyOf(incr, signed.length),
                    "incremental output must start with the exact open-time bytes");
        }
    }

    @Test
    void repairRoutesRefuseSignedInputInsteadOfRewritingIt() throws Exception {
        byte[] signed = signedishPdf();

        RepairResult viaBuilder = PdfRepair.builder()
                .input(signed).normalizeXref(true).fixStartxref(true).build().execute();
        assertFalse(viaBuilder.isUsable(),
                "PdfRepair.execute must refuse signed input, status=" + viaBuilder.status());

        RepairResult viaQdf = PdfRepair.repairQdf(signed);
        assertFalse(viaQdf.isUsable(),
                "PdfRepair.repairQdf must refuse signed input (FAILED result, not a throw), status="
                        + viaQdf.status());

        Path in = dir.resolve("signed-in.pdf");
        Path out = dir.resolve("signed-out.pdf");
        Files.write(in, signed);
        RepairResult.Status viaFile = PdfRepair.repairFile(in, out, 0x2 | 0x4);
        assertEquals(RepairResult.Status.FAILED, viaFile, "repairFile must refuse signed input");
        assertFalse(Files.exists(out), "repairFile refusal must not create an output file");
    }

    // ------------------------------------------------------------------ (4) salvage bombs / escapes

    @Test
    void salvageRebuildDoesNotAllocateXrefProportionalToFakeHugeObjectNumber() throws Exception {
        byte[] hello = helloPdf();
        String mangled = new String(hello, StandardCharsets.ISO_8859_1)
                .replace("\ntrailer\n", "\ntrailex\n");
        byte[] data = (mangled
                + "\n1000000 0 obj\n<< /Fake true >>\nendobj\n")
                .getBytes(StandardCharsets.ISO_8859_1);
        byte[] rebuilt = PdfSalvage.rebuild(data);
        assertNotNull(rebuilt, "rebuild with a fake huge object number must still recover the catalog");
        assertTrue(rebuilt.length < data.length + 200_000,
                "rebuilt xref must be subsection-based, not O(maxObjectNumber): rebuilt="
                        + rebuilt.length + " input=" + data.length);
        // And the rebuilt bytes must actually open with the real page.
        Path f = dir.resolve("huge-fake.pdf");
        Files.write(f, rebuilt);
        try (PdfDocument doc = PdfDocument.open(f)) {
            assertEquals(1, doc.pageCount());
            assertTrue(PdfTextExtractor.extractPage(doc, 0).plainText().contains("Hello PDF-world!"));
        }
    }

    @Test
    void salvageRebuildIgnoresFakeHeaderAfterLookAlikeEndstream() throws Exception {
        // Content stream embeds "endstream" + a fake page header before the real end.
        String body = "BT /F1 24 Tf 100 700 Td (Hello PDF-world!) Tj ET\n"
                + "endstream\n3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 1 1] >>\nendobj\n";
        List<String> objs = new ArrayList<>();
        objs.add("<< /Type /Catalog /Pages 2 0 R >>");
        objs.add("<< /Type /Pages /Kids [3 0 R] /Count 1 >>");
        objs.add("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
                + "/Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>");
        objs.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>");
        objs.add(streamObj("", body));
        byte[] pdf = buildObjs(objs, "");
        String mangled = new String(pdf, StandardCharsets.ISO_8859_1)
                .replace("\ntrailer\n", "\ntrailex\n");
        byte[] rebuilt = PdfSalvage.rebuild(mangled.getBytes(StandardCharsets.ISO_8859_1));
        assertNotNull(rebuilt);
        Path f = dir.resolve("lookalike-endstream.pdf");
        Files.write(f, rebuilt);
        try (PdfDocument doc = PdfDocument.open(f)) {
            assertEquals(1, doc.pageCount());
            assertEquals(612.0, doc.page(0).size().width(), 0.01,
                    "fake page after look-alike endstream must not shadow the real page");
            assertTrue(PdfTextExtractor.extractPage(doc, 0).plainText().contains("Hello PDF-world!"));
        }
    }

    @Test
    void salvageRebuildDoesNotLetOverflowingTrailerReferenceEscape() throws Exception {
        String text = new String(helloPdf(), StandardCharsets.ISO_8859_1)
                .replace("/Root 1 0 R", "/Root 1 0 R /Info 999999999999999999999 0 R")
                .replace("\ntrailer\n", "\ntrailex\n");
        Path f = dir.resolve("overflow-trailer.pdf");
        Files.write(f, text.getBytes(StandardCharsets.ISO_8859_1));
        try (PdfDocument doc = PdfDocument.open(f)) {
            assertEquals(1, doc.pageCount());
            assertTrue(PdfTextExtractor.extractPage(doc, 0).plainText().contains("Hello PDF-world!"));
        }
    }

    @Test
    void salvageRebuildRefusesOversizeInput() {
        // > MAX_SALVAGE_BYTES must refuse before any whole-document String/xref work.
        byte[] oversize = new byte[(int) (PdfSalvage.MAX_SALVAGE_BYTES + 1)];
        // Plant a catalog header at the start so a non-guarding rebuild would proceed.
        byte[] hello = helloPdf();
        System.arraycopy(hello, 0, oversize, 0, hello.length);
        org.junit.jupiter.api.Assertions.assertNull(PdfSalvage.rebuild(oversize),
                "rebuild must refuse inputs above MAX_SALVAGE_BYTES on every route");
    }
}
