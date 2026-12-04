package stirling.software.jpdfium.audit;

import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.VisualDiff;
import stirling.software.jpdfium.model.RenderResult;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Differential audit: JPDFium (PDFium) vs pdftoppm (Poppler) and mutool (MuPDF).
 *
 * <p>This test does not assert visual equality between different PDF engines. It
 * writes a report of the first-page divergence for a fixed corpus so the audit can
 * distinguish expected engine differences from binding-level defects.
 */
class DifferentialAuditTest {

    private static final int DPI = 150;
    private static final int TILE = 32;
    private static final int SIGNIFICANT_CHANNEL_DIFF = 16;

    private static final List<String> FILES = List.of(
            "all_form_fields.pdf",
            "basic-text.pdf",
            "gb_euc_h_sample.pdf",
            "ksc_euc_h_sample.pdf",
            "pdfjs_ArabicCIDTrueType.pdf",
            "pdfjs_ContentStreamCycleType3insideType3.pdf",
            "pdfjs_ShowText-ShadingPattern.pdf",
            "pdfjs_SimFang-variant.pdf",
            "mozilla_160F_2019.pdf",
            "irs_f1040.pdf");

    private static final Path CORPUS = Path.of("src/test/resources/pdfs/general");
    private static final Path OUT = Path.of("build/audit");

    private static final String PDFTOPPM = tool("/opt/homebrew/bin/pdftoppm", "pdftoppm");
    private static final String MUTOOL = tool("/opt/homebrew/bin/mutool", "mutool");
    private static final String PDFTOTEXT = tool("/opt/homebrew/bin/pdftotext", "pdftotext");
    private static final String PDFINFO = tool("/opt/homebrew/bin/pdfinfo", "pdfinfo");

    private record Cmp(
            double mae, double tileMae, double changedFraction, double significantFraction,
            BufferedImage diffImage) {}

    private record Row(
            String file, int jPages, int refPages,
            int jWidth, int jHeight, int ppmWidth, int ppmHeight,
            double ppmMae, double ppmTile, double ppmChanged, double ppmSignificant,
            double mutoolMae, double mutoolTile,
            int jTextLen, int refTextLen, boolean textEqual, String note) {}

