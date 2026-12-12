package stirling.software.jpdfium.jp20;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.doc.EmbedPdfFonts;
import stirling.software.jpdfium.doc.PdfFontAuditor;
import stirling.software.jpdfium.doc.PdfFontEmbedder;
import stirling.software.jpdfium.fonts.FontInfo;
import stirling.software.jpdfium.fonts.FontNormalizer;
import stirling.software.jpdfium.model.FontName;
import stirling.software.jpdfium.model.FontType;
import stirling.software.jpdfium.model.RenderResult;
import stirling.software.jpdfium.panama.NativeRuntime;

class FontApiProbeTest {
    static final List<String> LINES = new ArrayList<>();

    static String esc(Object o) {
        return String.valueOf(o).replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r");
    }

    static void row(String... f) {
        LINES.add(String.join("\t", f));
    }

    static Path outPath() {
        String p = System.getProperty("jp20.out");
        if (p != null) return Path.of(p);
        return Path.of(System.getProperty("user.dir")).resolve("../subagents/jp20-fontapi/out/probe.tsv");
    }

    static String textOf(byte[] pdf) {
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < doc.pageCount(); i++) {
                try (PdfPage pg = doc.page(i)) { sb.append(pg.extractText()).append("\n---PAGE---\n"); }
            }
            return sb.toString();
        } catch (Throwable t) { return "ERR:" + t; }
    }

    static byte[] render0(byte[] pdf) {
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            try (PdfPage pg = doc.page(0)) {
                RenderResult r = pg.renderAt(72);
                return r.rgba();
            }
        } catch (Throwable t) { return ("ERR:" + t).getBytes(java.nio.charset.StandardCharsets.UTF_8); }
    }

    static double[] diffStats(byte[] a, byte[] b) {
        int n = Math.min(a.length, b.length);
        long diffBytes = 0, absSum = 0;
        for (int i = 0; i < n; i++) {
            int d = (a[i] & 0xFF) - (b[i] & 0xFF);
            if (d != 0) diffBytes++;
            absSum += Math.abs(d);
        }
        return new double[] {n, diffBytes, n == 0 ? 0 : (double) absSum / n};
    }

    @Test
    void probe() throws Exception {
        row("SECTION", "meta");
        row("mode", NativeRuntime.mode().toString(), "full=" + NativeRuntime.isFull(),
                "inventoryAvailable=" + PdfFontAuditor.inventoryAvailable(),
                "auditSupported=" + PdfFontAuditor.isSupported(),
                "embedderAvailable=" + PdfFontEmbedder.isAvailable());

        row("SECTION", "isStandard14");
        String[] names = {"Helvetica", "ABCDEF+Helvetica", "HelveticaNeue-Bold", "MyHelvetica",
                "Symbola", "Symbol", "ZapfDingbatsXYZ", "ZapfDingbats", "MyCourierNew", "Courier",
                "Times-Roman", "Times", "TimesNewRoman", "Arial", "Helvetica-BoldOblique",
                "NotCourier-Bold", "CourierNew", "HelveticaNeue", "TIMES-ROMAN", "helvetica"};
        for (String n : names) {
            row("std14", n, String.valueOf(new FontInfo(n, "Type1", false).isStandard14()));
        }
        row("SECTION", "FontName.fromName");
        String[] fnames = {"Helvetica", "helvetica", "Helvetica ", "Arial", "NoSuchFamilyXYZ",
                "Times-Roman", "TimesNewRoman", "Courier-BoldOblique", "", null, "ZapfDingbats"};
        for (String n : fnames) {
            try { row("fontname", esc(n), FontName.fromName(n).fontName()); }
            catch (Throwable t) { row("fontname", esc(n), "THREW:" + t.getClass().getSimpleName()); }
        }
        row("SECTION", "FontType.fromName");
        for (String n : new String[] {"TrueType", "truetype", "CFF", "CFF2", "Type1", "Type 1", "CIDFontType2", null}) {
            row("fonttype", esc(n), FontType.fromName(n).displayName());
        }

        Path resDir = Path.of("src/test/resources");
        Path caseDir = Path.of(System.getProperty("user.dir")).resolve("../subagents/jp20-fontapi/cases");
        List<Path> pdfs = new ArrayList<>();
        try (Stream<Path> s = Files.walk(resDir)) {
            s.filter(p -> p.toString().endsWith(".pdf")).sorted().forEach(pdfs::add);
        }
        List<Path> crafted = new ArrayList<>();
        if (Files.isDirectory(caseDir)) {
            try (Stream<Path> s = Files.list(caseDir)) { s.filter(p -> p.toString().endsWith(".pdf")).sorted().forEach(crafted::add); }
        }
        row("SECTION", "corpus", "resourcePdfs=" + pdfs.size(), "crafted=" + crafted.size());
        for (Path p : pdfs) sweep("res", p);
        for (Path p : crafted) sweep("case", p);

        byte[] std14 = Files.readAllBytes(caseDir.resolve("std14.pdf"));
        String beforeText = textOf(std14);
        byte[] beforeRender = render0(std14);
        try {
            PdfFontEmbedder.Result r = PdfFontEmbedder.embedMissing(std14);
            row("embedMissing.std14", "embedded=" + r.embedded(), "unresolved=" + r.unresolved(),
                    "statuses=" + r.statuses(), "outLen=" + r.pdf().length, "inLen=" + std14.length,
                    "outIsInput=" + Arrays.equals(r.pdf(), std14));
            String afterText = textOf(r.pdf());
            byte[] afterRender = render0(r.pdf());
            double[] d = diffStats(beforeRender, afterRender);
            row("embedMissing.std14.proof", "textEqual=" + beforeText.equals(afterText),
                    "textBefore=" + esc(beforeText), "textAfter=" + esc(afterText),
                    "renderBytesCompared=" + (long) d[0], "renderDiffBytes=" + (long) d[1],
                    "renderDiffPct=" + (d[0] == 0 ? -1 : 100.0 * d[1] / d[0]),
                    "renderMeanAbsDiff=" + d[2]);
            try (PdfDocument doc = PdfDocument.open(r.pdf())) {
                for (PdfFontAuditor.FontInfo fi : PdfFontAuditor.auditAll(doc).fonts()) {
                    row("embedMissing.std14.afterAuditAll", fi.baseName(), "emb=" + fi.embedded(),
                            "flags=" + fi.flags(), "weight=" + fi.weight(), "size=" + fi.fontDataSize(),
                            "pages=" + fi.pages(), "family=" + esc(fi.familyName()));
                }
                for (PdfFontAuditor.FontResource fr : PdfFontAuditor.inventory(doc)) {
                    row("embedMissing.std14.afterInventory", fr.baseName(), fr.subtype(), "emb=" + fr.embedded(),
                            "enc=" + fr.encoding(), "pages=" + fr.pages(), "obj=" + fr.object());
                }
            }
            Files.write(Path.of(outPath().toString().replace("probe.tsv", "std14-embedded.pdf")), r.pdf());
        } catch (Throwable t) {
            row("embedMissing.std14", "THREW", esc(t.toString()));
        }

        byte[] missing = Files.readAllBytes(caseDir.resolve("missing.pdf"));
        try {
            PdfFontEmbedder.Result r = PdfFontEmbedder.embedMissing(missing);
            row("embedMissing.missing", "embedded=" + r.embedded(), "unresolved=" + r.unresolved(),
                    "statuses=" + r.statuses(), "outIsInput=" + Arrays.equals(r.pdf(), missing),
                    "diagnose=" + PdfFontEmbedder.diagnose("NoSuchFamilyXYZ"));
        } catch (Throwable t) { row("embedMissing.missing", "THREW", esc(t.toString())); }

        Path arialPath = Path.of("/System/Library/Fonts/Supplemental/Arial.ttf");
        if (Files.exists(arialPath)) {
            byte[] arial = Files.readAllBytes(arialPath);
            var cls = FontNormalizer.classify(arial);
            row("classify.arial", cls.toString());
            String txt = "Embedded Arial";
            int[] cps = txt.codePoints().distinct().toArray();
            for (boolean rg : new boolean[] {true, false}) {
                try {
                    byte[] sub = FontNormalizer.subset(arial, cps, rg);
                    var sc = FontNormalizer.classify(sub);
                    row("subset.arial", "retainGids=" + rg, "inBytes=" + arial.length, "outBytes=" + sub.length,
                            "pct=" + (100.0 * sub.length / arial.length), "classify=" + sc,
                            "coversKept='A'=" + stirling.software.jpdfium.panama.FontLib.coversText(sub, new int[] {'A'})[0],
                            "coversDropped='Z'=" + stirling.software.jpdfium.panama.FontLib.coversText(sub, new int[] {'Z'})[0]);
                    if (!rg) {
                        try {
                            byte[] out = PdfFontEmbedder.embed(std14, Map.of("Helvetica", sub));
                            String at = textOf(out);
                            byte[] ar = render0(out);
                            double[] d = diffStats(beforeRender, ar);
                            row("embedSubset.nonretain", "textEqual=" + beforeText.equals(at),
                                    "textAfter=" + esc(at), "renderDiffPct=" + (d[0] == 0 ? -1 : 100.0 * d[1] / d[0]),
                                    "renderMeanAbsDiff=" + d[2], "outLen=" + out.length);
                        } catch (Throwable t) { row("embedSubset.nonretain", "THREW", esc(t.toString())); }
                    }
                } catch (Throwable t) { row("subset.arial", "retainGids=" + rg, "THREW", esc(t.toString())); }
            }
        }
        try { row("classify.garbage", FontNormalizer.classify("NOTAFONT12".getBytes()).toString()); }
        catch (Throwable t) { row("classify.garbage", "THREW", t.getClass().getSimpleName() + ":" + esc(String.valueOf(t.getMessage()))); }
        try { row("classify.null", FontNormalizer.classify(null).toString()); }
        catch (Throwable t) { row("classify.null", "THREW", t.getClass().getSimpleName() + ":" + esc(String.valueOf(t.getMessage()))); }
        try {
            byte[] arial = Files.readAllBytes(arialPath);
            byte[] sub = FontNormalizer.subset(arial, new int[0], false);
            row("subset.emptyCps", "outBytes=" + sub.length);
        } catch (Throwable t) { row("subset.emptyCps", "THREW", t.getClass().getSimpleName() + ":" + esc(String.valueOf(t.getMessage()))); }

        try {
            byte[] arial = Files.readAllBytes(arialPath);
            int id = EmbedPdfFonts.registerMemFont(null, 0, -1, arial);
            row("register", "id=" + id, "family=" + EmbedPdfFonts.familyName(id),
                    "weight=" + EmbedPdfFonts.weight(id), "italic=" + EmbedPdfFonts.isItalic(id),
                    "instanced=" + EmbedPdfFonts.isInstanced(id), "perm=" + EmbedPdfFonts.embeddingPermission(id),
                    "editAuth=" + EmbedPdfFonts.isEditingAuthorized(id),
                    "unknownIdPerm=" + EmbedPdfFonts.embeddingPermission(999999),
                    "unknownFamily=" + EmbedPdfFonts.familyName(999999));
            EmbedPdfFonts.addFallbackFont(id);
            EmbedPdfFonts.clearFallbackFonts();
            EmbedPdfFonts.clearRegisteredFonts();
            row("register.afterClear", "unknownPermNow=" + EmbedPdfFonts.embeddingPermission(id));
        } catch (Throwable t) { row("register", "THREW", esc(t.toString())); }

        Path out = outPath();
        Files.createDirectories(out.getParent());
        Files.writeString(out, String.join("\n", LINES) + "\n");
        System.out.println("JP20 probe rows=" + LINES.size() + " -> " + out);
    }

    static void sweep(String kind, Path p) {
        String rel = kind + ":" + (kind.equals("case") ? p.getFileName().toString()
                : Path.of("src/test/resources").relativize(p).toString());
        byte[] bytes;
        try { bytes = Files.readAllBytes(p); } catch (Throwable t) { row("sweep", rel, "READERR", esc(t.toString())); return; }
        try (PdfDocument doc = PdfDocument.open(bytes)) {
            try {
                var rep = PdfFontAuditor.audit(doc);
                for (var fi : rep.fonts()) {
                    row("audit", rel, fi.baseName(), "fam=" + esc(fi.familyName()), "emb=" + fi.embedded(),
                            "w=" + fi.weight(), "flags=" + fi.flags(), "ia=" + fi.italicAngle(),
                            "size=" + fi.fontDataSize(), "pages=" + fi.pages());
                }
            } catch (Throwable t) { row("audit", rel, "THREW", esc(t.toString())); }
            try {
                for (var fr : PdfFontAuditor.inventory(doc)) {
                    row("inventory", rel, fr.baseName(), "sub=" + fr.subtype(), "emb=" + fr.embedded(),
                            "desc=" + fr.hasDescriptor(), "cid=" + fr.cid(), "cidKnown=" + fr.cidKnown(),
                            "touni=" + fr.hasToUnicode(), "enc=" + fr.encoding(), "gid=" + fr.cidToGidMap(),
                            "pages=" + fr.pages(), "obj=" + fr.object(), "resOnly=" + fr.resourceOnly());
                }
            } catch (Throwable t) { row("inventory", rel, "THREW", esc(t.toString())); }
            try {
                var rep = PdfFontAuditor.auditAll(doc);
                for (var fi : rep.fonts()) {
                    row("auditAll", rel, fi.baseName(), "fam=" + esc(fi.familyName()), "emb=" + fi.embedded(),
                            "w=" + fi.weight(), "flags=" + fi.flags(), "size=" + fi.fontDataSize(), "pages=" + fi.pages());
                }
            } catch (Throwable t) { row("auditAll", rel, "THREW", esc(t.toString())); }
        } catch (Throwable t) {
            row("open", rel, "THREW", t.getClass().getSimpleName() + ":" + esc(String.valueOf(t.getMessage())));
        }
    }
}
