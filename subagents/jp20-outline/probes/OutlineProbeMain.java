package stirling.software.jpdfium.outline;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.doc.Bookmark;
import stirling.software.jpdfium.doc.NamedDestination;
import stirling.software.jpdfium.doc.PdfNamedDestinations;
import stirling.software.jpdfium.panama.NativeLoader;

import java.nio.file.Path;
import java.util.List;

public final class OutlineProbeMain {

    private OutlineProbeMain() {}

    public static void main(String[] args) {
        NativeLoader.ensureLoaded();
        Path dir = args.length > 0
                ? Path.of(args[0])
                : Path.of(System.getenv().getOrDefault("OUTLINE_CASES_DIR", "."));
        List<Path> files;
        try (var stream = java.nio.file.Files.list(dir)) {
            files = stream.filter(p -> p.toString().endsWith(".pdf")).sorted().toList();
        } catch (Exception e) {
            System.out.println("ERR list-dir " + e);
            return;
        }
        for (Path f : files) {
            String name = f.getFileName().toString();
            System.out.println("CASE " + name);
            try (PdfDocument doc = PdfDocument.open(f)) {
                System.out.println("PAGES " + doc.pageCount());
                for (Bookmark bm : doc.bookmarks()) {
                    dump(bm, 0);
                }
                List<NamedDestination> dests;
                try {
                    dests = PdfNamedDestinations.list(doc.rawHandleForRead());
                } catch (Throwable t) {
                    System.out.println("NDERR list " + t.getClass().getSimpleName() + ": " + t.getMessage());
                    dests = List.of();
                }
                for (NamedDestination nd : dests) {
                    System.out.printf("ND %s %d %.4g %.4g %.4g %s%n",
                            esc(nd.name()), nd.pageIndex(), nd.x(), nd.y(), nd.zoom(), nd.viewType());
                    try {
                        NamedDestination found = PdfNamedDestinations.find(doc.rawHandleForRead(), nd.name());
                        System.out.println("NDFIND " + esc(nd.name()) + " -> "
                                + (found == null ? "null"
                                        : found.pageIndex() + "," + found.viewType() + "," + found.x() + "," + found.y() + "," + found.zoom()));
                    } catch (Throwable t) {
                        System.out.println("NDFIND " + esc(nd.name()) + " -> ERR " + t);
                    }
                }
            } catch (Throwable t) {
                System.out.println("ERR " + t.getClass().getName() + ": " + t.getMessage());
            }
            System.out.println("ENDCASE " + name);
            System.out.flush();
        }
    }

    static void dump(Bookmark bm, int depth) {
        String extra = bm.uri().map(u -> "uri=" + u)
                .orElseGet(() -> bm.filePath().map(p -> "file=" + p).orElse(""));
        String ext = "";
        try {
            Object vt = bm.getClass().getMethod("viewType").invoke(bm);
            Object params = bm.getClass().getMethod("destParams").invoke(bm);
            Object cnt = bm.getClass().getMethod("count").invoke(bm);
            Object open = bm.getClass().getMethod("isOpen").invoke(bm);
            ext = " view=" + vt + " params=" + params + " count=" + cnt + " open=" + open;
        } catch (NoSuchMethodException _) {
        } catch (Exception e) {
            ext = " extERR=" + e.getCause();
        }
        System.out.printf("BM %d %d %s %s%s %s%n", depth, bm.pageIndex(), bm.actionType(), extra, ext, esc(bm.title()));
        if (bm.children() != null) {
            for (Bookmark child : bm.children()) {
                dump(child, depth + 1);
            }
        }
    }

    static String esc(String s) {
        if (s == null) return "<null>";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\t') sb.append("\\t");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else if (c < 0x20 || c == 0x7f) sb.append(String.format("\\u%04x", (int) c));
            else sb.append(c);
        }
        return sb.toString();
    }
}
