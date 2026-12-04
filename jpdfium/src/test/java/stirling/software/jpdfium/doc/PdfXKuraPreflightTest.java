package stirling.software.jpdfium.doc;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDMetadata;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.apache.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Produces a PDF/X-4 file with JPDFium's metadata bootstrap and runs the
 * BentoPDF Kura preflight against it. Kura is the external judge; this test
 * records its findings instead of asserting conformance, because the current
 * converter is documented as a metadata bootstrap, not a preflight tool.
 */
@EnabledIfEnvironmentVariable(named = "KURA_BIN", matches = ".+")
class PdfXKuraPreflightTest {

    private static final Path DIR = Path.of("build/audit/pdfx");

    @Test
    void pdfx4KuraPreflightReport() throws Exception {
        String kuraBin = System.getenv("KURA_BIN");
        String iccPath = System.getenv("KURA_ICC");
        assumeTrue(kuraBin != null && !kuraBin.isBlank(), "KURA_BIN not set");
        assumeTrue(iccPath != null && !iccPath.isBlank(), "KURA_ICC not set");
        assumeTrue(PdfXConverter.isSupported(), "PDF/X native pipeline unavailable");

        Files.createDirectories(DIR);
        Path input = DIR.resolve("pdfx-input.pdf");
        Path output = DIR.resolve("pdfx4-fogra39.pdf");
        Path report = DIR.resolve("kura-check.txt");
        byte[] icc = Files.readAllBytes(Path.of(iccPath));

        writePatches(input);

        PdfXOptions options = PdfXOptions.builder()
                .standard(PdfXStandard.PDF_X_4)
                .outputIntentProfile(icc)
                .conditionIdentifier("FOGRA39")
                .info("Coated FOGRA39")
                .build();
        PdfXConverter.applyMetadata(input, output, options);
        PdfXConverter.checkMetadata(Files.readAllBytes(output), options);

        try (PDDocument pdfbox = Loader.loadPDF(output.toFile())) {
            assertEquals(1, pdfbox.getNumberOfPages(), "page count changed");
            assertNotNull(pdfbox.getDocumentCatalog().getDocumentOutline(),
                    "bookmarks were dropped");
            boolean keepsTransparency = false;
            for (COSName name : pdfbox.getPage(0).getResources().getExtGStateNames()) {
                PDExtendedGraphicsState state =
                        pdfbox.getPage(0).getResources().getExtGState(name);
                Float alpha = state.getNonStrokingAlphaConstant();
                if (alpha != null && Math.abs(alpha - 0.5f) < 0.01f) {
                    keepsTransparency = true;
                }
            }
            assertTrue(keepsTransparency,
                    "PDF/X-4 transparency was flattened or dropped (ca=0.5 missing)");

            PDDocumentInformation information = pdfbox.getDocumentInformation();
            assertEquals("Untitled document", information.getTitle());
            assertNotNull(information.getCreationDate(), "/CreationDate missing");
            assertNotNull(information.getModificationDate(), "/ModDate missing");
            assertEquals("False", information.getTrapped(), "/Trapped must be /False");
            PDMetadata metadata = pdfbox.getDocumentCatalog().getMetadata();
            assertNotNull(metadata, "catalog /Metadata missing");
            String xmp = new String(metadata.toByteArray(), StandardCharsets.UTF_8);
            assertTrue(xmp.contains("xmpMM:DocumentID"), "xmpMM:DocumentID missing");
            assertTrue(xmp.contains("xmpMM:InstanceID"), "xmpMM:InstanceID missing");
            assertTrue(xmp.contains("dc:title"), "dc:title missing");
        }

        List<String> command = new ArrayList<>(List.of(
                kuraBin, "--check", "--level", "x4",
                "--report", report.toString(),
                output.toString()));
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectErrorStream(true);
        Process process = pb.start();
        String log = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int rc = process.waitFor();

        String summary = String.join(" ", command) + "\nexit=" + rc + "\n" + log;
        Files.writeString(DIR.resolve("kura-check.log"), summary, StandardCharsets.UTF_8);
        System.out.print(summary);

        assertTrue(rc == 0 || rc == 1,
                "Kura rejected the input instead of preflighting it (exit " + rc + "): " + log);
        String verdict = rc == 0 ? "compliant" : "findings";
        Files.writeString(DIR.resolve("kura-verdict.txt"),
                String.format(Locale.ROOT, "kura --check --level x4: %s (exit %d)%n",
                        verdict, rc), StandardCharsets.UTF_8);
    }

