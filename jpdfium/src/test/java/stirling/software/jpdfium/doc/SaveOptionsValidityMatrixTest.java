package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.model.PdfVersion;
import stirling.software.jpdfium.panama.EmbedPdfDocumentBindings;
import stirling.software.jpdfium.text.PdfTextExtractor;

/**
 * Save-options validity matrix (jp20): every save route x input class
 * (normal, damaged-but-openable, signed, encrypted-empty-user).
 *
 * <p>Each option either (a) produces output that reopens in JPDFium with the
 * same page count and text (and, for signed input, a signature whose
 * /ByteRange digest is unchanged), or (b) refuses. Silent production of an
 * invalid or signature-invalidating output fails this test.
 *
 * <p>Probe mode ({@code -Djpdfium.test.saveoptsProbe=true}, forwarded by the
 * integrationTest task) records the matrix to
 * {@code -Djpdfium.test.saveoptsOut=<dir>} without asserting, for before/after
 * evidence capture. External validators (qpdf --check, mutool) run over the
 * emitted files; see {@code subagents/jp20-saveopts/validate_matrix.py}.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class SaveOptionsValidityMatrixTest {

    @TempDir Path tempDir;

    private static Path resource(String path) throws Exception {
        URL url = SaveOptionsValidityMatrixTest.class.getResource(path);
        assertNotNull(url, path + " test resource missing");
        return Path.of(url.toURI());
    }

    private record Input(String name, Path file, String openPassword) {}

    private record Baseline(int pages, String textSha, String text, String sigDigest,
            int sigCount, String pdfVersion, boolean openable, String openError,
            boolean looksSigned, String coverSha) {}

    /** SHA-256 over the /ByteRange-covered bytes, or "" when no /ByteRange is present. */
    private static String coverSha(byte[] pdf) {
        String s = new String(pdf, java.nio.charset.StandardCharsets.ISO_8859_1);
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("/ByteRange\\s*\\[\\s*(\\d+)\\s+(\\d+)\\s+(\\d+)\\s+(\\d+)\\s*\\]")
                .matcher(s);
        if (!m.find()) return "";
        try {
            java.io.ByteArrayOutputStream covered = new java.io.ByteArrayOutputStream();
            for (int g = 1; g <= 3; g += 2) {
                long off = Long.parseLong(m.group(g));
                long len = Long.parseLong(m.group(g + 1));
                if (off < 0 || len < 0 || off + len > pdf.length) return "MALFORMED";
                covered.write(pdf, (int) off, (int) len);
            }
            return sha256(covered.toByteArray());
        } catch (RuntimeException e) {
            return "MALFORMED";
        }
    }

    private static String sha256(byte[] b) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(b));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String textOf(PdfDocument doc) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < doc.pageCount(); i++) {
            sb.append(PdfTextExtractor.extractPage(doc, i).plainText()).append('\f');
        }
        return sb.toString();
    }

    private static Baseline baseline(Input in) {
        try (PdfDocument doc = in.openPassword() == null
                ? PdfDocument.open(in.file())
                : PdfDocument.open(in.file(), in.openPassword())) {
            String text = textOf(doc);
            String sigDigest = "";
            int sigCount = doc.signatureCount();
            if (sigCount > 0) {
                try {
                    sigDigest = HexFormat.of().formatHex(doc.signatureDigest(0, 1));
                } catch (RuntimeException e) {
                    sigDigest = "ERR:" + e.getClass().getSimpleName();
                }
            }
            byte[] inBytes = Files.readAllBytes(in.file());
            return new Baseline(doc.pageCount(), sha256(text.getBytes(StandardCharsets.UTF_8)),
                    text, sigDigest, sigCount,
                    PdfVersionConverter.getVersion(doc.rawHandle()).toString(), true, "",
                    PdfCompressor.looksSignedByBytes(inBytes), coverSha(inBytes));
        } catch (RuntimeException | IOException e) {
            return new Baseline(-1, "", "", "", 0, "", false,
                    e.getClass().getSimpleName() + ": " + e.getMessage(), false, "");
        }
    }

    private record Reopen(boolean ok, int pages, String textSha, int sigCount,
            int sigCoverage, String sigDigest, String pdfVersion, String passwordUsed,
            String error, boolean looksSigned, String coverSha) {}

    private static Reopen reopen(Path file, boolean encryptOption, Baseline base) {
        String[] passwords = encryptOption
                ? new String[] {"user123", ""}
                : new String[] {"", "user123"};
        RuntimeException last = null;
        for (String pw : passwords) {
            try (PdfDocument doc = pw.isEmpty()
                    ? PdfDocument.open(file)
                    : PdfDocument.open(file, pw)) {
                String text = textOf(doc);
                int sigCount = doc.signatureCount();
                int coverage = -1;
                String sigDigest = "";
                if (sigCount > 0) {
                    try {
                        coverage = doc.signatureDetails(0).coverage();
                        sigDigest = HexFormat.of().formatHex(doc.signatureDigest(0, 1));
                    } catch (RuntimeException e) {
                        sigDigest = "ERR:" + e.getClass().getSimpleName();
                    }
                }
                byte[] outBytes = Files.readAllBytes(file);
                return new Reopen(true, doc.pageCount(),
                        sha256(text.getBytes(StandardCharsets.UTF_8)), sigCount, coverage,
                        sigDigest, PdfVersionConverter.getVersion(doc.rawHandle()).toString(),
                        pw.isEmpty() ? "(none)" : pw, "",
                        PdfCompressor.looksSignedByBytes(outBytes), coverSha(outBytes));
            } catch (RuntimeException | IOException e) {
                last = e instanceof RuntimeException re ? re : new RuntimeException(e);
            }
        }
        return new Reopen(false, -1, "", 0, -1, "", "", "",
                last == null ? "?" : last.getClass().getSimpleName() + ": " + last.getMessage(),
                false, "");
    }

    private interface OptionBody {
        Path run(Input in, PdfDocument doc, Path out) throws Exception;
    }

    private record Row(String input, String option, String status, String outFile,
            long outBytes, boolean reopenOk, int pages, boolean pagesEqual, boolean textEqual,
            int sigCount, int sigCoverage, boolean sigPreserved, String pdfVersion,
            boolean looksSigned, String coverSha, String error) {
        String tsv() {
            return String.join("\t", input, option, status, outFile, Long.toString(outBytes),
                    Boolean.toString(reopenOk), Integer.toString(pages),
                    Boolean.toString(pagesEqual), Boolean.toString(textEqual),
                    Integer.toString(sigCount), Integer.toString(sigCoverage),
                    Boolean.toString(sigPreserved), pdfVersion,
                    Boolean.toString(looksSigned), coverSha,
                    error.replace('\t', ' ').replace('\n', ' '));
        }
    }

    @Test
    void saveOptionsValidityMatrix() throws Exception {
        boolean probe = Boolean.getBoolean("jpdfium.test.saveoptsProbe");
        String outDirProp = System.getProperty("jpdfium.test.saveoptsOut");
        Path work = outDirProp == null || outDirProp.isEmpty()
                ? tempDir.resolve("matrix")
                : Path.of(outDirProp);
        Files.createDirectories(work);
        Path inputsDir = work.resolve("inputs");
        Files.createDirectories(inputsDir);

        // Encrypted-empty-user fixture: AES-256, empty user password.
        byte[] normalBytes = Files.readAllBytes(resource("/pdfs/general/basic-text.pdf"));
        assumeTrue(PdfSecurity.isSupported(), "qpdf encrypt backend required for fixture");
        byte[] encBytes = PdfSecurity.encryptBytes(normalBytes, "", "owner-secret",
                PdfSecurity.PERM_ALL, 256);
        assertNotNull(encBytes, "encrypted fixture must build");
        Path encFile = inputsDir.resolve("encrypted-empty-user.pdf");
        Files.write(encFile, encBytes);

        List<Input> inputs = List.of(
                new Input("normal", resource("/pdfs/general/basic-text.pdf"), null),
                new Input("damaged", resource("/pdfs/external/cabinet/corruptionOneByteMissing.pdf"), null),
                new Input("signed", resource("/pdfs/general/irs_f1040.pdf"), null),
                new Input("encrypted-empty-user", encFile, ""));

        Map<String, Baseline> baselines = new LinkedHashMap<>();
        for (Input in : inputs) {
            Files.copy(in.file(), inputsDir.resolve(in.name() + ".pdf"),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            baselines.put(in.name(), baseline(in));
        }

        Map<String, OptionBody> options = new LinkedHashMap<>();
        options.put("full-saveBytes", (in, doc, out) -> {
            Files.write(out, doc.saveBytes());
            return out;
        });
        options.put("full-saveTo", (in, doc, out) -> {
            doc.saveTo(out);
            return out;
        });
        options.put("incremental", (in, doc, out) -> {
            Files.write(out, doc.saveBytesIncremental());
            return out;
        });
        options.put("linearize", (in, doc, out) -> {
            PdfLinearizer.linearize(in.file(), out);
            return out;
        });
        options.put("objstm-generate", (in, doc, out) -> {
            byte[] r = PdfOptimizer.optimize(Files.readAllBytes(in.file()), 0,
                    PdfOptimizer.DEFAULT, PdfOptimizer.OBJECT_STREAMS_GENERATE,
                    PdfOptimizer.STREAM_DATA_PRESERVE, PdfOptimizer.DEFAULT);
            if (r == null) throw new IOException("optimize returned null");
            Files.write(out, r);
            return out;
        });
        options.put("compress-streams", (in, doc, out) -> {
            byte[] r = PdfOptimizer.compress(Files.readAllBytes(in.file()),
                    PdfOptimizer.DEFAULT, false, false);
            if (r == null) throw new IOException("compress returned null");
            Files.write(out, r);
            return out;
        });
        options.put("objstm-disable-uncompress", (in, doc, out) -> {
            byte[] r = PdfOptimizer.optimize(Files.readAllBytes(in.file()), 0,
                    PdfOptimizer.DEFAULT, PdfOptimizer.OBJECT_STREAMS_DISABLE,
                    PdfOptimizer.STREAM_DATA_UNCOMPRESS, PdfOptimizer.DEFAULT);
            if (r == null) throw new IOException("optimize returned null");
            Files.write(out, r);
            return out;
        });
        options.put("encrypt-on-save-pdfium", (in, doc, out) -> {
            long perms = EmbedPdfDocumentBindings.EPDF_PERM_PRINT
                    | EmbedPdfDocumentBindings.EPDF_PERM_COPY
                    | EmbedPdfDocumentBindings.EPDF_PERM_PRINT_HIGH;
            PdfEncryption.setEncryption(doc.rawHandle(), "user123", "owner123", perms);
            Files.write(out, doc.saveBytes());
            return out;
        });
        options.put("encrypt-qpdf-file", (in, doc, out) -> {
            PdfSecurity.encrypt(in.file(), out, "user123", "owner123",
                    PdfSecurity.PERM_ALL, 256);
            return out;
        });
        options.put("version-1.4", (in, doc, out) -> {
            PdfVersionConverter.saveWithVersion(doc.rawHandle(), PdfVersion.V1_4, out);
            return out;
        });
        options.put("version-2.0", (in, doc, out) -> {
            PdfVersionConverter.saveWithVersion(doc.rawHandle(), PdfVersion.V2_0, out);
            return out;
        });
        options.put("version-force-qpdf-1.4", (in, doc, out) -> {
            if (!PdfVersionConverter.forceVersion(in.file(), out, PdfVersion.V1_4)) {
                throw new IOException("forceVersion returned false");
            }
            return out;
        });

        List<Row> rows = new ArrayList<>();
        List<String> failures = new ArrayList<>();

        for (Input in : inputs) {
            Baseline base = baselines.get(in.name());
            rows.add(new Row(in.name(), "INPUT", base.openable() ? "ok" : "open-fail",
                    in.name() + ".pdf", Files.size(in.file()), base.openable(), base.pages(),
                    true, true, base.sigCount(), -1, true, base.pdfVersion(),
                    base.looksSigned(), base.coverSha(), base.openError()));
            if (!base.openable()) {
                continue;
            }
            for (Map.Entry<String, OptionBody> e : options.entrySet()) {
                String option = e.getKey();
                boolean encryptOption = option.startsWith("encrypt");
                Path out = work.resolve(in.name() + "__" + option + ".pdf");
                try (PdfDocument doc = in.openPassword() == null
                        ? PdfDocument.open(in.file())
                        : PdfDocument.open(in.file(), in.openPassword())) {
                    e.getValue().run(in, doc, out);
                } catch (RuntimeException | IOException ex) {
                    rows.add(new Row(in.name(), option, "refused", out.getFileName().toString(),
                            Files.exists(out) ? Files.size(out) : 0, false, -1, false, false,
                            0, -1, false, "", false, "",
                            ex.getClass().getSimpleName() + ": " + ex.getMessage()));
                    if (Files.exists(out) && Files.size(out) > 0) {
                        failures.add(in.name() + "/" + option
                                + ": refused but left partial output ("
                                + Files.size(out) + " bytes)");
                    }
                    continue;
                }
                long size = Files.size(out);
                Reopen r = reopen(out, encryptOption, base);
                boolean pagesEqual = r.ok() && r.pages() == base.pages();
                boolean textEqual = r.ok() && r.textSha().equals(base.textSha());
                boolean sigPreserved = !base.looksSigned()
                        || (r.looksSigned() && r.coverSha().equals(base.coverSha())
                                && !base.coverSha().isEmpty());
                rows.add(new Row(in.name(), option, "ok", out.getFileName().toString(), size,
                        r.ok(), r.pages(), pagesEqual, textEqual, r.sigCount(), r.sigCoverage(),
                        sigPreserved, r.pdfVersion(), r.looksSigned(), r.coverSha(), r.error()));
                if (!r.ok()) {
                    failures.add(in.name() + "/" + option + ": produced output that does not reopen: "
                            + r.error());
                } else if (!pagesEqual || !textEqual) {
                    failures.add(in.name() + "/" + option
                            + ": reopen mismatch pagesEqual=" + pagesEqual
                            + " textEqual=" + textEqual);
                } else if (base.looksSigned() && !sigPreserved) {
                    failures.add(in.name() + "/" + option
                            + ": SILENT SIGNATURE INVALIDATION nativeSigCount=" + r.sigCount()
                            + " looksSigned=" + r.looksSigned() + " coverMatch="
                            + r.coverSha().equals(base.coverSha()));
                }
                if (size == 0) {
                    failures.add(in.name() + "/" + option + ": zero-byte output");
                }
            }

            // Successive incrementals with an edit between revisions.
            rows.addAll(successiveIncrementals(in, base, work, failures));
        }

        StringBuilder tsv = new StringBuilder(
                "input\toption\tstatus\toutFile\toutBytes\treopenOk\tpages\tpagesEqual\ttextEqual\tsigCount\tsigCoverage\tsigPreserved\tpdfVersion\tlooksSigned\tcoverSha\terror\n");
        for (Row r : rows) {
            tsv.append(r.tsv()).append('\n');
        }
        Path matrix = work.resolve("matrix.tsv");
        Files.writeString(matrix, tsv.toString());
        System.out.println("[saveopts-matrix] wrote " + matrix + " rows=" + rows.size());

        if (!probe) {
            // Core routes must succeed on the normal input: refusal there is a regression,
            // not a safety verdict.
            for (String core : List.of("full-saveBytes", "incremental", "linearize",
                    "objstm-generate", "compress-streams")) {
                Row r = rows.stream()
                        .filter(x -> x.input().equals("normal") && x.option().equals(core))
                        .findFirst().orElse(null);
                assertNotNull(r, "missing normal/" + core + " row");
                assertEquals("ok", r.status(), "normal/" + core + " must succeed");
                assertTrue(r.pagesEqual() && r.textEqual(), "normal/" + core + " must reopen equal");
            }
            assertTrue(failures.isEmpty(),
                    "save-options validity failures:\n" + String.join("\n", failures));
        }
    }

    private List<Row> successiveIncrementals(Input in, Baseline base, Path work,
            List<String> failures) throws Exception {
        List<Row> rows = new ArrayList<>();
        String name = "incremental-x3-edited";
        Path out = work.resolve(in.name() + "__" + name + ".pdf");
        byte[] cur;
        try {
            try (PdfDocument doc = in.openPassword() == null
                    ? PdfDocument.open(in.file())
                    : PdfDocument.open(in.file(), in.openPassword())) {
                cur = doc.saveBytesIncremental();
            }
            // Revision 2: metadata edit, then incremental.
            byte[] rev2;
            try (PdfDocument doc = PdfDocument.open(cur)) {
                try (PdfPage page = doc.page(0)) {
                    PdfAnnotationBuilder.on(page.rawHandle()).type(AnnotationType.SQUARE)
                            .rect(72, 72, 144, 72).color(255, 0, 0).build();
                }
                rev2 = doc.saveBytesIncremental();
            }
            // Revision 3: metadata title edit on reopened rev2, incremental again.
            byte[] rev3;
            try (PdfDocument doc = PdfDocument.open(rev2)) {
                doc.setMetadata("Title", "jp20-rev3");
                rev3 = doc.saveBytesIncremental();
            }
            Files.write(out, rev3);
        } catch (RuntimeException ex) {
            rows.add(new Row(in.name(), name, "refused", out.getFileName().toString(),
                    Files.exists(out) ? Files.size(out) : 0, false, -1, false, false, 0, -1,
                    false, "", false, "",
                    ex.getClass().getSimpleName() + ": " + ex.getMessage()));
            return rows;
        }
        Reopen r = reopen(out, false, base);
        boolean pagesEqual = r.ok() && r.pages() == base.pages();
        // Text must still match: the edit adds an annotation, not page text.
        boolean textEqual = r.ok() && r.textSha().equals(base.textSha());
        boolean sigPreserved = !base.looksSigned()
                || (r.looksSigned() && r.coverSha().equals(base.coverSha())
                        && !base.coverSha().isEmpty());
        rows.add(new Row(in.name(), name, "ok", out.getFileName().toString(), Files.size(out),
                r.ok(), r.pages(), pagesEqual, textEqual, r.sigCount(), r.sigCoverage(),
                sigPreserved, r.pdfVersion(), r.looksSigned(), r.coverSha(), r.error()));
        if (!r.ok() || !pagesEqual || !textEqual) {
            failures.add(in.name() + "/" + name + ": successive incremental reopen mismatch");
        } else if (base.looksSigned() && !sigPreserved) {
            failures.add(in.name() + "/" + name + ": SILENT SIGNATURE INVALIDATION looksSigned="
                    + r.looksSigned() + " coverMatch=" + r.coverSha().equals(base.coverSha()));
        }
        return rows;
    }
}
