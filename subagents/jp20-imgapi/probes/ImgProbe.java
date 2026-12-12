package stirling.software.jpdfium.jp20;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.doc.ExtractedImage;
import stirling.software.jpdfium.doc.ImageStats;
import stirling.software.jpdfium.doc.PdfImageExtractor;
import stirling.software.jpdfium.panama.NativeLoader;

import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.stream.Stream;

import javax.imageio.ImageIO;

public final class ImgProbe {
    private ImgProbe() {}

    static Path findUp(String marker) {
        Path cur = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (cur != null) {
            Path cand = cur.resolve(marker);
            if (Files.exists(cand)) return cur;
            cur = cur.getParent();
        }
        return Path.of(System.getProperty("user.dir")).toAbsolutePath();
    }

    static String md5(byte[] b) {
        if (b == null) return "null";
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : d) sb.append(String.format("%02x", x));
            return sb.toString() + " len=" + b.length;
        } catch (Exception e) { return "?"; }
    }

    static String corners(BufferedImage img) {
        if (img == null) return "null";
        int w = img.getWidth(), h = img.getHeight();
        int[][] pts = {{0, 0}, {w - 1, 0}, {0, h - 1}, {w - 1, h - 1}, {w / 2, h / 2}};
        StringBuilder sb = new StringBuilder();
        for (int[] p : pts) sb.append(String.format(" %08x", img.getRGB(p[0], p[1])));
        return sb.toString();
    }

    static String diffVsRender(BufferedImage img, Path render, int xOff, int expectedW) {
        if (img == null || render == null || !Files.exists(render)) return "norender";
        try {
            BufferedImage r = ImageIO.read(render.toFile());
            if (r == null) return "render-unreadable";
            int w = Math.min(img.getWidth(), expectedW > 0 ? expectedW : img.getWidth());
            int h = Math.min(img.getHeight(), r.getHeight());
            if (r.getWidth() - xOff < w) return "render-size-mismatch render=" + r.getWidth() + "x" + r.getHeight();
            long sum = 0; int max = 0; long over = 0; long n = 0; long aSum = 0;
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
                int a = img.getRGB(x, y), b = r.getRGB(xOff + x, y);
                int dmax = 0;
                for (int sh : new int[]{16, 8, 0}) {
                    int d = Math.abs(((a >> sh) & 0xFF) - ((b >> sh) & 0xFF));
                    sum += d; n++; dmax = Math.max(dmax, d);
                }
                int da = Math.abs(((a >> 24) & 0xFF) - ((b >> 24) & 0xFF));
                aSum += da;
                max = Math.max(max, dmax);
                if (dmax > 2) over++;
            }
            long px = (long) w * h;
            return String.format("diffVsMuPDFrender max=%d mean=%.2f fracPx>2=%.4f alphaMeanAbs=%.2f (%dx%d)",
                    max, (double) sum / Math.max(n, 1), px == 0 ? 0 : (double) over / px,
                    (double) aSum / Math.max(px, 1), w, h);
        } catch (Exception e) { return "diff-fail " + e; }
    }

    public static void main(String[] args) throws Exception {
        NativeLoader.ensureLoaded();
        Path root = findUp("subagents/jp20-imgapi/zoo");
        Path zoo = root.resolve("subagents/jp20-imgapi/zoo");
        Path outRoot = root.resolve("subagents/jp20-imgapi/mutool-out");
        String label = Optional.ofNullable(System.getenv("JP20_LABEL")).orElse("before");
        List<Path> pdfs = new ArrayList<>();
        try (Stream<Path> s = Files.list(zoo)) {
            s.filter(p -> p.toString().endsWith(".pdf")).sorted().forEach(pdfs::add);
        }
        StringBuilder report = new StringBuilder();
        for (Path pdf : pdfs) {
            String stem = pdf.getFileName().toString().replace(".pdf", "");
            report.append("== ").append(stem).append('\n');
            try (PdfDocument doc = PdfDocument.open(pdf)) {
                for (int p = 0; p < doc.pageCount(); p++) {
                    try (PdfPage page = doc.page(p)) {
                        ImageStats stats;
                        try { stats = PdfImageExtractor.stats(page.rawHandle()); }
                        catch (Throwable t) { stats = null; report.append("  page ").append(p).append(" stats THREW ").append(t).append('\n'); }
                        if (stats != null) report.append("  page ").append(p).append(" stats total=")
                            .append(stats.totalImages()).append(" rawBytes=").append(stats.totalRawBytes())
                            .append(" formats=").append(stats.formatBreakdown()).append('\n');
                        List<ExtractedImage> images;
                        try { images = PdfImageExtractor.extract(doc.rawHandle(), page.rawHandle(), p); }
                        catch (Throwable t) { report.append("  page ").append(p).append(" extract THREW ").append(t).append('\n'); continue; }
                        report.append("  page ").append(p).append(" extracted=").append(images.size()).append('\n');
                        Path render = outRoot.resolve(stem).resolve("render-p" + (p + 1) + ".png");
                        for (ExtractedImage img : images) {
                            BufferedImage bi = null; String convErr = "";
                            try { bi = img.toBufferedImage(); } catch (Throwable t) { convErr = " toBufferedImage THREW " + t; }
                            Path saved = Files.createTempFile("jp20-", ".bin");
                            String saveInfo = "";
                            try {
                                img.save(saved);
                                byte[] sb = Files.readAllBytes(saved);
                                saveInfo = " save=" + sb.length + "B md5=" + md5(sb)
                                        + " head=" + (sb.length >= 4 ? String.format("%02x%02x%02x%02x", sb[0], sb[1], sb[2], sb[3]) : "?")
                                        + " ext=" + img.suggestedExtension();
                            } catch (Throwable t) { saveInfo = " save THREW " + t; }
                            finally { Files.deleteIfExists(saved); }
                            int xOff = 0, expW = -1;
                            if (stem.equals("16-duplicate") && p == 0) { xOff = img.objectIndex() > 0 || img.index() > 0 ? 16 : 0; expW = 16; }
                            String renderedInfo = "";
                            if (img.renderedBytes() != null) {
                                BufferedImage rb = new BufferedImage(img.width(), img.height(), BufferedImage.TYPE_INT_ARGB);
                                byte[] rp = img.renderedBytes();
                                for (int yy = 0; yy < img.height(); yy++) for (int xx = 0; xx < img.width(); xx++) {
                                    int o = (yy * img.width() + xx) * 4;
                                    if (o + 3 >= rp.length) break;
                                    rb.setRGB(xx, yy, ((rp[o + 3] & 0xFF) << 24) | ((rp[o + 2] & 0xFF) << 16)
                                            | ((rp[o + 1] & 0xFF) << 8) | (rp[o] & 0xFF));
                                }
                                renderedInfo = " rendered=" + md5(rp) + " rcorners=" + corners(rb)
                                        + " " + diffVsRender(rb, render, xOff, expW);
                            }
                            report.append(String.format(
                                "    img idx=%d obj=%d %dx%d bpp=%d cs=%s filter=%s filters=%s transp=%b norm=%b bounds=%s raw=%s decoded=%s corners=%s%s%s%s%s%n",
                                img.index(), img.objectIndex(), img.width(), img.height(), img.bitsPerPixel(),
                                img.colorSpace(), img.filter(), img.filters(), img.hasTransparency(),
                                img.decodedIsNormalizedBitmap(), img.bounds(),
                                md5(img.rawBytes()), md5(img.decodedBytes()), corners(bi), convErr, saveInfo,
                                " " + diffVsRender(bi, render, xOff, expW), renderedInfo));
                        }
                    }
                }
            } catch (Throwable t) {
                report.append("  OPEN/EXTRACT THREW ").append(t).append('\n');
            }
        }
        Path outFile = root.resolve("subagents/jp20-imgapi/probe-" + label + ".txt");
        Files.writeString(outFile, report.toString());
        System.out.print(report);
        System.out.println("WROTE " + outFile);
    }
}