    @Test
    void pdfx3TransparencyKuraReport() throws Exception {
        transparencyPreflight(PdfXStandard.PDF_X_3, "x3", "pdfx3-transparent");
    }

    @Test
    void pdfx1aTransparencyKuraReport() throws Exception {
        transparencyPreflight(PdfXStandard.PDF_X_1A, "x1a", "pdfx1a-transparent");
    }

    private static void transparencyPreflight(PdfXStandard standard, String level, String stem)
            throws Exception {
        String kuraBin = System.getenv("KURA_BIN");
        String iccPath = System.getenv("KURA_ICC");
        assumeTrue(kuraBin != null && !kuraBin.isBlank(), "KURA_BIN not set");
        assumeTrue(iccPath != null && !iccPath.isBlank(), "KURA_ICC not set");
        assumeTrue(PdfXConverter.isSupported(), "PDF/X native pipeline unavailable");

        Files.createDirectories(DIR);
        Path input = DIR.resolve(stem + "-input.pdf");
        Path output = DIR.resolve(stem + ".pdf");
        Path report = DIR.resolve("kura-check-" + stem + ".txt");
        writePatches(input);

        PdfXOptions options = PdfXOptions.builder()
                .standard(standard)
                .outputIntentProfile(Files.readAllBytes(Path.of(iccPath)))
                .conditionIdentifier("FOGRA39")
                .info("Coated FOGRA39")
                .build();
        PdfXConverter.applyMetadata(input, output, options);

        List<String> command = new ArrayList<>(List.of(
                kuraBin, "--check", "--level", level,
                "--report", report.toString(),
                output.toString()));
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectErrorStream(true);
        Process process = pb.start();
        String log = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int rc = process.waitFor();
        String summary = String.join(" ", command) + "\nexit=" + rc + "\n" + log;
        Files.writeString(DIR.resolve("kura-check-" + stem + ".log"), summary,
                StandardCharsets.UTF_8);
        System.out.print(summary);
        assertTrue(rc == 0 || rc == 1,
                "Kura rejected " + standard + " instead of preflighting it: " + log);
    }

    private static void writePatches(Path input) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(320, 220));
            page.setTrimBox(new PDRectangle(320, 220));
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                for (int i = 0; i < CmykAccuracyTest.COLORS.length; i++) {
                    int col = i % 6;
                    int row = i / 6;
                    int[] rgb = CmykAccuracyTest.COLORS[i];
                    cs.setNonStrokingColor(rgb[0] / 255f, rgb[1] / 255f, rgb[2] / 255f);
                    cs.addRect(10 + col * 50, 180 - row * 50, 40, 40);
                    cs.fill();
                }
                // PDF/X-4 permits transparency; conversion must not flatten it.
                PDExtendedGraphicsState alpha = new PDExtendedGraphicsState();
                alpha.setNonStrokingAlphaConstant(0.5f);
                cs.setGraphicsStateParameters(alpha);
                cs.setNonStrokingColor(0f, 0f, 0f);
                cs.addRect(10, 10, 40, 40);
                cs.fill();
            }
            PDDocumentOutline outline = new PDDocumentOutline();
            PDOutlineItem item = new PDOutlineItem();
            item.setTitle("Page 1");
            PDPageFitDestination destination = new PDPageFitDestination();
            destination.setPage(page);
            item.setDestination(destination);
            outline.addLast(item);
            doc.getDocumentCatalog().setDocumentOutline(outline);
            doc.save(input.toFile());
        }
    }
}
