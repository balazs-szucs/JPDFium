package stirling.software.jpdfium.doc;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSNumber;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.pdfparser.PDFStreamParser;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import stirling.software.jpdfium.PdfDocument;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Compares JPDFium's vector RGB-to-CMYK conversion against BentoPDF Kura
 * (LittleCMS) on the same FOGRA39 profile. The report is written to
 * build/audit/cmyk/report.txt.
 */
@EnabledIfEnvironmentVariable(named = "KURA_BIN", matches = ".+")
class CmykAccuracyTest {

    static final int[][] COLORS = {
            {255, 0, 0}, {0, 255, 0}, {0, 0, 255}, {255, 255, 0}, {0, 255, 255}, {255, 0, 255},
            {0, 0, 0}, {255, 255, 255}, {128, 128, 128}, {128, 0, 0}, {0, 128, 0}, {0, 0, 128},
            {255, 128, 0}, {128, 0, 128}, {0, 128, 128}, {200, 150, 120}, {64, 64, 64},
            {192, 192, 192}, {10, 120, 240}, {240, 120, 10}, {30, 200, 100}, {100, 30, 200},
            {250, 240, 200}, {20, 40, 80}
    };

    @Test
    void vectorCmykMatchesKuraReference() throws Exception {
        Path dir = Path.of("build/audit/cmyk");
        Files.createDirectories(dir);
        Path input = dir.resolve("input.pdf");
        Path jpdfium = dir.resolve("jpdfium.pdf");
        Path kura = dir.resolve("kura.pdf");
        Path kuraNoBpc = dir.resolve("kura-nobpc.pdf");
        writePatches(input);

        byte[] icc = Files.readAllBytes(Path.of(System.getenv("KURA_ICC")));
        assumeTrue(PdfColorConverter.supportsColorSpace(PdfColorConverter.ColorSpace.CMYK),
                "native CMYK vector support unavailable");

        try (PdfDocument doc = PdfDocument.open(input)) {
            PdfColorConverter.convert(doc, PdfColorConverter.ColorConvertOptions.builder()
                    .targetColorSpace(PdfColorConverter.ColorSpace.CMYK)
                    .iccProfile(icc)
                    .convertImages(false)
                    .build());
            doc.save(jpdfium);
        }

        Path iccPath = Path.of(System.getenv("KURA_ICC"));
        runKura(input, kura, iccPath);
        runKura(input, kuraNoBpc, iccPath, "--no-bpc");

        List<float[]> j = cmykValues(jpdfium);
        List<float[]> k = cmykValues(kura);
        List<float[]> kn = cmykValues(kuraNoBpc);
        assertEquals(COLORS.length, j.size(), "JPDFium CMYK operator count");
        assertEquals(COLORS.length, k.size(), "Kura CMYK operator count");
        assertEquals(COLORS.length, kn.size(), "Kura no-BPC CMYK operator count");

        StringBuilder report = new StringBuilder(
                "CMYK accuracy: JPDFium vs BentoPDF Kura (same ICC profile)\n");
        double max = 0;
        double sum = 0;
        int count = 0;
        for (int i = 0; i < COLORS.length; i++) {
            int[] rgb = COLORS[i];
            double patchMax = 0;
            for (int c = 0; c < 4; c++) {
                double d = Math.abs(j.get(i)[c] - k.get(i)[c]) * 255.0;
                patchMax = Math.max(patchMax, d);
                max = Math.max(max, d);
                sum += d;
                count++;
            }
            report.append(String.format(
                    "RGB(%3d,%3d,%3d)  J=(%3d,%3d,%3d,%3d)  K=(%3d,%3d,%3d,%3d)  noBPC=(%3d,%3d,%3d,%3d)  max=%5.1f%n",
                    rgb[0], rgb[1], rgb[2],
                    Math.round(j.get(i)[0] * 255), Math.round(j.get(i)[1] * 255),
                    Math.round(j.get(i)[2] * 255), Math.round(j.get(i)[3] * 255),
                    Math.round(k.get(i)[0] * 255), Math.round(k.get(i)[1] * 255),
                    Math.round(k.get(i)[2] * 255), Math.round(k.get(i)[3] * 255),
                    Math.round(kn.get(i)[0] * 255), Math.round(kn.get(i)[1] * 255),
                    Math.round(kn.get(i)[2] * 255), Math.round(kn.get(i)[3] * 255),
                    patchMax));
        }
        report.append(String.format("max component delta: %.1f%nmean component delta: %.1f%n",
                max, sum / count));
        report.append("target max <= 8/255 remains open; perceptual B2A0 table improved "
                + "38.2/3.3 -> 31.0/2.6\n");
        Files.writeString(dir.resolve("report.txt"), report);
        System.out.print(report);

        assertTrue(max <= 32.0,
                "JPDFium regressed against the Kura/LittleCMS reference: " + max);
        assertTrue(sum / count <= 3.0,
                "JPDFium mean regression against the Kura/LittleCMS reference: " + sum / count);
    }

    static void writePatches(Path input) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(320, 220));
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                for (int i = 0; i < COLORS.length; i++) {
                    int col = i % 6;
                    int row = i / 6;
                    int[] rgb = COLORS[i];
                    cs.setNonStrokingColor(rgb[0] / 255f, rgb[1] / 255f, rgb[2] / 255f);
                    cs.addRect(10 + col * 50, 180 - row * 50, 40, 40);
                    cs.fill();
                }
            }
            doc.save(input.toFile());
        }
    }

    static void runKura(Path input, Path output, Path icc, String... extra) throws Exception {
        List<String> args = new ArrayList<>(List.of(
                System.getenv("KURA_BIN"),
                "--level", "none",
                "--convert-colors", "cmyk",
                "--dest-profile", icc.toString()));
        args.addAll(List.of(extra));
        args.add(input.toString());
        args.add(output.toString());
        ProcessBuilder pb = new ProcessBuilder(args);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        String log = new String(p.getInputStream().readAllBytes());
        int rc = p.waitFor();
        assertEquals(0, rc, "Kura conversion failed: " + log);
        assertTrue(Files.size(output) > 0, "Kura wrote no output");
    }

    static List<float[]> cmykValues(Path pdf) throws IOException {
        List<float[]> values = new ArrayList<>();
        try (PDDocument doc = Loader.loadPDF(pdf.toFile())) {
            for (PDPage page : doc.getPages()) {
                PDFStreamParser parser = new PDFStreamParser(page);
                List<Object> tokens = parser.parse();
                for (int i = 4; i < tokens.size(); i++) {
                    if (tokens.get(i) instanceof Operator op && "k".equals(op.getName())) {
                        float[] c = new float[4];
                        for (int j = 0; j < 4; j++) {
                            c[j] = ((COSNumber) tokens.get(i - 4 + j)).floatValue();
                        }
                        values.add(c);
                    }
                }
            }
        }
        return values;
    }
}
