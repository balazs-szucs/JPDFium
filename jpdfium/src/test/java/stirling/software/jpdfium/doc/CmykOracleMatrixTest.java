package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import stirling.software.jpdfium.PdfDocument;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Cross-checks JPDFium's FOGRA39 CMYK values against independent engines:
 * BentoPDF Kura, Ghostscript, LittleCMS transicc (perceptual and relative),
 * and ImageMagick. Missing tools are reported rather than failing the audit.
 */
@EnabledIfEnvironmentVariable(named = "KURA_BIN", matches = ".+")
class CmykOracleMatrixTest {

    private static final Path DIR = Path.of("build/audit/cmyk");
    private static final String SRGB = "/System/Library/ColorSync/Profiles/sRGB Profile.icc";
    private static final String GS = "/opt/homebrew/bin/gs";
    private static final String TRANSICC = "/opt/homebrew/bin/transicc";
    private static final String MAGICK = "/opt/homebrew/bin/magick";

    @Test
    void oracleMatrixReport() throws Exception {
        Files.createDirectories(DIR);
        Path input = DIR.resolve("oracle-input.pdf");
        Path jpdfium = DIR.resolve("oracle-jpdfium.pdf");
        Path kura = DIR.resolve("oracle-kura.pdf");
        Path iccPath = Path.of(System.getenv("KURA_ICC"));
        byte[] icc = Files.readAllBytes(iccPath);

        CmykAccuracyTest.writePatches(input);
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
        CmykAccuracyTest.runKura(input, kura, iccPath);

        List<float[]> j = CmykAccuracyTest.cmykValues(jpdfium);
        List<float[]> k = CmykAccuracyTest.cmykValues(kura);
        List<float[]> gs = ghostscript(input, iccPath);
        List<float[]> lcmsP = transicc(iccPath, 0);
        List<float[]> lcmsR = transicc(iccPath, 1);
        List<float[]> im = magick(input, iccPath);

        assertEquals(CmykAccuracyTest.COLORS.length, j.size(), "JPDFium CMYK count");
        assertEquals(CmykAccuracyTest.COLORS.length, k.size(), "Kura CMYK count");

        StringBuilder report = new StringBuilder(
                "CMYK oracle matrix (FOGRA39; component values 0..255)\n");
        for (int i = 0; i < CmykAccuracyTest.COLORS.length; i++) {
            int[] rgb = CmykAccuracyTest.COLORS[i];
            report.append(String.format(Locale.ROOT,
                    "RGB(%3d,%3d,%3d) J=%s Kura=%s GS=%s LCMS-P=%s LCMS-R=%s IM=%s%n",
                    rgb[0], rgb[1], rgb[2],
                    fmt(j, i), fmt(k, i), fmt(gs, i), fmt(lcmsP, i), fmt(lcmsR, i), fmt(im, i)));
        }

        report.append("\noracle summary (component delta vs JPDFium and vs Kura BPC)\n");
        report.append(String.format(Locale.ROOT, "%-22s %7s %7s %7s %7s%n",
                "oracle", "J max", "J mean", "K max", "K mean"));
        appendSummary(report, "Kura BPC", k, j, k);
        appendSummary(report, "Ghostscript", gs, j, k);
        appendSummary(report, "LittleCMS perceptual", lcmsP, j, k);
        appendSummary(report, "LittleCMS relative", lcmsR, j, k);
        appendSummary(report, "ImageMagick", im, j, k);

        String text = report.toString();
        Files.writeString(DIR.resolve("oracle-report.txt"), text);
        System.out.print(text);
        assertTrue(maxDelta(j, k) <= 32.0, "JPDFium/Kura regression");
    }

    private static void appendSummary(StringBuilder report, String name,
                                      List<float[]> oracle, List<float[]> j, List<float[]> k) {
        if (oracle == null) {
            report.append(String.format("%-22s unavailable%n", name));
            return;
        }
        report.append(String.format(Locale.ROOT, "%-22s %7.1f %7.1f %7.1f %7.1f%n",
                name, maxDelta(j, oracle), meanDelta(j, oracle),
                maxDelta(k, oracle), meanDelta(k, oracle)));
    }

    private static String fmt(List<float[]> values, int i) {
        if (values == null) return "(unavailable)";
        float[] v = values.get(i);
        return String.format(Locale.ROOT, "(%3d,%3d,%3d,%3d)",
                Math.round(v[0] * 255), Math.round(v[1] * 255),
                Math.round(v[2] * 255), Math.round(v[3] * 255));
    }

