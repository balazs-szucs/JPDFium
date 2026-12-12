package stirling.software.jpdfium;

import java.util.Locale;
import java.util.zip.DeflaterOutputStream;
import stirling.software.jpdfium.doc.CompressOptions;
import stirling.software.jpdfium.doc.CompressPreset;
import stirling.software.jpdfium.doc.MetadataTag;
import stirling.software.jpdfium.doc.NUpLayout;
import stirling.software.jpdfium.doc.PdfAutoCrop;
import stirling.software.jpdfium.doc.PdfBackground;
import stirling.software.jpdfium.doc.PdfColorConverter;
import stirling.software.jpdfium.doc.PdfCompressor.CompressResultWithBytes;
import stirling.software.jpdfium.doc.PdfCompressor;
import stirling.software.jpdfium.doc.PdfDeskew;
import stirling.software.jpdfium.doc.PdfMerger;
import stirling.software.jpdfium.doc.PdfPageMirror;
import stirling.software.jpdfium.doc.PdfPageReorder;
import stirling.software.jpdfium.doc.PdfPageScaler.FitMode;
import stirling.software.jpdfium.doc.PdfPageScaler;
import stirling.software.jpdfium.doc.PdfPosterizer.PaperSize;
import stirling.software.jpdfium.doc.PdfRepair;
import stirling.software.jpdfium.doc.PdfSecurity;
import stirling.software.jpdfium.doc.PdfTocGenerator;
import stirling.software.jpdfium.doc.RepairResult;
import stirling.software.jpdfium.model.PageSize;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.model.RenderResult;
import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.panama.Pcre2Lib;
import stirling.software.jpdfium.panama.QpdfLib;
import stirling.software.jpdfium.panama.RustBridgeBindings;
import stirling.software.jpdfium.text.PageText;
import stirling.software.jpdfium.text.PdfTextExtractor;
import stirling.software.jpdfium.transform.PdfPageGeometry;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * Command-line interface for JPDFium, also compiled as a standalone GraalVM
 * native binary ({@code jpdfium <operation> <args...>}).
 *
 * <p>Operations are registered in {@link #OPS} and {@link #printHelp(java.io.PrintStream)} is
 * generated from the same table, so help can never drift from the dispatch.
 *
 * <p>Exit codes: 0 success, 1 processing failure, 2 usage error, 70 fatal VM
 * error. {@code help} and unknown-operation diagnostics never touch the native
 * library so they are instant in the compiled binary.
 */
public final class JpdfiumCli {

    private JpdfiumCli() {}

    public static void main(String[] args) {
        boolean verbose = Arrays.stream(args).anyMatch("--verbose"::equals);
        int rc;
        try {
            rc = run(args);
        } catch (UsageError e) {
            System.err.println("jpdfium: " + e.getMessage());
            System.err.println("Run 'jpdfium help' for usage.");
            rc = 2;
        } catch (Exception e) {
            System.err.println("jpdfium: " + e.getMessage());
            if (verbose) {
                e.printStackTrace(System.err);
            }
            rc = 1;
        } catch (Throwable t) {
            System.err.println("jpdfium: fatal: " + t);
            t.printStackTrace(System.err);
            rc = 70;
        }
        System.exit(rc);
    }

    @FunctionalInterface
    interface OpHandler {
        int run(Args a) throws Exception;
    }

    @FunctionalInterface
    interface DocOp {
        void apply(PdfDocument doc) throws Exception;
    }

    @FunctionalInterface
    interface PageOp {
        void apply(PdfPage page) throws Exception;
    }

    /** Command-line usage error: invalid flags, bad values, missing args. */
    static final class UsageError extends RuntimeException {
        private static final long serialVersionUID = 1L;

        UsageError(String message) {
            super(message);
        }
    }

    /** Parsed command line: positional arguments plus {@code --key value} flags. */
    private record Args(List<String> positional, Map<String, String> flags, String opName) {

        String positional(int index) {
            if (index >= positional.size()) {
                throw new UsageError(opName + ": missing required argument "
                        + "(expected " + (index + 1) + " positional arguments)");
            }
            return positional.get(index);
        }

        boolean has(String name) {
            return flags.containsKey(name);
        }

        String require(String name) {
            String value = flags.get(name);
            if (value == null) {
                throw new UsageError(opName + ": missing required flag --" + name);
            }
            return value;
        }

        String str(String name, String def) {
            return flags.getOrDefault(name, def);
        }

        int intFlag(String name, int def) {
            String raw = flags.get(name);
            if (raw == null) {
                return def;
            }
            try {
                return Integer.parseInt(raw);
            } catch (NumberFormatException e) {
                throw new UsageError(opName + ": invalid value for --" + name + ": '" + raw + "'");
            }
        }

        float floatFlag(String name, float def) {
            String raw = flags.get(name);
            if (raw == null) {
                return def;
            }
            try {
                float v = Float.parseFloat(raw);
                if (!Float.isFinite(v)) {
                    throw new UsageError(opName + ": invalid value for --" + name + ": '" + raw + "'");
                }
                return v;
            } catch (NumberFormatException e) {
                throw new UsageError(opName + ": invalid value for --" + name + ": '" + raw + "'");
            }
        }

        <E extends Enum<E>> E enumFlag(String name, E def, Function<String, E> valueOf) {
            String raw = flags.get(name);
            if (raw == null) {
                return def;
            }
            try {
                return valueOf.apply(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new UsageError(opName + ": invalid value for --" + name + ": '" + raw + "'");
            }
        }

        int colorFlag(String name, int def) {
            String raw = flags.get(name);
            if (raw == null) {
                return def;
            }
            return parseColor(raw);
        }
    }


    private record Operation(String usage, String blurb, OpHandler handler) {}

    private static final Map<String, Operation> OPS = buildRegistry();

    private static Map<String, Operation> buildRegistry() {
        Map<String, Operation> ops = new LinkedHashMap<>();
        ops.put("info", new Operation("info <input.pdf>",
                "Print page count, page sizes and metadata", JpdfiumCli::opInfo));
        ops.put("text", new Operation("text <input.pdf> <output.txt>",
                "Extract text to a plain-text file", JpdfiumCli::opText));
        ops.put("render", new Operation("render <input.pdf> <output-dir> [--dpi N]",
                "Render every page to a PNG", JpdfiumCli::opRender));
        ops.put("merge", new Operation("merge <output.pdf> <input1.pdf> <input2.pdf> ...",
                "Merge multiple PDFs into one", JpdfiumCli::opMerge));
        ops.put("split", new Operation("split <input.pdf> <output-dir> [--pages-per N]",
                "Split a PDF into N-page parts", JpdfiumCli::opSplit));
        ops.put("redact-region", new Operation("redact-region <in.pdf> <out.pdf> --rect x,y,w,h "
                + "[--color AARRGGBB] [--remove] [--page N]",
                "Redact a rectangular region on every page", JpdfiumCli::opRedactRegion));
        ops.put("redact-words", new Operation("redact-words <in.pdf> <out.pdf> --words a,b,c "
                + "[--color AARRGGBB] [--remove] [--page N]",
                "Redact matching words on every page", JpdfiumCli::opRedactWords));
        ops.put("redact-pattern", new Operation("redact-pattern <in.pdf> <out.pdf> --pattern REGEX "
                + "[--color AARRGGBB] [--remove] [--page N]",
                "Redact text matching a regex on every page", JpdfiumCli::opRedactPattern));
        ops.put("flatten", new Operation("flatten <in.pdf> <out.pdf>",
                "Flatten all annotations into page content", JpdfiumCli::opFlatten));
        ops.put("compress", new Operation("compress <in.pdf> <out.pdf> [--preset WEB|SCREEN|PRINT|LOSSLESS|MAXIMUM]",
                "Compress a PDF", JpdfiumCli::opCompress));
        ops.put("auto-crop", new Operation("auto-crop <in.pdf> <out.pdf> [--margin F]",
                "Trim page margins to content bounds", JpdfiumCli::opAutoCrop));
        ops.put("watermark", new Operation("watermark <in.pdf> <out.pdf> --text TEXT "
                + "[--opacity F] [--color AARRGGBB] [--size F] [--rotation F]",
                "Stamp a diagonal text watermark", JpdfiumCli::opWatermark));
        ops.put("header-footer", new Operation("header-footer <in.pdf> <out.pdf> "
                + "[--header TEXT] [--footer TEXT] [--size F]",
                "Add a header and/or footer to every page", JpdfiumCli::opHeaderFooter));
        ops.put("bates", new Operation("bates <in.pdf> <out.pdf> [--prefix P] [--start N] [--digits N]",
                "Add Bates numbering to every page", JpdfiumCli::opBates));
        ops.put("repair", new Operation("repair <in.pdf> <out.pdf>",
                "Rebuild a damaged PDF", JpdfiumCli::opRepair));
        ops.put("rotate", new Operation("rotate <in.pdf> <out.pdf> [--degrees 90|180|270]",
                "Rotate every page", JpdfiumCli::opRotate));
        ops.put("mirror-h", new Operation("mirror-h <in.pdf> <out.pdf>",
                "Mirror every page horizontally", JpdfiumCli::opMirrorH));
        ops.put("mirror-v", new Operation("mirror-v <in.pdf> <out.pdf>",
                "Mirror every page vertically", JpdfiumCli::opMirrorV));
        ops.put("grayscale", new Operation("grayscale <in.pdf> <out.pdf>",
                "Convert every page to grayscale", JpdfiumCli::opGrayscale));
        ops.put("background", new Operation("background <in.pdf> <out.pdf> --color RRGGBB",
                "Add a solid background color to every page", JpdfiumCli::opBackground));
        ops.put("deskew", new Operation("deskew <in.pdf> <out.pdf> [--max-angle F] [--accuracy F]",
                "Correct page skew", JpdfiumCli::opDeskew));
        ops.put("scale", new Operation("scale <in.pdf> <out.pdf> [--paper A4|A3|LETTER] [--fit WIDTH|HEIGHT|PAGE]",
                "Resize every page to a paper size", JpdfiumCli::opScale));
        ops.put("pages", new Operation("pages <in.pdf> <out.pdf> --range 1-3,5,7-9",
                "Extract the given page range", JpdfiumCli::opPages));
        ops.put("reverse", new Operation("reverse <in.pdf> <out.pdf>",
                "Reverse page order", JpdfiumCli::opReverse));
        ops.put("nup", new Operation("nup <in.pdf> <out.pdf> [--cols N] [--rows N]",
                "Lay pages out N-up on larger sheets", JpdfiumCli::opNup));
        ops.put("sanitize", new Operation("sanitize <in.pdf> <out.pdf>",
                "Strip hidden content and metadata", JpdfiumCli::opSanitize));
        ops.put("toc", new Operation("toc <in.pdf> <out.pdf>",
                "Generate a table of contents from headings", JpdfiumCli::opToc));
        ops.put("version", new Operation("version",
                "Print JPDFium version, binary size, platform and runtime details", JpdfiumCli::opVersion));
        ops.put("bench", new Operation("bench <input.pdf> [--dpi N] [--iterations N]",
                "Benchmark PDF parsing, rendering, text extraction and memory throughput", JpdfiumCli::opBench));
        return Collections.unmodifiableMap(new LinkedHashMap<>(ops));
    }

    static int run(String[] args) throws Exception {
        if (args.length == 0) {
            printHelp(System.err);
            return 2;
        }
        String opName = args[0];
        if ("help".equals(opName) || "--help".equals(opName) || "-h".equals(opName)) {
            if (args.length > 1) {
                System.err.println("jpdfium: help takes no arguments");
                System.err.println("Run 'jpdfium help' for usage.");
                return 2;
            }
            printHelp(System.out);
            return 0;
        }
        if ("version".equals(opName) || "--version".equals(opName) || "-v".equals(opName)) {
            try {
                Args a = parseArgs(Arrays.copyOfRange(args, 1, args.length), "version");
                return opVersion(a);
            } catch (UsageError e) {
                System.err.println("jpdfium: " + e.getMessage());
                System.err.println("Run 'jpdfium help' for usage.");
                return 2;
            }
        }
        Operation op = OPS.get(opName);
        if (op == null) {
            System.err.println("jpdfium: unknown operation '" + opName + "'");
            printHelp(System.err);
            return 2;
        }
        try {
            Args a = parseArgs(Arrays.copyOfRange(args, 1, args.length), opName);
            NativeLoader.ensureLoaded();
            return op.handler().run(a);
        } catch (UsageError e) {
            System.err.println("jpdfium: " + e.getMessage());
            System.err.println("Run 'jpdfium help' for usage.");
            return 2;
        }
    }

    private static Args parseArgs(String[] args, String opName) {
        List<String> positional = new ArrayList<>();
        Map<String, String> flags = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (!arg.startsWith("--")) {
                positional.add(arg);
                continue;
            }
            String name = arg.substring(2);
            int eq = name.indexOf('=');
            if (eq >= 0) {
                String key = name.substring(0, eq);
                requireKnownFlag(key, opName);
                if (BOOLEAN_FLAGS.contains(key)) {
                    throw new UsageError(opName + ": --" + key + " does not take a value");
                }
                flags.put(key, name.substring(eq + 1));
                continue;
            }
            if (VALUE_FLAGS.contains(name)) {
                if (i + 1 >= args.length || args[i + 1].startsWith("--")) {
                    throw new UsageError(opName + ": missing value for --" + name);
                }
                ++i;
                flags.put(name, args[i]);
            } else if (BOOLEAN_FLAGS.contains(name)) {
                flags.put(name, "true");
            } else {
                throw new UsageError(opName + ": unrecognized flag --" + name);
            }
        }
        validateForOp(opName, positional, flags);
        return new Args(positional, flags, opName);
    }

    private static void requireKnownFlag(String name, String opName) {
        if (!VALUE_FLAGS.contains(name) && !BOOLEAN_FLAGS.contains(name)) {
            throw new UsageError(opName + ": unrecognized flag --" + name);
        }
    }

    private static final Map<String, Set<String>> OP_FLAGS = buildOpFlags();

    private static Map<String, Set<String>> buildOpFlags() {
        Set<String> common = Set.of("force", "quiet", "verbose", "perf", "time", "password");
        Set<String> commonNoPassword = Set.of("force", "quiet", "verbose", "perf", "time");
        Map<String, Set<String>> m = new LinkedHashMap<>();
        m.put("info", common);
        m.put("text", common);
        m.put("render", plus(common, "dpi"));
        m.put("merge", commonNoPassword);
        m.put("split", plus(common, "pages-per"));
        m.put("redact-region", plus(common, "rect", "color", "remove", "page"));
        m.put("redact-words", plus(common, "words", "color", "padding", "remove", "page"));
        m.put("redact-pattern", plus(common, "pattern", "color", "remove", "page"));
        m.put("flatten", plus(common, "page"));
        m.put("compress", plus(common, "preset"));
        m.put("auto-crop", plus(common, "margin"));
        m.put("watermark", plus(common, "text", "opacity", "color", "size", "rotation"));
        m.put("header-footer", plus(common, "header", "footer", "size"));
        m.put("bates", plus(common, "prefix", "start", "digits"));
        m.put("repair", commonNoPassword);
        m.put("rotate", plus(common, "degrees"));
        m.put("mirror-h", common);
        m.put("mirror-v", common);
        m.put("grayscale", common);
        m.put("background", plus(common, "color"));
        m.put("deskew", plus(common, "max-angle", "accuracy", "min-confidence"));
        m.put("scale", plus(common, "paper", "fit"));
        m.put("pages", plus(common, "range"));
        m.put("reverse", common);
        m.put("nup", plus(common, "cols", "rows"));
        m.put("sanitize", common);
        m.put("toc", common);
        m.put("bench", plus(common, "dpi", "iterations"));
        m.put("version", Set.of("verbose", "quiet", "perf", "time"));
        return Map.copyOf(m);
    }

    private static Set<String> plus(Set<String> base, String... extra) {
        Set<String> s = new java.util.HashSet<>(base);
        Collections.addAll(s, extra);
        return Set.copyOf(s);
    }

    private static int[] arityFor(String opName) {
        return switch (opName) {
            case "info", "bench" -> new int[] {1, 1};
            case "merge" -> new int[] {3, -1};
            case "version" -> new int[] {0, 0};
            default -> new int[] {2, 2};
        };
    }

    private static void validateForOp(String opName, List<String> positional, Map<String, String> flags) {
        Set<String> allowed = OP_FLAGS.get(opName);
        if (allowed != null) {
            for (String key : flags.keySet()) {
                if (!allowed.contains(key)) {
                    throw new UsageError(opName + ": unrecognized flag --" + key);
                }
            }
        }
        int[] arity = arityFor(opName);
        if (positional.size() < arity[0] || (arity[1] >= 0 && positional.size() > arity[1])) {
            String expected = arity[1] < 0 ? "at least " + arity[0] : String.valueOf(arity[0]);
            throw new UsageError(opName + ": expected " + expected + " positional argument(s), got "
                    + positional.size());
        }
    }

    /** Flags that require a value; everything else must be a boolean switch. */
    private static final Set<String> VALUE_FLAGS = Set.of(
            "rect", "color", "words", "padding", "pattern", "preset", "margin", "text",
            "opacity", "size", "rotation", "header", "footer", "prefix", "start", "digits",
            "degrees", "max-angle", "accuracy", "min-confidence", "paper", "fit", "range",
            "cols", "rows", "pages-per", "dpi", "page", "iterations", "password");

    private static final Set<String> BOOLEAN_FLAGS = Set.of(
            "remove", "force", "quiet", "verbose", "perf", "time");


    private static PdfDocument openInput(Path in, Args a) {
        String password = a.flags().get("password");
        return password == null ? PdfDocument.open(in) : PdfDocument.open(in, password);
    }

    private static int transform(Args a, String verb, DocOp op) throws Exception {
        Path in = Path.of(a.positional(0));
        Path out = Path.of(a.positional(1));
        rejectSameFile(in, out);
        rejectOverwriteUnlessForced(out, a);
        long t0 = System.nanoTime();
        long mem0 = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        try (PdfDocument doc = openInput(in, a)) {
            op.apply(doc);
            saveAtomically(doc, out);
        }
        if (!a.has("quiet")) {
            double elapsedSec = (System.nanoTime() - t0) / 1e9;
            if (a.has("perf") || a.has("time")) {
                long mem1 = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
                System.out.printf(Locale.US, "%s %s -> %s (%.2f s, heap %s)%n", verb, in, out, elapsedSec, formatMemorySize(Math.max(0, mem1 - mem0)));
            } else {
                System.out.printf(Locale.US, "%s %s -> %s (%.2f s)%n", verb, in, out, elapsedSec);
            }
        }
        return 0;
    }

    private static void rejectSameFile(Path in, Path out) throws IOException {
        boolean same = in.toAbsolutePath().normalize().equals(out.toAbsolutePath().normalize())
                || (Files.exists(in) && Files.exists(out) && Files.isSameFile(in, out));
        if (same) {
            throw new UsageError("input and output must be different files: " + in);
        }
    }

    private static void rejectOverwriteUnlessForced(Path out, Args a) {
        if (Files.exists(out) && !a.has("force")) {
            throw new UsageError("output already exists: " + out + " (pass --force to overwrite)");
        }
    }

    private static void saveAtomically(PdfDocument doc, Path out) throws Exception {
        Path tmp = out.resolveSibling(out.getFileName() + ".tmp");
        try {
            doc.save(tmp);
            moveSafely(tmp, out);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static void writeBytesAtomically(byte[] data, Path out, Args a) throws Exception {
        rejectOverwriteUnlessForced(out, a);
        Path tmp = out.resolveSibling(out.getFileName() + ".tmp");
        try {
            Files.write(tmp, data);
            moveSafely(tmp, out);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static void moveSafely(Path tmp, Path out) throws Exception {
        try {
            Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static Path createStagingDir(Path outDir) throws IOException {
        Path parent = outDir.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        return Files.createTempDirectory(parent, ".jpdfium-staging-");
    }

    private static void rejectExistingOutputs(Path outDir, List<String> names, Args a) {
        if (a.has("force")) {
            return;
        }
        for (String name : names) {
            Path target = outDir.resolve(name);
            if (Files.exists(target)) {
                throw new UsageError("output already exists: " + target + " (pass --force to overwrite)");
            }
        }
    }

    private static void commitStaging(Path staging, Path outDir) throws Exception {
        Files.createDirectories(outDir);
        List<Path> files = new ArrayList<>();
        try (var stream = Files.list(staging)) {
            stream.forEach(files::add);
        }
        for (Path f : files) {
            moveSafely(f, outDir.resolve(f.getFileName().toString()));
        }
    }

    private static void deleteTreeQuietly(Path dir) {
        if (dir == null) {
            return;
        }
        try (var stream = Files.walk(dir)) {
            stream.sorted((x, y) -> y.compareTo(x)).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException _) {
                }
            });
        } catch (IOException _) {
        }
    }

    private static void forEachPage(PdfDocument doc, Args a, PageOp pageOp) throws Exception {
        if (a.has("page")) {
            int index = a.intFlag("page", 1) - 1;
            if (index < 0 || index >= doc.pageCount()) {
                throw new UsageError(a.opName() + ": page " + (index + 1) + " is out of range "
                        + "(document has " + doc.pageCount() + " pages)");
            }
            try (PdfPage page = doc.page(index)) {
                pageOp.apply(page);
            }
            return;
        }
        for (int i = 0; i < doc.pageCount(); i++) {
            try (PdfPage page = doc.page(i)) {
                pageOp.apply(page);
            }
        }
    }

    private static int opRedactRegion(Args a) throws Exception {
        Rect rect = parseRect(a.require("rect"));
        int color = a.colorFlag("color", 0xFFFF0000);
        boolean remove = a.has("remove");
        return transform(a, "redacted", doc -> forEachPage(doc, a, page -> page.redactRegion(rect, color, remove)));
    }

    private static int opRedactWords(Args a) throws Exception {
        String[] words = a.require("words").split(",");
        int color = a.colorFlag("color", 0xFFFF0000);
        float padding = a.floatFlag("padding", 2f);
        boolean remove = a.has("remove");
        return transform(a, "redacted words in", doc -> forEachPage(doc, a,
                page -> page.redactWords(words, color, padding, false, false, remove)));
    }

    private static int opRedactPattern(Args a) throws Exception {
        String pattern = a.require("pattern");
        int color = a.colorFlag("color", 0xFFFF0000);
        boolean remove = a.has("remove");
        return transform(a, "redacted pattern in", doc -> forEachPage(doc, a,
                page -> page.redactPattern(pattern, color, remove)));
    }


    private static int opFlatten(Args a) throws Exception {
        return transform(a, "flattened", doc -> forEachPage(doc, a, PdfPage::flatten));
    }

    private static int opCompress(Args a) throws Exception {
        Path in = Path.of(a.positional(0));
        Path out = Path.of(a.positional(1));
        rejectSameFile(in, out);
        CompressPreset preset = a.enumFlag("preset", CompressPreset.WEB, CompressPreset::valueOf);
        CompressOptions options = CompressOptions.builder().preset(preset).build();
        byte[] bytes;
        try (PdfDocument doc = openInput(in, a)) {
            CompressResultWithBytes result = PdfCompressor.compress(doc, options);
            bytes = result.bytes();
        }
        writeBytesAtomically(bytes, out, a);
        if (!a.has("quiet")) {
            System.out.println("compressed " + in + " -> " + out);
        }
        return 0;
    }

    private static int opAutoCrop(Args a) throws Exception {
        float margin = a.floatFlag("margin", 0f);
        if (margin < 0) {
            throw new UsageError("--margin must be >= 0 (got " + margin + ")");
        }
        return transform(a, "auto-cropped", doc -> PdfAutoCrop.cropAll(doc, margin));
    }

    private static int opWatermark(Args a) throws Exception {
        String text = a.require("text");
        float wmSize = a.floatFlag("size", 72f);
        if (wmSize <= 0) {
            throw new UsageError("--size must be > 0 (got " + wmSize + ")");
        }
        float wmOpacity = a.floatFlag("opacity", 0.25f);
        if (wmOpacity < 0 || wmOpacity > 1) {
            throw new UsageError("--opacity must be between 0 and 1 (got " + wmOpacity + ")");
        }
        Watermark watermark = Watermark.text(text)
                .size(wmSize)
                .color(a.colorFlag("color", 0x40FF0000))
                .opacity(wmOpacity)
                .rotation(a.floatFlag("rotation", 45f))
                .build();
        return transform(a, "watermarked", doc -> WatermarkApplier.apply(doc, watermark));
    }

    private static int opHeaderFooter(Args a) throws Exception {
        if (!a.has("header") && !a.has("footer")) {
            throw new UsageError("header-footer requires --header and/or --footer");
        }
        float hfSize = a.floatFlag("size", 9f);
        if (hfSize <= 0) {
            throw new UsageError("--size must be > 0 (got " + hfSize + ")");
        }
        HeaderFooter.Builder builder = HeaderFooter.builder().size(hfSize);
        if (a.has("header")) {
            builder.header(a.str("header", ""));
        }
        if (a.has("footer")) {
            builder.footer(a.str("footer", ""));
        }
        HeaderFooter hf = builder.build();
        return transform(a, "added header/footer to", doc -> HeaderFooterApplier.apply(doc, hf));
    }

    private static int opBates(Args a) throws Exception {
        String prefix = a.str("prefix", "");
        int start = a.intFlag("start", 1);
        int digits = a.intFlag("digits", 6);
        if (digits < 1) {
            throw new UsageError("--digits must be >= 1 (got " + digits + ")");
        }
        if (start < 0) {
            throw new UsageError("--start must be >= 0 (got " + start + ")");
        }
        return transform(a, "bates-numbered", doc -> HeaderFooterApplier.applyBatesNumbering(doc, prefix, start, digits));
    }

    private static int opRepair(Args a) throws Exception {
        Path in = Path.of(a.positional(0));
        Path out = Path.of(a.positional(1));
        rejectSameFile(in, out);
        RepairResult result = PdfRepair.builder().input(in).build().execute();
        if (!result.isUsable()) {
            throw new IllegalStateException("repair failed: " + result.status());
        }
        writeBytesAtomically(result.repairedPdf(), out, a);
        if (!a.has("quiet")) {
            System.out.println("repaired " + in + " -> " + out + " (" + result.status() + ")");
        }
        return 0;
    }

    private static int opRotate(Args a) throws Exception {
        int degrees = a.intFlag("degrees", 90);
        if (degrees % 90 != 0) {
            throw new UsageError("--degrees must be a multiple of 90 (got " + degrees + ")");
        }
        return transform(a, "rotated", doc -> PdfPageGeometry.rotateAll(doc, degrees));
    }

    private static int opMirrorH(Args a) throws Exception {
        return transform(a, "mirrored", doc -> PdfPageMirror.mirrorHorizontalAll(doc));
    }

    private static int opMirrorV(Args a) throws Exception {
        return transform(a, "mirrored", doc -> PdfPageMirror.mirrorVerticalAll(doc));
    }

    private static int opGrayscale(Args a) throws Exception {
        return transform(a, "grayscaled", doc -> PdfColorConverter.toGrayscale(doc));
    }

    private static int opBackground(Args a) throws Exception {
        int rgb = parseColor(a.require("color")) & 0xFFFFFF;
        return transform(a, "added background to", doc -> PdfBackground.addColorAll(doc, rgb));
    }

    private static int opDeskew(Args a) throws Exception {
        float maxAngle = a.floatFlag("max-angle", 15f);
        float accuracy = a.floatFlag("accuracy", 0.5f);
        float confidence = a.floatFlag("min-confidence", 0.6f);
        return transform(a, "deskewed", doc -> PdfDeskew.deskewAll(doc, maxAngle, accuracy, confidence));
    }

    private static int opScale(Args a) throws Exception {
        PaperSize paper = switch (a.str("paper", "a4").toUpperCase(Locale.ROOT)) {
            case "A3" -> PaperSize.A3;
            case "LETTER" -> PaperSize.LETTER;
            case "A4" -> PaperSize.A4;
            default -> throw new UsageError("invalid value for --paper: '" + a.str("paper", "")
                    + "' (expected A4, A3, LETTER)");
        };
        FitMode fit = a.enumFlag("fit", FitMode.FIT_PAGE, JpdfiumCli::parseFitMode);
        return transform(a, "scaled", doc -> PdfPageScaler.scaleAll(doc, paper, fit));
    }

    private static int opPages(Args a) throws Exception {
        Path in = Path.of(a.positional(0));
        Path out = Path.of(a.positional(1));
        rejectSameFile(in, out);
        rejectOverwriteUnlessForced(out, a);
        Set<Integer> pages;
        try (PdfDocument doc = openInput(in, a)) {
            pages = parsePageSet(a.require("range"), a, doc.pageCount());
            try (PdfDocument extracted = PdfSplit.extractPages(doc, pages)) {
                saveAtomically(extracted, out);
            }
        }
        if (!a.has("quiet")) {
            System.out.println("extracted " + pages.size() + " pages " + in + " -> " + out);
        }
        return 0;
    }

    private static int opReverse(Args a) throws Exception {
        return transform(a, "reversed", doc -> PdfPageReorder.reverse(doc));
    }

    private static int opNup(Args a) throws Exception {
        Path in = Path.of(a.positional(0));
        Path out = Path.of(a.positional(1));
        rejectSameFile(in, out);
        rejectOverwriteUnlessForced(out, a);
        int cols = a.intFlag("cols", 2);
        int rows = a.intFlag("rows", 2);
        if (cols < 1 || rows < 1) {
            throw new UsageError("--cols and --rows must be >= 1");
        }
        byte[] bytes;
        try (PdfDocument doc = openInput(in, a)) {
            bytes = NUpLayout.from(doc).grid(cols, rows).a4Landscape().build().toBytes();
        }
        writeBytesAtomically(bytes, out, a);
        if (!a.has("quiet")) {
            System.out.println("laid out " + cols + "x" + rows + " N-up " + in + " -> " + out);
        }
        return 0;
    }

    private static int opSanitize(Args a) throws Exception {
        return transform(a, "sanitized", doc -> PdfSecurity.sanitize(doc));
    }

    private static int opToc(Args a) throws Exception {
        return transform(a, "added TOC to", doc -> PdfTocGenerator.generate(doc));
    }


    private static int opMerge(Args a) throws Exception {
        if (a.positional().size() < 3) {
            throw new UsageError("merge requires: merge <output.pdf> <input1.pdf> <input2.pdf> ...");
        }
        Path out = Path.of(a.positional(0));
        List<Path> inputs = a.positional().subList(1, a.positional().size()).stream().map(Path::of).toList();
        for (Path input : inputs) {
            rejectSameFile(input, out);
        }
        rejectOverwriteUnlessForced(out, a);
        Path tmp = out.resolveSibling(out.getFileName() + ".tmp");
        try {
            if (PdfMerger.isSupported()) {
                PdfMerger.merge(inputs, tmp);
            } else {
                try (PdfDocument merged = PdfMerge.mergeFiles(inputs)) {
                    merged.save(tmp);
                }
            }
            moveSafely(tmp, out);
        } finally {
            Files.deleteIfExists(tmp);
        }
        if (!a.has("quiet")) {
            System.out.println("merged " + inputs.size() + " files -> " + out);
        }
        return 0;
    }

    private static int opSplit(Args a) throws Exception {
        Path in = Path.of(a.positional(0));
        Path outDir = Path.of(a.positional(1));
        int per = a.intFlag("pages-per", 1);
        if (per < 1) {
            throw new UsageError("--pages-per must be >= 1");
        }
        int parts;
        Path staging = null;
        try (PdfDocument doc = openInput(in, a)) {
            List<int[]> ranges = PdfSplit.SplitStrategy.everyNPages(per).computeRanges(doc);
            parts = ranges.size();
            List<String> names = new ArrayList<>();
            for (int i = 0; i < ranges.size(); i++) {
                names.add(String.format("part-%03d.pdf", i + 1));
            }
            rejectExistingOutputs(outDir, names, a);
            staging = createStagingDir(outDir);
            for (int i = 0; i < ranges.size(); i++) {
                int[] range = ranges.get(i);
                try (PdfDocument part = PdfSplit.extractPageRange(doc, range[0], range[1])) {
                    part.save(staging.resolve(names.get(i)));
                }
            }
            commitStaging(staging, outDir);
        } finally {
            deleteTreeQuietly(staging);
        }
        if (!a.has("quiet")) {
            System.out.println("split " + in + " into " + parts + " parts in " + outDir);
        }
        return 0;
    }

    private static int opText(Args a) throws Exception {
        Path in = Path.of(a.positional(0));
        Path out = Path.of(a.positional(1));
        rejectSameFile(in, out);
        StringBuilder sb = new StringBuilder();
        try (PdfDocument doc = openInput(in, a)) {
            for (PageText page : PdfTextExtractor.extractAll(doc)) {
                sb.append("----- Page ").append(page.pageIndex() + 1).append(" -----\n");
                sb.append(page.plainText()).append('\n');
            }
        }
        writeBytesAtomically(sb.toString().getBytes(StandardCharsets.UTF_8), out, a);
        if (!a.has("quiet")) {
            System.out.println("extracted text from " + in + " -> " + out);
        }
        return 0;
    }

    private static int opRender(Args a) throws Exception {
        Path in = Path.of(a.positional(0));
        Path outDir = Path.of(a.positional(1));
        int dpi = a.intFlag("dpi", 150);
        if (dpi < 1) {
            throw new UsageError("--dpi must be >= 1");
        }
        int pages;
        Path staging = null;
        try (PdfDocument doc = openInput(in, a)) {
            pages = doc.pageCount();
            List<String> names = new ArrayList<>();
            for (int i = 0; i < pages; i++) {
                names.add(String.format("page-%03d.png", i + 1));
            }
            rejectExistingOutputs(outDir, names, a);
            staging = createStagingDir(outDir);
            for (int i = 0; i < pages; i++) {
                RenderResult result;
                try (PdfPage page = doc.page(i)) {
                    result = page.renderAt(dpi);
                }
                byte[] png = PngEncoder.encodeRgba(result.rgba(), result.width(), result.height());
                Files.write(staging.resolve(names.get(i)), png);
            }
            commitStaging(staging, outDir);
        } finally {
            deleteTreeQuietly(staging);
        }
        if (!a.has("quiet")) {
            System.out.println("rendered " + pages + " pages -> " + outDir);
        }
        return 0;
    }

    private static int opInfo(Args a) throws Exception {
        Path in = Path.of(a.positional(0));
        long t0 = System.nanoTime();
        long fileSize = Files.exists(in) ? Files.size(in) : -1;
        try (PdfDocument doc = openInput(in, a)) {
            long tLoad = System.nanoTime() - t0;
            System.out.println("File: " + in);
            if (fileSize >= 0) {
                System.out.println("Size: " + formatFileSize(fileSize));
            }
            System.out.println("Pages: " + doc.pageCount());
            for (MetadataTag tag : MetadataTag.values()) {
                doc.metadata(tag.pdfKey()).ifPresent(value -> System.out.println(tag.pdfKey() + ": " + value));
            }
            for (int i = 0; i < doc.pageCount(); i++) {
                try (PdfPage page = doc.page(i)) {
                    PageSize size = page.size();
                    System.out.printf(Locale.US, "Page %d: %.1f x %.1f pt%n", i + 1, size.width(), size.height());
                }
            }
            if (a.has("perf") || a.has("time")) {
                System.out.printf(Locale.US, "Performance: load time %.2f ms, heap used %s%n",
                        tLoad / 1e6,
                        formatMemorySize(Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()));
            }
        }
        return 0;
    }

    private static int opVersion(Args a) {
        NativeLoader.ensureLoaded();
        String platform = NativeLoader.detectPlatform();
        boolean isNative = System.getProperty("org.graalvm.nativeimage.imagecode") != null;
        String runtimeType = isNative ? "GraalVM Native Image" : "JVM (" + System.getProperty("java.vm.name", "Java") + " " + System.getProperty("java.version") + ")";

        Path binPath = getBinaryPath();
        long binSize = -1;
        if (binPath != null) {
            try {
                binSize = Files.size(binPath);
            } catch (IOException _) {}
        }

        System.out.println("JPDFium CLI");
        System.out.println("Version:       " + libraryVersion());
        System.out.println("Runtime:       " + runtimeType);
        System.out.println("Platform:      " + platform);
        if (binPath != null) {
            System.out.println("Binary Path:   " + binPath);
            if (binSize > 0) {
                System.out.println("Binary Size:   " + formatFileSize(binSize));
            }
        }
        System.out.println("Features:");
        System.out.println("  - PDFium:    available (core rendering, layout & editing)");
        System.out.println("  - QPDF:      " + (QpdfLib.isSupported() ? "available (lossless merge, optimization, sanitization)" : "disabled"));
        System.out.println("  - PCRE2:     " + (Pcre2Lib.isSupported() ? "available (JIT regex search/redact)" : "disabled"));
        System.out.println("  - Rust:      " + (RustBridgeBindings.isSupported() ? "available (lopdf repair, zopfli DEFLATE)" : "disabled"));

        Runtime rt = Runtime.getRuntime();
        long maxMem = rt.maxMemory();
        long totalMem = rt.totalMemory();
        long freeMem = rt.freeMemory();
        long usedMem = totalMem - freeMem;
        System.out.println("System:");
        System.out.println("  - OS:        " + System.getProperty("os.name") + " (" + System.getProperty("os.arch") + ", " + System.getProperty("os.version") + ")");
        System.out.println("  - CPUs:      " + rt.availableProcessors() + " available cores");
        System.out.println("  - Heap:      " + formatMemorySize(usedMem) + " used / " + (maxMem == Long.MAX_VALUE ? "unlimited" : formatMemorySize(maxMem)) + " max");
        return 0;
    }

    private static String libraryVersion() {
        try (InputStream is = JpdfiumCli.class.getResourceAsStream(
                "/stirling/software/jpdfium/panama/jpdfium-version.properties")) {
            if (is != null) {
                Properties p = new Properties();
                p.load(is);
                String v = p.getProperty("version");
                if (v != null && !v.isBlank()) {
                    return v.trim();
                }
            }
        } catch (IOException _) {
        }
        return "unknown";
    }

    private static int opBench(Args a) throws Exception {
        Path in = Path.of(a.positional(0));
        int dpi = a.intFlag("dpi", 150);
        int iterations = a.intFlag("iterations", 1);
        if (dpi < 1) throw new UsageError("--dpi must be >= 1");
        if (iterations < 1) throw new UsageError("--iterations must be >= 1");

        try (PdfDocument probe = openInput(in, a)) {
            probe.pageCount();
        }
        long fileSize = Files.size(in);
        System.out.println("================================================================================");
        System.out.println("JPDFium Performance Benchmark");
        System.out.println("File:          " + in.toAbsolutePath());
        System.out.println("File Size:     " + formatFileSize(fileSize));
        System.out.println("Render DPI:    " + dpi);
        System.out.println("Iterations:    " + iterations);
        System.out.println("================================================================================");

        Runtime rt = Runtime.getRuntime();
        System.gc();
        long memBefore = rt.totalMemory() - rt.freeMemory();

        long tOpenTotal = 0;
        long tTextTotal = 0;
        long tRenderTotal = 0;
        long tSaveTotal = 0;
        int pageCount = 0;
        long totalChars = 0;
        long totalPixels = 0;

        for (int iter = 0; iter < iterations; iter++) {
            long t0 = System.nanoTime();
            try (PdfDocument doc = openInput(in, a)) {
                long t1 = System.nanoTime();
                tOpenTotal += (t1 - t0);
                pageCount = doc.pageCount();

                // 1. Text Extraction
                long tText0 = System.nanoTime();
                for (int p = 0; p < pageCount; p++) {
                    try (PdfPage page = doc.page(p)) {
                        String text = page.extractTextJson();
                        if (text != null) totalChars += text.length();
                    }
                }
                long tText1 = System.nanoTime();
                tTextTotal += (tText1 - tText0);

                // 2. Rendering
                long tRender0 = System.nanoTime();
                for (int p = 0; p < pageCount; p++) {
                    try (PdfPage page = doc.page(p)) {
                        RenderResult res = page.renderAt(dpi);
                        totalPixels += (long) res.width() * res.height();
                    }
                }
                long tRender1 = System.nanoTime();
                tRenderTotal += (tRender1 - tRender0);

                // 3. Serialization
                long tSave0 = System.nanoTime();
                doc.saveBytes();
                long tSave1 = System.nanoTime();
                tSaveTotal += (tSave1 - tSave0);
            }
        }

        long memAfter = rt.totalMemory() - rt.freeMemory();
        long memDelta = Math.max(0, memAfter - memBefore);

        double avgOpenMs = (tOpenTotal / 1e6) / iterations;
        double avgTextMs = (tTextTotal / 1e6) / iterations;
        double avgRenderMs = (tRenderTotal / 1e6) / iterations;
        double avgSaveMs = (tSaveTotal / 1e6) / iterations;
        double totalTimeMs = avgOpenMs + avgTextMs + avgRenderMs + avgSaveMs;

        double textThroughputCharsSec = (totalChars / (double) iterations) / Math.max(0.0001, (avgTextMs / 1000.0));
        double textPagesSec = pageCount / Math.max(0.0001, (avgTextMs / 1000.0));
        double renderMegapixelsSec = (totalPixels / (double) iterations / 1e6) / Math.max(0.0001, (avgRenderMs / 1000.0));
        double renderPagesSec = pageCount / Math.max(0.0001, (avgRenderMs / 1000.0));
        double saveThroughputMBs = (fileSize / (1024.0 * 1024.0)) / Math.max(0.0001, (avgSaveMs / 1000.0));

        System.out.printf("Document Pages:   %d pages%n", pageCount);
        System.out.printf(Locale.US, "%-24s %12s %20s%n", "Benchmark Stage", "Avg Time", "Throughput");
        System.out.printf(Locale.US, "%-24s %10.2f ms %20s%n", "Doc Open & Parse", avgOpenMs, String.format(Locale.US, "%.1f docs/s", 1000.0 / Math.max(0.001, avgOpenMs)));
        System.out.printf(Locale.US, "%-24s %10.2f ms %20s%n", "Text Extraction", avgTextMs, String.format(Locale.US, "%.1f p/s (%.0f c/s)", textPagesSec, textThroughputCharsSec));
        System.out.printf(Locale.US, "%-24s %10.2f ms %20s%n", "Page Render (" + dpi + " DPI)", avgRenderMs, String.format(Locale.US, "%.1f p/s (%.2f MP/s)", renderPagesSec, renderMegapixelsSec));
        System.out.printf(Locale.US, "%-24s %10.2f ms %20s%n", "Doc Serialization", avgSaveMs, String.format(Locale.US, "%.1f MB/s", saveThroughputMBs));
        System.out.printf(Locale.US, "%-24s %10.2f ms%n", "Total Pipeline Time", totalTimeMs);
        System.out.printf("Heap Memory Delta:       %s%n", formatMemorySize(memDelta));
        return 0;
    }

    private static String formatFileSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.2f KB (%d bytes)", bytes / 1024.0, bytes);
        if (bytes < 1024 * 1024 * 1024) return String.format(Locale.US, "%.2f MB (%d bytes)", bytes / (1024.0 * 1024.0), bytes);
        return String.format(Locale.US, "%.2f GB (%d bytes)", bytes / (1024.0 * 1024.0 * 1024.0), bytes);
    }

    private static String formatMemorySize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024 * 1024 * 1024) return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    private static Path getBinaryPath() {
        try {
            String cmd = ProcessHandle.current().info().command().orElse(null);
            if (cmd != null) {
                Path p = Path.of(cmd);
                if (Files.exists(p)) {
                    return p;
                }
            }
        } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
        try {
            var src = JpdfiumCli.class.getProtectionDomain().getCodeSource();
            if (src != null && src.getLocation() != null) {
                Path p = Path.of(src.getLocation().toURI());
                if (Files.exists(p)) {
                    return p;
                }
            }
        } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
        return null;
    }


    private static Rect parseRect(String s) {
        String[] parts = s.split(",");
        if (parts.length != 4) {
            throw new UsageError("rect must be x,y,w,h (got '" + s + "')");
        }
        try {
            float x = Float.parseFloat(parts[0].trim());
            float y = Float.parseFloat(parts[1].trim());
            float w = Float.parseFloat(parts[2].trim());
            float h = Float.parseFloat(parts[3].trim());
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(w) || !Float.isFinite(h)) {
                throw new UsageError("invalid rect: '" + s + "' (expected finite x,y,w,h)");
            }
            if (w <= 0 || h <= 0) {
                throw new UsageError("invalid rect: '" + s + "' (width and height must be > 0)");
            }
            return Rect.of(x, y, w, h);
        } catch (NumberFormatException e) {
            throw new UsageError("invalid rect: '" + s + "' (expected x,y,w,h)");
        }
    }

    private static Set<Integer> parsePageSet(String range, Args a, int pageCount) {
        TreeSet<Integer> pages = new TreeSet<>();
        for (String token : range.split(",")) {
            token = token.trim();
            if (token.isEmpty()) {
                continue;
            }
            int dash = token.indexOf('-');
            try {
                if (dash > 0) {
                    int from = Integer.parseInt(token.substring(0, dash).trim());
                    int to = Integer.parseInt(token.substring(dash + 1).trim());
                    if (from < 1 || to < 1) {
                        throw new UsageError(a.opName() + ": page numbers must be >= 1 (got '" + token + "')");
                    }
                    if (from > to) {
                        throw new UsageError(a.opName() + ": inverted range '" + token + "'");
                    }
                    if (to > pageCount) {
                        throw new UsageError(a.opName() + ": --range references page " + to
                                + " but the document has only " + pageCount + " pages");
                    }
                    for (int p = from; ; p++) {
                        pages.add(p - 1);
                        if (p == to) {
                            break;
                        }
                    }
                } else {
                    int page = Integer.parseInt(token);
                    if (page < 1) {
                        throw new UsageError(a.opName() + ": page numbers must be >= 1 (got '" + token + "')");
                    }
                    if (page > pageCount) {
                        throw new UsageError(a.opName() + ": --range references page " + page
                                + " but the document has only " + pageCount + " pages");
                    }
                    pages.add(page - 1);
                }
            } catch (NumberFormatException e) {
                throw new UsageError(a.opName() + ": invalid page token '" + token + "'");
            }
        }
        if (pages.isEmpty()) {
            throw new UsageError(a.opName() + ": no pages in range '" + range + "'");
        }
        return pages;
    }

    private static FitMode parseFitMode(String s) {
        return switch (s) {
            case "WIDTH" -> FitMode.FIT_WIDTH;
            case "HEIGHT" -> FitMode.FIT_HEIGHT;
            case "PAGE", "FIT_PAGE" -> FitMode.FIT_PAGE;
            default -> throw new IllegalArgumentException(s);
        };
    }

    private static int parseColor(String s) {
        String hex = s;
        if (hex.startsWith("0x") || hex.startsWith("0X")) {
            hex = hex.substring(2);
        } else if (hex.startsWith("#")) {
            hex = hex.substring(1);
        }
        if (hex.length() == 6) {
            hex = "FF" + hex;
        }
        if (hex.length() != 8) {
            throw new UsageError("color must be RRGGBB or AARRGGBB (got '" + s + "')");
        }
        try {
            return Integer.parseUnsignedInt(hex, 16);
        } catch (NumberFormatException e) {
            throw new UsageError("invalid color '" + s + "'");
        }
    }

    private static void printHelp(PrintStream out) {
        out.println("""
                jpdfium - PDF processing CLI (GraalVM native)

                Usage: jpdfium <operation> <args...>

                Operations:
                """);
        OPS.forEach((name, op) -> out.printf("  %-44s %s%n", op.usage(), op.blurb()));
        out.println("""

                Common flags:
                  --force      overwrite an existing output file
                  --quiet      suppress success messages
                  --verbose    print stack traces on failure
                  --perf       print execution latency and heap memory stats
                  --time       alias of --perf for transform operations
                  --password PWD  open an encrypted input PDF (never printed;
                                  not accepted by merge or repair)

                Exit codes: 0 success, 1 processing failure, 2 usage error, 70 fatal.
                """);
    }

    /** Minimal PNG writer over {@link Deflater} - keeps java.desktop out of the native image. */
    private static final class PngEncoder {

        private static final byte[] SIGNATURE =
                {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};

        static byte[] encodeRgba(byte[] rgba, int width, int height) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(rgba.length + 128);
            out.writeBytes(SIGNATURE);
            writeChunk(out, "IHDR", ihdr(width, height));
            writeChunk(out, "IDAT", idat(rgba, width, height));
            writeChunk(out, "IEND", new byte[0]);
            return out.toByteArray();
        }

        private static byte[] ihdr(int width, int height) {
            ByteArrayOutputStream b = new ByteArrayOutputStream(13);
            writeInt(b, width);
            writeInt(b, height);
            b.write(8); // bit depth
            b.write(6); // color type: truecolor with alpha
            b.write(0); // compression: deflate
            b.write(0); // filter method
            b.write(0); // no interlace
            return b.toByteArray();
        }

        private static byte[] idat(byte[] rgba, int width, int height) {
            int stride = width * 4;
            ByteArrayOutputStream b = new ByteArrayOutputStream(Math.max(1024, (stride * height) / 4));
            Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION);
            try (DeflaterOutputStream dos = new DeflaterOutputStream(b, deflater)) {
                for (int y = 0; y < height; y++) {
                    dos.write(0); // filter: none
                    dos.write(rgba, y * stride, stride);
                }
                dos.finish();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            } finally {
                deflater.end();
            }
            return b.toByteArray();
        }

        private static void writeChunk(ByteArrayOutputStream out, String type, byte[] data) {
            writeInt(out, data.length);
            byte[] typeBytes = type.getBytes(StandardCharsets.US_ASCII);
            out.writeBytes(typeBytes);
            out.writeBytes(data);
            CRC32 crc = new CRC32();
            crc.update(typeBytes);
            crc.update(data);
            writeInt(out, (int) crc.getValue());
        }

        private static void writeInt(ByteArrayOutputStream out, int value) {
            out.write((value >>> 24) & 0xFF);
            out.write((value >>> 16) & 0xFF);
            out.write((value >>> 8) & 0xFF);
            out.write(value & 0xFF);
        }
    }
}
