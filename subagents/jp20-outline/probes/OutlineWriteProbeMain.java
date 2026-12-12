package stirling.software.jpdfium.outline;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.doc.ActionType;
import stirling.software.jpdfium.doc.Bookmark;
import stirling.software.jpdfium.doc.PdfBookmarkEditor;
import stirling.software.jpdfium.panama.NativeLoader;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

public final class OutlineWriteProbeMain {

    private OutlineWriteProbeMain() {}

    public static void main(String[] args) throws Exception {
        NativeLoader.ensureLoaded();
        Path out = args.length > 0 ? Path.of(args[0])
                : Path.of(System.getenv().getOrDefault("OUTLINE_WRITE_OUT", "outline-write-out.pdf"));
        byte[] blank = blankDoc(5);

        List<Bookmark> tree = new java.util.ArrayList<>();
        tree.add(new Bookmark("Deep parent", 0,
                List.of(new Bookmark("Deep child", 1, List.of(), ActionType.GOTO, Optional.empty(), Optional.empty())),
                ActionType.GOTO, Optional.empty(), Optional.empty()));
        tree.add(new Bookmark("Remote", 2, List.of(), ActionType.REMOTE_GOTO, Optional.empty(), Optional.of("other.pdf")));
        tree.add(new Bookmark("LaunchMe", -1, List.of(), ActionType.LAUNCH, Optional.empty(), Optional.of("reader.exe")));
        tree.add(new Bookmark("Web", -1, List.of(), ActionType.URI, Optional.of("https://example.org/"), Optional.empty()));
        tree.add(new Bookmark("NoDest", -1, List.of(), ActionType.GOTO, Optional.empty(), Optional.empty()));
        tree.add(new Bookmark("第十二章", 3, List.of(), ActionType.GOTO, Optional.empty(), Optional.empty()));

        if (Boolean.getBoolean("jp20.extra") || "true".equals(System.getenv("JP20_EXTRA"))) {
            tree.add(xyzBookmark());
            tree.add(closedParent());
        }

        try (PdfDocument doc = PdfDocument.open(blank)) {
            PdfBookmarkEditor.setBookmarks(doc, tree, out);
        }
        System.out.println("WROTE " + out + " bytes=" + Files.size(out));

        try (PdfDocument doc = PdfDocument.open(out)) {
            System.out.println("REOPEN PAGES " + doc.pageCount());
            for (Bookmark bm : doc.bookmarks()) {
                OutlineProbeMain.dump(bm, 0);
            }
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Bookmark ext(String title, int page, List<Bookmark> kids, String view, List<Float> params, int count) throws Exception {
        Class<?> vt = Class.forName("stirling.software.jpdfium.doc.ViewType");
        Object viewVal = Enum.valueOf((Class<Enum>) vt, view);
        var ctor = Bookmark.class.getConstructor(String.class, int.class, List.class, ActionType.class,
                Optional.class, Optional.class, vt, List.class, int.class);
        return ctor.newInstance(title, page, kids, ActionType.GOTO,
                Optional.empty(), Optional.empty(), viewVal, params, count);
    }

    private static Bookmark xyzBookmark() throws Exception {
        return ext("XYZspot", 4, List.of(), "XYZ", List.of(72f, 700f, 2.5f), 0);
    }

    private static Bookmark closedParent() throws Exception {
        Bookmark kid = ext("Closed kid", 1, List.of(), "FIT_H", List.of(750f), 0);
        return ext("ClosedParent", 0, List.of(kid), "FIT", List.of(), -1);
    }

    static byte[] blankDoc(int pages) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            for (int i = 0; i < pages; i++) {
                doc.addPage(new PDPage(PDRectangle.LETTER));
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }
}