    @Test
    void runDifferentialAudit() throws Exception {
        Files.createDirectories(OUT);
        List<Row> rows = new ArrayList<>();
        StringBuilder details = new StringBuilder();

        for (String file : FILES) {
            Path pdf = CORPUS.resolve(file);
            Path dir = OUT.resolve(file.replace(".pdf", ""));
            Files.createDirectories(dir);
            if (!Files.exists(pdf)) {
                rows.add(new Row(file, -1, -1, 0, 0, 0, 0,
                        Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                        Double.NaN, Double.NaN, 0, 0, false, "missing corpus file"));
                continue;
            }

            String note = "";
            int jPages = -1;
            int refPages = -1;
            int jw = 0, jh = 0, pw = 0, ph = 0;
            double ppmMae = Double.NaN, ppmTile = Double.NaN;
            double ppmChanged = Double.NaN, ppmSignificant = Double.NaN;
            double mutoolMae = Double.NaN, mutoolTile = Double.NaN;
            int jTextLen = 0, refTextLen = 0;
            boolean textEqual = false;

            try {
                refPages = referencePageCount(pdf);
            } catch (Exception e) {
                note += "pdfinfo failed; ";
            }

            BufferedImage jimg = null;
            String jText = "";
            try (PdfDocument doc = PdfDocument.open(pdf)) {
                jPages = doc.pageCount();
                if (jPages <= 0) {
                    note += "no pages; ";
                } else {
                    try (PdfPage page = doc.page(0)) {
                        RenderResult render = page.renderAt(DPI);
                        jimg = render.toBufferedImage();
                        ImageIO.write(jimg, "PNG", dir.resolve("jpdfium.png").toFile());
                        jText = page.extractText();
                        Files.writeString(dir.resolve("jpdfium.txt"), jText);
                    }
                }
            } catch (Throwable t) {
                note += "jpdfium: " + t.getClass().getSimpleName() + ": " + t.getMessage() + "; ";
            }

            if (jimg != null) {
                jw = jimg.getWidth();
                jh = jimg.getHeight();

                try {
                    int rc = run(PDFTOPPM, "-f", "1", "-l", "1", "-singlefile", "-png",
                            "-r", String.valueOf(DPI), pdf.toString(),
                            dir.resolve("pdftoppm").toString());
                    if (rc != 0 || !Files.exists(dir.resolve("pdftoppm.png"))) {
                        note += "pdftoppm rc=" + rc + "; ";
                    } else {
                        BufferedImage ref = ImageIO.read(dir.resolve("pdftoppm.png").toFile());
                        if (ref == null) {
                            note += "pdftoppm unreadable; ";
                        } else {
                            pw = ref.getWidth();
                            ph = ref.getHeight();
                            Cmp c = compare(jimg, ref);
                            ppmMae = c.mae();
                            ppmTile = c.tileMae();
                            ppmChanged = c.changedFraction();
                            ppmSignificant = c.significantFraction();
                            ImageIO.write(c.diffImage(), "PNG",
                                    dir.resolve("pdftoppm-diff.png").toFile());
                        }
                    }
                } catch (Exception e) {
                    note += "pdftoppm: " + e.getMessage() + "; ";
                }

                try {
                    int rc = run(MUTOOL, "draw", "-r", String.valueOf(DPI),
                            "-o", dir.resolve("mutool.png").toString(), pdf.toString(), "1");
                    if (rc != 0 || !Files.exists(dir.resolve("mutool.png"))) {
                        note += "mutool rc=" + rc + "; ";
                    } else {
                        BufferedImage ref = ImageIO.read(dir.resolve("mutool.png").toFile());
                        if (ref == null) {
                            note += "mutool unreadable; ";
                        } else {
                            Cmp c = compare(jimg, ref);
                            mutoolMae = c.mae();
                            mutoolTile = c.tileMae();
                        }
                    }
                } catch (Exception e) {
                    note += "mutool: " + e.getMessage() + "; ";
                }

                try {
                    String refText = runCapture(PDFTOTEXT, "-f", "1", "-l", "1",
                            "-layout", pdf.toString(), "-");
                    Files.writeString(dir.resolve("pdftotext.txt"), refText);
                    jTextLen = jText.length();
                    refTextLen = refText.length();
                    textEqual = normalize(jText).equals(normalize(refText));
                } catch (Exception e) {
                    note += "pdftotext: " + e.getMessage() + "; ";
                }
            }

            rows.add(new Row(file, jPages, refPages, jw, jh, pw, ph,
                    ppmMae, ppmTile, ppmChanged, ppmSignificant,
                    mutoolMae, mutoolTile, jTextLen, refTextLen, textEqual, note));

            details.append("\n## ").append(file).append('\n');
            details.append("jpdfium pages=").append(jPages)
                    .append(" reference pages=").append(refPages).append('\n');
            details.append("jpdfium dims=").append(jw).append('x').append(jh)
                    .append(" pdftoppm dims=").append(pw).append('x').append(ph).append('\n');
            details.append("MAE vs pdftoppm=").append(fmt(ppmMae))
                    .append(" maxTile=").append(fmt(ppmTile))
                    .append(" changed=").append(fmtPct(ppmChanged))
                    .append(" significant(>").append(SIGNIFICANT_CHANNEL_DIFF).append(")=")
                    .append(fmtPct(ppmSignificant)).append('\n');
            details.append("MAE vs mutool=").append(fmt(mutoolMae))
                    .append(" maxTile=").append(fmt(mutoolTile)).append('\n');
            details.append("text jpdfium=").append(jTextLen)
                    .append(" pdftotext=").append(refTextLen)
                    .append(" equal=").append(textEqual).append('\n');
            if (!note.isBlank()) {
                details.append("note: ").append(note).append('\n');
            }
        }

        rows.sort(Comparator.comparingDouble((Row r) ->
                Double.isNaN(r.ppmMae()) ? Double.POSITIVE_INFINITY : r.ppmMae()).reversed());

        StringBuilder report = new StringBuilder();
        report.append("# JPDFium differential render/text audit\n");
        report.append("# DPI=").append(DPI)
                .append(" first page only; references pdftoppm (Poppler), mutool (MuPDF), pdftotext\n\n");
        report.append(String.format(Locale.ROOT,
                "%-42s %7s %7s %13s %13s %8s %8s %8s %8s %8s %8s %9s %6s%n",
                "file", "jPages", "refPg", "jpdfium", "pdftoppm", "MAE", "tileMAE",
                "changed", "sig>16", "muMAE", "muTile", "textJ/ref", "equal"));
        for (Row r : rows) {
            report.append(String.format(Locale.ROOT,
                    "%-42s %7d %7d %13s %13s %8s %8s %8s %8s %8s %8s %9s %6s%n",
                    r.file(), r.jPages(), r.refPages(),
                    r.jWidth() + "x" + r.jHeight(),
                    r.ppmWidth() + "x" + r.ppmHeight(),
                    fmt(r.ppmMae()), fmt(r.ppmTile()), fmtPct(r.ppmChanged()),
                    fmtPct(r.ppmSignificant()), fmt(r.mutoolMae()), fmt(r.mutoolTile()),
                    r.jTextLen() + "/" + r.refTextLen(), r.textEqual()));
            if (!r.note().isBlank()) {
                report.append("  note: ").append(r.note()).append('\n');
            }
        }

        report.append("\n## Top divergences by MAE vs pdftoppm\n");
        rows.stream().filter(r -> !Double.isNaN(r.ppmMae())).limit(3).forEach(r ->
                report.append("- ").append(r.file())
                        .append(": MAE=").append(fmt(r.ppmMae()))
                        .append(", tile=").append(fmt(r.ppmTile()))
                        .append(", changed=").append(fmtPct(r.ppmChanged()))
                        .append(", textEqual=").append(r.textEqual()).append('\n'));

        report.append(details);

        Path reportFile = OUT.resolve("differential-report.txt");
        Files.writeString(reportFile, report.toString());
        System.out.println(report);
        assertTrue(Files.exists(reportFile), "report was not written");
        assertTrue(rows.size() >= 8, "expected at least 8 corpus rows, got " + rows.size());
        assertNotNull(rows.get(0));
    }

