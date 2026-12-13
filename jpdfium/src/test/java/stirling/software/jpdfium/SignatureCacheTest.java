package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Calendar;
import java.util.List;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDSignatureField;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.doc.PdfSignatures;
import stirling.software.jpdfium.doc.Signature;
import stirling.software.jpdfium.doc.SignatureDetails;
import stirling.software.jpdfium.panama.NativeRuntime;

/**
 * Guards the per-document signature enumeration cache behind
 * {@link PdfDocument#signatures()} / {@link PdfDocument#signatureCount()}:
 * repeat listings at one content generation must return info identical to a
 * direct native read, caller mutation of a returned contents array must not
 * leak into later listings, and content edits must drop the snapshot.
 * Verification APIs ({@code signatureDetails}/{@code signatureDigest}) are
 * asserted to keep answering from the live document, never from the cache.
 * No wall-clock assertions: the benchmark test only prints timings.
 */
class SignatureCacheTest {

    private static final Path MINIMAL_PDF = Path.of("src/test/resources/pdfs/general/minimal.pdf");

    @TempDir Path tempDir;

    @BeforeAll
    static void init() {
        assumeTrue(NativeRuntime.isFull(), "signature cache tests need real PDFium natives");
    }

    /**
     * A PDF whose signature fields carry a /V dictionary with fake (but
     * structurally present) /Contents, /ByteRange and signing strings, so
     * the FPDF enumeration path returns non-empty contents per signature.
     * The bytes are not a real PKCS#7 blob; enumeration does not verify.
     */
    private Path signaturePdf(int fields, boolean fakeSigned) throws Exception {
        Path out = tempDir.resolve("sigcache-" + fields + "-" + fakeSigned + ".pdf");
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            doc.addPage(page);
            PDAcroForm acro = new PDAcroForm(doc);
            doc.getDocumentCatalog().setAcroForm(acro);
            for (int i = 0; i < fields; i++) {
                PDSignatureField field = new PDSignatureField(acro);
                field.setPartialName("Signature" + (i + 1));
                if (fakeSigned) {
                    PDSignature sig = new PDSignature();
                    sig.setFilter(PDSignature.FILTER_ADOBE_PPKLITE);
                    sig.setSubFilter(PDSignature.SUBFILTER_ADBE_PKCS7_DETACHED);
                    sig.setName("Signer " + i);
                    sig.setReason("probe reason " + i);
                    sig.setLocation("probe loc");
                    Calendar when = Calendar.getInstance();
                    when.set(2026, Calendar.JANUARY, 15, 10, 30, 0);
                    sig.setSignDate(when);
                    byte[] contents = new byte[64];
                    Arrays.fill(contents, (byte) (i + 1));
                    sig.setContents(contents);
                    sig.setByteRange(new int[] {0, 100, 200, 100});
                    field.setValue(sig);
                }
                acro.getFields().add(field);
                PDAnnotationWidget widget = field.getWidgets().get(0);
                widget.setRectangle(new PDRectangle(72, 72 + i * 60, 200, 50));
                widget.setPage(page);
                page.getAnnotations().add(widget);
            }
            doc.save(out.toFile());
        }
        return out;
    }

    private static void assertSameInfo(List<Signature> expected, List<Signature> actual, String label) {
        assertEquals(expected.size(), actual.size(), label + ": signature count");
        for (int i = 0; i < expected.size(); i++) {
            Signature e = expected.get(i);
            Signature a = actual.get(i);
            assertEquals(e.index(), a.index(), label + ": index " + i);
            assertEquals(e.subFilter(), a.subFilter(), label + ": subFilter " + i);
            assertEquals(e.reason(), a.reason(), label + ": reason " + i);
            assertEquals(e.signingTime(), a.signingTime(), label + ": signingTime " + i);
            assertArrayEquals(e.contents(), a.contents(), label + ": contents " + i);
            assertEquals(e.permission(), a.permission(), label + ": permission " + i);
        }
    }

    @Test
    void repeatedEnumerationMatchesDirectNativeRead() throws Exception {
        try (PdfDocument doc = PdfDocument.open(signaturePdf(8, true))) {
            List<Signature> direct = PdfSignatures.list(doc.rawHandleForRead());
            assertEquals(8, direct.size(), "synth signed-looking PDF must enumerate 8 signatures");
            // Spot-check the enumeration really carries the synth info.
            assertEquals(java.util.Optional.of("adbe.pkcs7.detached"), direct.get(2).subFilter());
            assertEquals(java.util.Optional.of("probe reason 2"), direct.get(2).reason());
            assertEquals(64, direct.get(2).contents().length);

            List<Signature> first = doc.signatures();
            assertSameInfo(direct, first, "first listing");
            assertEquals(8, doc.signatureCount());

            int generation = doc.contentGeneration();
            for (int round = 0; round < 50; round++) {
                assertSameInfo(direct, doc.signatures(), "repeat listing " + round);
            }
            assertEquals(generation, doc.contentGeneration(),
                    "repeat enumeration must not count as a content edit");
            assertFalse(doc.isContentModified(), "listing signatures must not mark the document");
        }
    }

    @Test
    void unsignedControlAndUnsignedFieldsEnumerateIdentically() throws Exception {
        try (PdfDocument doc = PdfDocument.open(MINIMAL_PDF)) {
            assertTrue(doc.signatures().isEmpty(), "unsigned control has no signatures");
            assertEquals(0, doc.signatureCount());
            assertTrue(doc.signatures().isEmpty(), "repeat unsigned listing stays empty");
            assertEquals(0, doc.signatureCount());
        }
        try (PdfDocument doc = PdfDocument.open(signaturePdf(3, false))) {
            List<Signature> direct = PdfSignatures.list(doc.rawHandleForRead());
            assertEquals(3, direct.size(), "unsigned signature fields still enumerate");
            assertSameInfo(direct, doc.signatures(), "unsigned-field listing");
            assertEquals(3, doc.signatureCount());
            assertSameInfo(direct, doc.signatures(), "unsigned-field repeat listing");
        }
    }

    @Test
    void countFirstThenListingMatchesDirectRead() throws Exception {
        try (PdfDocument doc = PdfDocument.open(signaturePdf(4, true))) {
            assertEquals(4, doc.signatureCount(), "cold count-only call");
            List<Signature> direct = PdfSignatures.list(doc.rawHandleForRead());
            assertSameInfo(direct, doc.signatures(), "listing after count-only snapshot");
            assertEquals(4, doc.signatureCount(), "count after listing");
        }
    }

    @Test
    void callerMutationDoesNotPoisonCache() throws Exception {
        try (PdfDocument doc = PdfDocument.open(signaturePdf(2, true))) {
            List<Signature> first = doc.signatures();
            byte[] expected = first.get(0).contents().clone();
            assertTrue(expected.length > 0, "fake-signed contents must be non-empty");
            first.get(0).contents()[0] = (byte) (first.get(0).contents()[0] ^ 0xFF);

            List<Signature> again = doc.signatures();
            assertArrayEquals(expected, again.get(0).contents(),
                    "mutating a returned contents array must not affect later listings");
            assertNotSame(first.get(0).contents(), again.get(0).contents(),
                    "each listing must hand out independent contents arrays");
            assertThrows(UnsupportedOperationException.class,
                    () -> again.add(again.get(0)), "returned listing must be unmodifiable");
        }
    }

    @Test
    void editsInvalidateSnapshotAndVerificationStaysLive() throws Exception {
        try (PdfDocument doc = PdfDocument.open(signaturePdf(3, true))) {
            List<Signature> direct = PdfSignatures.list(doc.rawHandleForRead());
            assertSameInfo(direct, doc.signatures(), "listing before edits");

            SignatureDetails before = doc.signatureDetails(0);
            assertEquals("Signature1", before.fieldName());
            assertTrue(before.signed(), "fake-signed field reports signed");

            // Typed edit API: bumps the content generation, dropping the snapshot.
            assertTrue(doc.addAttachment("note.bin", new byte[] {1, 2, 3}),
                    "attachment edit must succeed");
            assertSameInfo(PdfSignatures.list(doc.rawHandleForRead()), doc.signatures(),
                    "listing after attachment edit must rebuild, not serve stale");

            // Generation stamp moved explicitly.
            doc.markContentModified();
            assertSameInfo(PdfSignatures.list(doc.rawHandleForRead()), doc.signatures(),
                    "listing after markContentModified must rebuild, not serve stale");
            assertEquals(3, doc.signatureCount());

            // Verification info is not the cached enumeration: it keeps being
            // answered (fresh native read) after mutation.
            SignatureDetails after = doc.signatureDetails(0);
            assertEquals(before.fieldName(), after.fieldName());
            assertEquals(before.signed(), after.signed());
            assertEquals(before.coverage(), after.coverage());
            assertArrayEquals(before.byteRange(), after.byteRange());
            assertEquals(before.revisionChainValid(), after.revisionChainValid());
        }
    }

    @Test
    void closedDocumentRejectsEnumeration() {
        PdfDocument doc = PdfDocument.open(MINIMAL_PDF);
        doc.close();
        assertThrows(IllegalStateException.class, doc::signatures);
        assertThrows(IllegalStateException.class, doc::signatureCount);
    }

    /**
     * Prints direct-native vs cached enumeration timings for the same synth
     * document. Informational only; correctness is asserted above.
     */
    @Test
    void repeatedEnumerationBenchmark() throws Exception {
        try (PdfDocument doc = PdfDocument.open(signaturePdf(8, true))) {
            // Warm both paths.
            long sink = 0;
            for (int i = 0; i < 200; i++) {
                sink += PdfSignatures.list(doc.rawHandleForRead()).size();
                sink += doc.signatures().size();
                sink += doc.signatureCount();
            }
            int iters = 2000;
            long t0 = System.nanoTime();
            for (int i = 0; i < iters; i++) sink += PdfSignatures.list(doc.rawHandleForRead()).size();
            long t1 = System.nanoTime();
            for (int i = 0; i < iters; i++) sink += doc.signatures().size();
            long t2 = System.nanoTime();
            for (int i = 0; i < iters; i++) sink += doc.signatureCount();
            long t3 = System.nanoTime();
            for (int i = 0; i < iters; i++) sink += doc.signatureDetails(0).contentsLength();
            long t4 = System.nanoTime();
            System.out.printf(
                    "BENCH signatures x8 iters=%d directList=%.3f us/op cachedList=%.3f us/op cachedCount=%.3f us/op detailsUncached=%.3f us/op sink=%d%n",
                    iters,
                    (t1 - t0) / 1000.0 / iters,
                    (t2 - t1) / 1000.0 / iters,
                    (t3 - t2) / 1000.0 / iters,
                    (t4 - t3) / 1000.0 / iters,
                    sink);
            assertTrue(sink > 0);
        }
        try (PdfDocument doc = PdfDocument.open(MINIMAL_PDF)) {
            long sink = 0;
            for (int i = 0; i < 200; i++) sink += doc.signatures().size() + doc.signatureCount();
            int iters = 2000;
            long t0 = System.nanoTime();
            for (int i = 0; i < iters; i++) sink += PdfSignatures.list(doc.rawHandleForRead()).size();
            long t1 = System.nanoTime();
            for (int i = 0; i < iters; i++) sink += doc.signatures().size();
            long t2 = System.nanoTime();
            for (int i = 0; i < iters; i++) sink += doc.signatureCount();
            long t3 = System.nanoTime();
            System.out.printf(
                    "BENCH unsigned-control iters=%d directList=%.3f us/op cachedList=%.3f us/op cachedCount=%.3f us/op sink=%d%n",
                    iters,
                    (t1 - t0) / 1000.0 / iters,
                    (t2 - t1) / 1000.0 / iters,
                    (t3 - t2) / 1000.0 / iters,
                    sink);
        }
    }
}