    private static double maxDelta(List<float[]> a, List<float[]> b) {
        double max = 0;
        for (int i = 0; i < a.size(); i++) {
            for (int c = 0; c < 4; c++) {
                max = Math.max(max, Math.abs(a.get(i)[c] - b.get(i)[c]) * 255.0);
            }
        }
        return max;
    }

    private static double meanDelta(List<float[]> a, List<float[]> b) {
        double sum = 0;
        int count = 0;
        for (int i = 0; i < a.size(); i++) {
            for (int c = 0; c < 4; c++) {
                sum += Math.abs(a.get(i)[c] - b.get(i)[c]) * 255.0;
                count++;
            }
        }
        return count == 0 ? 0 : sum / count;
    }

    private static List<float[]> ghostscript(Path input, Path icc) {
        if (!Files.isExecutable(Path.of(GS))) return null;
        Path output = DIR.resolve("oracle-ghostscript.pdf");
        try {
            run(List.of(GS, "-q", "-dNOSAFER", "-dBATCH", "-dNOPAUSE",
                    "-sDEVICE=pdfwrite", "-dProcessColorModel=/DeviceCMYK",
                    "-sColorConversionStrategy=CMYK",
                    "-sOutputICCProfile=" + icc,
                    "-sOutputFile=" + output, input.toString()), null);
            List<float[]> values = CmykAccuracyTest.cmykValues(output);
            if (values.size() == CmykAccuracyTest.COLORS.length - 1) {
                values.add(7, new float[]{0, 0, 0, 0});
            }
            return values.size() == CmykAccuracyTest.COLORS.length ? values : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static List<float[]> transicc(Path icc, int intent) {
        if (!Files.isExecutable(Path.of(TRANSICC)) || !Files.isReadable(Path.of(SRGB))) {
            return null;
        }
        try {
            List<float[]> values = new ArrayList<>();
            for (int[] rgb : CmykAccuracyTest.COLORS) {
                String out = run(List.of(TRANSICC, "-i" + SRGB, "-o" + icc, "-t" + intent),
                        rgb[0] + " " + rgb[1] + " " + rgb[2] + "\n");
                Matcher m = Pattern.compile(
                        "C=([0-9.]+)\\s+M=([0-9.]+)\\s+Y=([0-9.]+)\\s+K=([0-9.]+)")
                        .matcher(out);
                if (!m.find()) return null;
                values.add(new float[]{
                        Float.parseFloat(m.group(1)) / 100f,
                        Float.parseFloat(m.group(2)) / 100f,
                        Float.parseFloat(m.group(3)) / 100f,
                        Float.parseFloat(m.group(4)) / 100f});
            }
            return values;
        } catch (Exception e) {
            return null;
        }
    }

    private static List<float[]> magick(Path input, Path icc) {
        if (!Files.isExecutable(Path.of(MAGICK)) || !Files.isReadable(Path.of(SRGB))) {
            return null;
        }
        try {
            String out = run(List.of(MAGICK, input.toString(),
                    "-profile", SRGB, "-profile", icc.toString(),
                    "-colorspace", "CMYK", "-depth", "8", "txt:-"), null);
            String[] lines = out.split("\\R");
            Matcher size = Pattern.compile("enumeration: (\\d+),(\\d+)").matcher(lines[0]);
            if (!size.find()) return null;
            int width = Integer.parseInt(size.group(1));
            List<float[]> values = new ArrayList<>();
            for (int i = 0; i < CmykAccuracyTest.COLORS.length; i++) {
                int x = 30 + (i % 6) * 50;
                int y = 20 + (i / 6) * 50;
                String line = lines[1 + y * width + x];
                Matcher m = Pattern.compile("cmyk[a]?\\((\\d+),(\\d+),(\\d+),(\\d+)")
                        .matcher(line);
                if (!m.find()) return null;
                values.add(new float[]{
                        Integer.parseInt(m.group(1)) / 255f,
                        Integer.parseInt(m.group(2)) / 255f,
                        Integer.parseInt(m.group(3)) / 255f,
                        Integer.parseInt(m.group(4)) / 255f});
            }
            return values;
        } catch (Exception e) {
            return null;
        }
    }

    private static String run(List<String> args, String stdin) throws Exception {
        Process p = new ProcessBuilder(args).start();
        if (stdin != null) {
            p.getOutputStream().write(stdin.getBytes(StandardCharsets.UTF_8));
            p.getOutputStream().close();
        }
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String err = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        int rc = p.waitFor();
        if (rc != 0) throw new IOException(args.get(0) + " rc=" + rc + ": " + err);
        return out;
    }
}