    private static Cmp compare(BufferedImage a, BufferedImage b) {
        BufferedImage aligned = b;
        if (a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) {
            aligned = scale(b, a.getWidth(), a.getHeight());
        }
        double mae = VisualDiff.meanAbsoluteError(a, aligned);
        double tile = VisualDiff.maxTileMae(a, aligned, TILE);
        VisualDiff.DiffResult diff = VisualDiff.compare(a, aligned);
        int significant = significantPixels(a, aligned, SIGNIFICANT_CHANNEL_DIFF);
        return new Cmp(mae, tile, diff.changedFraction(),
                (double) significant / ((long) a.getWidth() * a.getHeight()),
                diff.diffImage());
    }

    private static BufferedImage scale(BufferedImage src, int w, int h) {
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, w, h);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(src, 0, 0, w, h, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    private static int significantPixels(BufferedImage a, BufferedImage b, int threshold) {
        int count = 0;
        for (int y = 0; y < a.getHeight(); y++) {
            for (int x = 0; x < a.getWidth(); x++) {
                int p = a.getRGB(x, y);
                int q = b.getRGB(x, y);
                int d = Math.max(
                        Math.abs(((p >> 16) & 0xFF) - ((q >> 16) & 0xFF)),
                        Math.max(
                                Math.abs(((p >> 8) & 0xFF) - ((q >> 8) & 0xFF)),
                                Math.abs((p & 0xFF) - (q & 0xFF))));
                if (d > threshold) count++;
            }
        }
        return count;
    }

    private static int referencePageCount(Path pdf) throws Exception {
        String info = runCapture(PDFINFO, pdf.toString());
        Matcher m = Pattern.compile("(?m)^Pages:\\s+(\\d+)").matcher(info);
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }

    private static int run(String... cmd) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!p.waitFor(120, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            return -1;
        }
        if (p.exitValue() != 0) {
            System.out.println("[audit] " + String.join(" ", cmd) + " rc=" + p.exitValue()
                    + "\n" + out);
        }
        return p.exitValue();
    }

    private static String runCapture(String... cmd) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!p.waitFor(120, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            throw new IOException("timeout: " + String.join(" ", cmd));
        }
        if (p.exitValue() != 0) {
            throw new IOException(String.join(" ", cmd) + " rc=" + p.exitValue() + ": " + out);
        }
        return out;
    }

    private static String normalize(String text) {
        return text.replace('\f', ' ').replaceAll("\\s+", " ").trim();
    }

    private static String fmt(double v) {
        return Double.isNaN(v) ? "-" : String.format(Locale.ROOT, "%.2f", v);
    }

    private static String fmtPct(double v) {
        return Double.isNaN(v) ? "-" : String.format(Locale.ROOT, "%.3f%%", v * 100.0);
    }

    private static String tool(String absolute, String fallback) {
        return Files.exists(Path.of(absolute)) ? absolute : fallback;
    }
}
