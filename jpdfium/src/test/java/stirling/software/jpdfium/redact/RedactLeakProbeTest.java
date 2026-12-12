package stirling.software.jpdfium.redact;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.model.Rect;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** JP20 redaction-proof probe (subagents/jp20-redact) */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class RedactLeakProbeTest {

    private static final int BLACK = 0xFF000000;

    private record Row(String pdf, String canary, String channel, String word,
                       float x, float y, float w, float h, String keeper) {
        Rect rect() { return new Rect(x, y, w, h); }
    }

    private Path corpusDir() {
        return Path.of(System.getProperty("jp20.corpus",
                "../subagents/jp20-redact/corpus")).toAbsolutePath().normalize();
    }

    private Path outDir() {
        Path p = Path.of(System.getProperty("jp20.out",
                "../subagents/jp20-redact/out")).toAbsolutePath().normalize();
        return p;
    }

    private List<Row> rows() throws Exception {
        Path tsv = corpusDir().getParent().resolve("canaries.tsv");
        List<Row> out = new ArrayList<>();
        List<String> lines = Files.readAllLines(tsv, StandardCharsets.UTF_8);
        for (int i = 1; i < lines.size(); i++) {
            String[] p = lines.get(i).split("\t");
            String[] r = p[4].split(",");
            out.add(new Row(p[0], p[1], p[2], p[3],
                    Float.parseFloat(r[0]), Float.parseFloat(r[1]),
                    Float.parseFloat(r[2]), Float.parseFloat(r[3]), p[5]));
        }
        return out;
    }

    private String extractAll(byte[] pdfBytes) {
        StringBuilder sb = new StringBuilder();
        try (PdfDocument doc = PdfDocument.open(pdfBytes)) {
            for (int i = 0; i < doc.pageCount(); i++) {
                try (PdfPage page = doc.page(i)) {
                    sb.append(page.extractText()).append('\n');
                }
            }
        }
        return sb.toString();
    }

    private String metaAll(byte[] pdfBytes) {
        StringBuilder sb = new StringBuilder();
        try (PdfDocument doc = PdfDocument.open(pdfBytes)) {
            doc.metadata().forEach((k, v) -> sb.append(k).append('=').append(v).append('\n'));
        }
        return sb.toString();
    }

    private String renderRegionStats(byte[] pdfBytes, Row row) {
        try (PdfDocument doc = PdfDocument.open(pdfBytes);
             PdfPage page = doc.page(0)) {
            BufferedImage img = page.renderImage(72);
            int pageH = 792;
            int x0 = Math.max(0, (int) row.x());
            int x1 = Math.min(img.getWidth(), (int) (row.x() + row.w()));
            int y1 = Math.min(img.getHeight(), pageH - (int) row.y());
            int y0 = Math.max(0, pageH - (int) (row.y() + row.h()));
            long total = 0, black = 0, white = 0;
            for (int yy = y0; yy < y1; yy++) {
                for (int xx = x0; xx < x1; xx++) {
                    int rgb = img.getRGB(xx, yy) & 0xFFFFFF;
                    total++;
                    if (rgb == 0) black++;
                    if (rgb == 0xFFFFFF) white++;
                }
            }
            if (total == 0) return "render=empty";
            return "renderBlack=" + black + "/" + total + " renderWhite=" + white;
        } catch (Throwable t) {
            return "renderERR=" + t.getClass().getSimpleName();
        }
    }

    private void emit(List<String> tsv, String pdf, String op, Row row, String phase,
                      String text, String note) {
        emit(tsv, pdf, op, row, phase, text, "", note);
    }

    private void emit(List<String> tsv, String pdf, String op, Row row, String phase,
                      String text, String meta, String note) {
        int hit = text != null && text.contains(row.canary()) ? 1 : 0;
        int keeper = text != null && text.contains(row.keeper()) ? 1 : 0;
        int metaHit = meta != null && meta.contains(row.canary()) ? 1 : 0;
        tsv.add(String.join("\t", pdf, op, phase, row.canary(), row.channel(),
                Integer.toString(hit), Integer.toString(keeper),
                Integer.toString(metaHit),
                sanitize(note)));
    }

    private static String sanitize(String s) {
        if (s == null) return "";
        return s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    private interface Op {
        byte[] run(PdfDocument doc, Row row, StringBuilder note) throws Exception;
    }

    private byte[] saveDefault(PdfDocument doc, boolean sanitize, StringBuilder note) {
        if (sanitize) {
            doc.setSanitizeOnSave(true);
        }
        byte[] out = doc.saveBytes();
        if (sanitize) {
            note.append(" report=").append(doc.sanitizeReport());
        }
        return out;
    }

    private void runOp(List<String> tsv, Row row, List<Row> samePdf, String op,
                       Op body) {
        Path in = corpusDir().resolve(row.pdf());
        StringBuilder note = new StringBuilder();
        byte[] outBytes = null;
        try {
            byte[] inBytes = Files.readAllBytes(in);
            try (PdfDocument doc = PdfDocument.open(inBytes)) {
                outBytes = body.run(doc, row, note);
            }
        } catch (Throwable t) {
            note.append(" EX=").append(t.getClass().getName()).append(":")
                    .append(String.valueOf(t.getMessage()));
        }
        String base = row.pdf().replaceAll("\\.pdf$", "");
        if (outBytes != null) {
            try {
                Files.createDirectories(outDir());
                Files.write(outDir().resolve(base + "__" + op + ".pdf"), outBytes);
                note.append(" bytes=").append(outBytes.length);
            } catch (Throwable t) {
                note.append(" writeEX=").append(t);
            }
            String text;
            String meta = "";
            try {
                text = extractAll(outBytes);
                meta = metaAll(outBytes);
            } catch (Throwable t) {
                text = "";
                note.append(" reopenEX=").append(t.getClass().getSimpleName());
            }
            for (Row r : samePdf) {
                emit(tsv, row.pdf(), op, r, "after", text, meta, note.toString());
            }
            if (row.pdf().startsWith("18_")) {
                tsv.add(row.pdf() + "\t" + op + "\t" + "render-stats\t" + row.canary()
                        + "\timage-render\t-\t-\t-\t" + renderRegionStats(outBytes, row)
                        + " " + sanitize(note.toString()));
            }
        } else {
            for (Row r : samePdf) {
                emit(tsv, row.pdf(), op, r, "after", null, note.toString());
            }
        }
    }

    @Test
    void probe() throws Exception {
        Files.createDirectories(outDir());
        List<Row> all = rows();
        Map<String, List<Row>> byPdf = new LinkedHashMap<>();
        for (Row r : all) {
            byPdf.computeIfAbsent(r.pdf(), k -> new ArrayList<>()).add(r);
        }
        List<String> tsv = new ArrayList<>();
        tsv.add("pdf\top\tphase\tcanary\tchannel\textractHit\tkeeperHit\tmetaHit\tnote");
        StringBuilder beforeDump = new StringBuilder();

        for (Map.Entry<String, List<Row>> e : byPdf.entrySet()) {
            String pdf = e.getKey();
            List<Row> same = e.getValue();
            Row row = same.get(0);

            {
                byte[] inBytes = Files.readAllBytes(corpusDir().resolve(pdf));
                String text = extractAll(inBytes);
                String meta = metaAll(inBytes);
                beforeDump.append("=== ").append(pdf).append("\n--- pageText ---\n")
                        .append(text).append("--- meta ---\n").append(meta);
                for (Row r : same) {
                    emit(tsv, pdf, "before", r, "before", text, meta, "");
                }
                if (pdf.startsWith("18_")) {
                    tsv.add(pdf + "\tbefore\trender-stats\t" + row.canary()
                            + "\timage-render\t-\t-\t-\t" + renderRegionStats(inBytes, row));
                }
            }

            runOp(tsv, row, same, "region_default", (doc, r, note) -> {
                try (PdfPage p = doc.page(0)) { p.redactRegion(r.rect(), BLACK, true); }
                return saveDefault(doc, false, note);
            });
            runOp(tsv, row, same, "region_sanitize", (doc, r, note) -> {
                try (PdfPage p = doc.page(0)) { p.redactRegion(r.rect(), BLACK, true); }
                return saveDefault(doc, true, note);
            });
            runOp(tsv, row, same, "words_default", (doc, r, note) -> {
                try (PdfPage p = doc.page(0)) {
                    int n = p.redactWordsEx(new String[]{r.word()}, BLACK, 0f,
                            false, false, true, false);
                    note.append(" matches=").append(n);
                }
                return saveDefault(doc, false, note);
            });
            runOp(tsv, row, same, "words_sanitize", (doc, r, note) -> {
                try (PdfPage p = doc.page(0)) {
                    int n = p.redactWordsEx(new String[]{r.word()}, BLACK, 0f,
                            false, false, true, false);
                    note.append(" matches=").append(n);
                }
                return saveDefault(doc, true, note);
            });
            runOp(tsv, row, same, "pattern_default", (doc, r, note) -> {
                try (PdfPage p = doc.page(0)) {
                    p.redactPattern(java.util.regex.Pattern.quote(r.word()), BLACK);
                }
                return saveDefault(doc, false, note);
            });
            runOp(tsv, row, same, "markcommit_default", (doc, r, note) -> {
                try (PdfPage p = doc.page(0)) {
                    int idx = p.markRedactRegion(r.rect(), BLACK);
                    note.append(" markIdx=").append(idx);
                    int committed = p.commitRedactions(BLACK, true);
                    note.append(" committed=").append(committed);
                }
                return saveDefault(doc, false, note);
            });
            runOp(tsv, row, same, "apply_default", (doc, r, note) -> {
                try (PdfPage p = doc.page(0)) {
                    p.markRedactRegion(r.rect(), BLACK);
                    boolean applied = p.applyRedactions();
                    note.append(" applied=").append(applied);
                }
                return saveDefault(doc, false, note);
            });
            runOp(tsv, row, same, "inrect_default", (doc, r, note) -> {
                boolean ok;
                try (PdfPage p = doc.page(0)) {
                    ok = p.redactInRect(r.rect());
                }
                note.append(" ok=").append(ok);
                return saveDefault(doc, false, note);
            });

            runOp(tsv, row, same, "inc_words", (doc, r, note) -> {
                try (PdfPage p = doc.page(0)) {
                    p.redactWordsEx(new String[]{r.word()}, BLACK, 0f, false, false, true, false);
                }
                byte[] out = doc.saveBytesIncremental();
                note.append(" ALLOWED");
                return out;
            });
            runOp(tsv, row, same, "inc_region", (doc, r, note) -> {
                try (PdfPage p = doc.page(0)) { p.redactRegion(r.rect(), BLACK, true); }
                byte[] out = doc.saveBytesIncremental();
                note.append(" ALLOWED");
                return out;
            });
            runOp(tsv, row, same, "inc_pattern", (doc, r, note) -> {
                try (PdfPage p = doc.page(0)) {
                    p.redactPattern(java.util.regex.Pattern.quote(r.word()), BLACK);
                }
                byte[] out = doc.saveBytesIncremental();
                note.append(" ALLOWED");
                return out;
            });
            runOp(tsv, row, same, "inc_markcommit", (doc, r, note) -> {
                try (PdfPage p = doc.page(0)) {
                    p.markRedactRegion(r.rect(), BLACK);
                    p.commitRedactions(BLACK, true);
                }
                byte[] out = doc.saveBytesIncremental();
                note.append(" ALLOWED");
                return out;
            });
            runOp(tsv, row, same, "inc_apply", (doc, r, note) -> {
                try (PdfPage p = doc.page(0)) {
                    p.markRedactRegion(r.rect(), BLACK);
                    p.applyRedactions();
                }
                byte[] out = doc.saveBytesIncremental();
                note.append(" ALLOWED");
                return out;
            });
            runOp(tsv, row, same, "inc_inrect", (doc, r, note) -> {
                try (PdfPage p = doc.page(0)) { p.redactInRect(r.rect()); }
                byte[] out = doc.saveBytesIncremental();
                note.append(" ALLOWED");
                return out;
            });
            if (pdf.startsWith("21_")) {
                runOp(tsv, row, same, "apply_preexisting_default", (doc, r, note) -> {
                    try (PdfPage p = doc.page(0)) {
                        boolean applied = p.applyRedactions();
                        note.append(" applied=").append(applied);
                    }
                    return saveDefault(doc, false, note);
                });
                runOp(tsv, row, same, "apply_preexisting_sanitize", (doc, r, note) -> {
                    try (PdfPage p = doc.page(0)) {
                        boolean applied = p.applyRedactions();
                        note.append(" applied=").append(applied);
                    }
                    return saveDefault(doc, true, note);
                });
                runOp(tsv, row, same, "inc_apply_preexisting", (doc, r, note) -> {
                    try (PdfPage p = doc.page(0)) {
                        p.applyRedactions();
                    }
                    byte[] out = doc.saveBytesIncremental();
                    note.append(" ALLOWED");
                    return out;
                });
            }
            if (pdf.startsWith("01_")) {
                runOp(tsv, row, same, "inc_none_control", (doc, r, note) -> {
                    byte[] out = doc.saveBytesIncremental();
                    note.append(" ALLOWED");
                    return out;
                });
            }

            runOp(tsv, row, same, "pdfredactor_meta_sanitize", (doc, r, note) -> {
                RedactOptions opts = RedactOptions.builder()
                        .addWord(r.word())
                        .redactMetadata(true)
                        .sanitizeStructure(true)
                        .boxColor(BLACK)
                        .build();
                RedactResult result = PdfRedactor.redact(doc, opts);
                note.append(" total=").append(result.totalRedactions());
                byte[] out = doc.saveBytes();
                note.append(" report=").append(doc.sanitizeReport());
                return out;
            });
            runOp(tsv, row, same, "pdfredactor_incremental", (doc, r, note) -> {
                RedactOptions opts = RedactOptions.builder()
                        .addWord(r.word())
                        .incrementalSave(true)
                        .boxColor(BLACK)
                        .build();
                RedactResult result = PdfRedactor.redact(doc, opts);
                byte[] out = result.saveBytes();
                note.append(" ALLOWED total=").append(result.totalRedactions());
                return out;
            });
        }

        Files.write(outDir().resolve("before.txt"), beforeDump.toString().getBytes(StandardCharsets.UTF_8));
        Path probe = outDir().resolve("probe.tsv");
        Files.write(probe, tsv, StandardCharsets.UTF_8);
        System.out.println("wrote " + probe + " rows=" + tsv.size());
    }
}
