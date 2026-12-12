package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import stirling.software.jpdfium.panama.NativeLoader;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Salvage-scan robustness: fake {@code N G obj} headers inside stream data, garbage
 * after {@code %%EOF} (including a fake tail), garbage before {@code %PDF-} beyond the
 * 1024-byte header window, and huge {@code startxref} offsets.
 *
 * <p>Before the salvage pre-pass, every variant that forced qpdf to reconstruct its xref
 * came back "usable" yet poisoned: the fake {@code 3 0 obj} inside the content stream (or
 * in trailing garbage) shadowed the real page, giving a 1x1 MediaBox and no text. Each
 * test below therefore asserts the page geometry <em>and</em> text through PDFBox, an
 * parser that shares no code with the repair path - {@code isUsable()} alone passes on
 * the broken behaviour.
 */
class SalvageScanRepairTest {

    private static final String STREAM_DATA =
            "BT /F1 12 Tf 72 720 Td (probe page) Tj ET\n"
            + "% fake headers inside stream data:\n"
            + "99 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 1 1] >>\nendobj\n"
            + "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 1 1] >>\nendobj\n"
            + "7 99999 obj\n<< /Fake true >>\nendobj\n"
            + "999999999 0 obj\n<< /Fake true >>\nendobj\n";

    @BeforeAll
    static void loadNative() {
        NativeLoader.ensureLoaded();
    }

    static Stream<Path> fixtureTrio() throws IOException, URISyntaxException {
        URL dir = SalvageScanRepairTest.class.getClassLoader().getResource("pdfs/repair");
        assertNotNull(dir, "pdfs/repair resources missing");
        try (Stream<Path> s = Files.list(Path.of(dir.toURI()))) {
            return s.filter(p -> p.getFileName().toString().startsWith("rp02-"))
                    .sorted()
                    .toList()
                    .stream();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fixtureTrio")
    void salvageScanRepairsFixture(Path fixture) throws Exception {
        byte[] damaged = Files.readAllBytes(fixture);
        RepairResult result = PdfRepair.builder()
                .input(damaged)
                .normalizeXref(true)
                .fixStartxref(true)
                .build()
                .execute();

        assertTrue(result.isUsable(), fixture.getFileName() + " must repair: " + result.status());
        assertNotNull(result.repairedPdf());
        try (PDDocument doc = Loader.loadPDF(result.repairedPdf())) {
            assertEquals(1, doc.getNumberOfPages(), fixture.getFileName().toString());
            assertEquals(612.0, doc.getPage(0).getMediaBox().getWidth(), 0.01,
                    fixture.getFileName().toString() + ": fake in-stream/trailing page object must not shadow the real page");
            assertEquals(792.0, doc.getPage(0).getMediaBox().getHeight(), 0.01,
                    fixture.getFileName().toString());
            String text = new PDFTextStripper().getText(doc);
            assertTrue(text.contains("probe page"),
                    fixture.getFileName().toString() + ": content stream must survive salvage, got: " + text.strip());
        }
    }

    @Test
    void validFileIsLeftUntouched() {
        byte[] valid = buildPdf(STREAM_DATA, false, 0, new byte[0], new byte[0]);
        assertSame(valid, SalvageScan.normalize(valid),
                "an intact xref tail must not be rebuilt or rewritten");
    }

    @Test
    void hugeStartxrefWithZeroedXrefRecoversRealPage() throws Exception {
        byte[] damaged = buildPdf(STREAM_DATA, true, 999_999_999L, new byte[0], new byte[0]);
        RepairResult result = PdfRepair.builder()
                .input(damaged)
                .normalizeXref(true)
                .fixStartxref(true)
                .build()
                .execute();
        assertTrue(result.isUsable(), "must repair: " + result.status());
        try (PDDocument doc = Loader.loadPDF(result.repairedPdf())) {
            assertEquals(612.0, doc.getPage(0).getMediaBox().getWidth(), 0.01);
            assertTrue(new PDFTextStripper().getText(doc).contains("probe page"));
        }
    }

    // ------------------------------------------------------------------ synth builder

    /** The three committed fixtures, regenerated by {@link #main(String[])}. */
    static void writeFixtures(Path outDir) throws IOException {
        Files.createDirectories(outDir);
        byte[] validBody = buildPdf(STREAM_DATA, false, 0, new byte[0], new byte[0]);
        // 1: fake headers inside stream data + zeroed xref (forces xref reconstruction)
        Files.write(outDir.resolve("rp02-fake-headers-in-stream-xref-zeroed.pdf"),
                buildPdf(STREAM_DATA, true, 0, new byte[0], new byte[0]));
        // 2: garbage after %%EOF carrying a fake tail and fake page objects, xref intact
        Files.write(outDir.resolve("rp02-garbage-after-eof-fake-tail.pdf"),
                concat(validBody, garbageTail()));
        // 3: 4096 bytes of leading garbage (beyond the header window) + huge startxref
        byte[] lead = new byte[4096];
        java.util.Arrays.fill(lead, (byte) '#');
        Files.write(outDir.resolve("rp02-leading-garbage-huge-startxref.pdf"),
                concat(lead, buildPdf(STREAM_DATA, false, 999_999_999L, new byte[0], new byte[0])));
    }

    public static void main(String[] args) throws IOException {
        writeFixtures(Path.of(args[0]));
    }

    private static byte[] garbageTail() {
        String s = "\nTRAILING GARBAGE TAIL\n"
                + "99 0 obj\n<< /Type /Page /MediaBox [0 0 1 1] >>\nendobj\n"
                + "3 0 obj\n<< /Type /Page /MediaBox [0 0 1 1] >>\nendobj\n"
                + "startxref\n999999999\n%%EOF\n"
                + "x".repeat(4096) + "\n";
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    /**
     * Minimal one-page PDF whose (uncompressed) content stream embeds fake object
     * headers. Offsets are computed writer-style, without any leading/trailing garbage.
     */
    private static byte[] buildPdf(String data, boolean zeroXref, long startxrefOverride,
                                   byte[] lead, byte[] tail) {
        List<String> objs = new ArrayList<>();
        objs.add("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        objs.add("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");
        objs.add("3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R "
                + "/Resources << /Font << /F1 5 0 R >> >> >>\nendobj\n");
        objs.add("4 0 obj\n<< /Length " + data.length() + " >>\nstream\n" + data
                + "\nendstream\nendobj\n");
        objs.add("5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n");
        StringBuilder body = new StringBuilder("%PDF-1.4\n");
        long[] offsets = new long[objs.size() + 1];
        for (int i = 0; i < objs.size(); i++) {
            offsets[i + 1] = body.length();
            body.append(objs.get(i));
        }
        long xrefPos = body.length();
        body.append("xref\n0 6\n0000000000 65535 f \n");
        for (int i = 1; i <= 5; i++) {
            if (zeroXref) {
                body.append("0000000000 00000 f \n");
            } else {
                body.append(String.format("%010d 00000 n \n", offsets[i]));
            }
        }
        body.append("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n");
        body.append(startxrefOverride != 0 ? startxrefOverride : xrefPos);
        body.append("\n%%EOF\n");
        byte[] core = body.toString().getBytes(StandardCharsets.ISO_8859_1);
        return concat(concat(lead, core), tail);
    }
}
