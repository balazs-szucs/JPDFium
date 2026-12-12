package stirling.software.jpdfium.redact;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class RedactApplyIncrementalProbeTest {

    @Test
    void probe() throws Exception {
        Path corpus = Path.of(System.getProperty("jp20.corpus",
                "../subagents/jp20-redact/corpus")).toAbsolutePath().normalize();
        Path out = Path.of(System.getProperty("jp20.out",
                "../subagents/jp20-redact/out")).toAbsolutePath().normalize();
        Files.createDirectories(out);
        List<String> lines = new ArrayList<>();
        Path in = corpus.resolve("21_preexisting_redact.pdf");
        byte[] inBytes = Files.readAllBytes(in);
        lines.add("input bytes=" + inBytes.length);

        try (PdfDocument doc = PdfDocument.open(in)) {
            try (PdfPage p = doc.page(0)) {
                boolean applied = p.applyRedactions();
                lines.add("A applied=" + applied);
            }
            try {
                byte[] inc = doc.saveBytesIncremental();
                Files.write(out.resolve("21_preexisting_redact__inc_apply_fileopen.pdf"), inc);
                lines.add("A incremental=ALLOWED bytes=" + inc.length);
            } catch (Throwable t) {
                lines.add("A incremental=REFUSED " + t.getClass().getName());
            }
            try {
                byte[] full = doc.saveBytes();
                Files.write(out.resolve("21_preexisting_redact__apply_fileopen_full.pdf"), full);
                lines.add("A full=OK bytes=" + full.length);
            } catch (Throwable t) {
                lines.add("A full=REFUSED " + t.getClass().getName());
            }
        }

        try (PdfDocument doc = PdfDocument.open(in)) {
            try (PdfPage p = doc.page(0)) {
                int removed = p.applyRedaction(0);
                lines.add("B applyRedaction removed=" + removed);
            }
            try {
                byte[] inc = doc.saveBytesIncremental();
                Files.write(out.resolve("21_preexisting_redact__inc_apply1_fileopen.pdf"), inc);
                lines.add("B incremental=ALLOWED bytes=" + inc.length);
            } catch (Throwable t) {
                lines.add("B incremental=REFUSED " + t.getClass().getName());
            }
        }

        try (PdfDocument doc = PdfDocument.open(in)) {
            try {
                byte[] inc = doc.saveBytesIncremental();
                lines.add("C control incremental=ALLOWED bytes=" + inc.length);
            } catch (Throwable t) {
                lines.add("C control incremental=REFUSED " + t.getClass().getName());
            }
        }

        try (PdfDocument doc = PdfDocument.open(in)) {
            try (PdfPage p = doc.page(0)) {
                int n = p.redactWordsEx(new String[]{"JP20PREEXISTCANARY21"},
                        0xFF000000, 0f, false, false, true, false);
                lines.add("D matches=" + n);
            }
            try {
                byte[] inc = doc.saveBytesIncremental();
                Files.write(out.resolve("21_preexisting_redact__inc_words_fileopen.pdf"), inc);
                lines.add("D incremental=ALLOWED bytes=" + inc.length);
            } catch (Throwable t) {
                lines.add("D incremental=REFUSED " + t.getClass().getName());
            }
        }

        Files.write(out.resolve("probe2.tsv"),
                String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
        System.out.println(String.join("\n", lines));
    }
}
