package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.ActionBindings;
import stirling.software.jpdfium.panama.BookmarkBindings;
import stirling.software.jpdfium.panama.DocBindings;
import stirling.software.jpdfium.panama.FfmHelper;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import stirling.software.jpdfium.exception.JPDFiumException;

/**
 * Navigate the bookmark (outline) tree of a PDF document.
 *
 * <pre>{@code
 * try (var doc = PdfDocument.open(Path.of("book.pdf"))) {
 *     MemorySegment rawDoc = JpdfiumLib.docRawHandle(doc.nativeHandle());
 *     List<Bookmark> bookmarks = PdfBookmarks.list(rawDoc);
 *     for (Bookmark bm : bookmarks) {
 *         System.out.printf("  %s -> page %d%n", bm.title(), bm.pageIndex());
 *     }
 * }
 * }</pre>
 */
public final class PdfBookmarks {

    /** Maximum tree depth to prevent infinite loops from circular references. */
    private static final int MAX_DEPTH = 100;

    private PdfBookmarks() {}

    /**
     * Returns the full bookmark tree for the document.
     *
     * @param rawDocSegment raw FPDF_DOCUMENT segment
     * @return root-level bookmarks (each may have children)
     */
    public static List<Bookmark> list(MemorySegment rawDocSegment) {
        Set<Long> visited = new HashSet<>();
        return collectChildren(rawDocSegment, MemorySegment.NULL, 0, visited, pageCount(rawDocSegment));
    }

    private static int pageCount(MemorySegment rawDocSegment) {
        try {
            return (int) DocBindings.FPDF_GetPageCount.invokeExact(rawDocSegment);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return 0;
        }
    }

    /** PDFium returns integer destinations (e.g */
    private static int boundedPageIndex(int pageIndex, int pageCount) {
        return pageIndex >= 0 && pageIndex < pageCount ? pageIndex : -1;
    }

    /**
     * Find a bookmark by its exact title.
     *
     * @param rawDocSegment raw FPDF_DOCUMENT segment
     * @param title         the title to search for (UTF-16LE internally)
     * @return the matching bookmark, or empty if not found
     */
    public static Optional<Bookmark> find(MemorySegment rawDocSegment, String title) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment titleSegment = FfmHelper.toWideString(arena, title);
            MemorySegment bookmarkSegment;
            try {
                bookmarkSegment = (MemorySegment) BookmarkBindings.FPDFBookmark_Find.invokeExact(rawDocSegment, titleSegment);
            } catch (Throwable t) {
                throw new JPDFiumException("FPDFBookmark_Find failed", t);
            }

            if (bookmarkSegment.equals(MemorySegment.NULL)) return Optional.empty();
            Set<Long> visited = new HashSet<>();
            return Optional.of(toBookmark(rawDocSegment, bookmarkSegment, 0, visited, pageCount(rawDocSegment)));
        }
    }

    private static List<Bookmark> collectChildren(MemorySegment rawDocSegment, MemorySegment parentBookmark, int depth, Set<Long> visited, int pageCount) {
        if (depth > MAX_DEPTH || BookmarkBindings.FPDFBookmark_GetFirstChild == null) return Collections.emptyList();

        List<Bookmark> result = new ArrayList<>();
        MemorySegment childBookmark;
        try {
            childBookmark = (MemorySegment) BookmarkBindings.FPDFBookmark_GetFirstChild.invokeExact(rawDocSegment, parentBookmark);
        } catch (Throwable t) {
            throw new JPDFiumException("FPDFBookmark_GetFirstChild failed", t);
        }

        while (!childBookmark.equals(MemorySegment.NULL)) {
            long addr = childBookmark.address();
            if (!visited.add(addr)) {
                break; // Cycle detected in bookmark chain
            }
            result.add(toBookmark(rawDocSegment, childBookmark, depth, visited, pageCount));
            try {
                childBookmark = (MemorySegment) BookmarkBindings.FPDFBookmark_GetNextSibling.invokeExact(rawDocSegment, childBookmark);
            } catch (Throwable t) {
                throw new JPDFiumException("FPDFBookmark_GetNextSibling failed", t);
            }
        }
        return Collections.unmodifiableList(result);
    }

    private static Bookmark toBookmark(MemorySegment rawDocSegment, MemorySegment bookmarkSegment, int depth, Set<Long> visited, int pageCount) {
        String title = getTitle(bookmarkSegment);
        int pageIndex = -1;
        ActionType actionType = ActionType.UNSUPPORTED;
        Optional<String> uri = Optional.empty();
        Optional<String> filePath = Optional.empty();
        ViewType viewType = ViewType.UNKNOWN;
        List<Float> destParams = List.of();
        int count = getCount(bookmarkSegment);

        MemorySegment actionSegment;
        try {
            actionSegment = (MemorySegment) BookmarkBindings.FPDFBookmark_GetAction.invokeExact(bookmarkSegment);
        } catch (Throwable t) {
            throw new JPDFiumException("FPDFBookmark_GetAction failed", t);
        }

        if (!actionSegment.equals(MemorySegment.NULL)) {
            try {
                long type = (long) ActionBindings.FPDFAction_GetType.invokeExact(actionSegment);
                actionType = ActionType.fromCode(type);
            } catch (Throwable t) {
                throw new JPDFiumException("FPDFAction_GetType failed", t);
            }

            switch (actionType) {
                case GOTO -> {
                    MemorySegment destSegment;
                    try {
                        destSegment = (MemorySegment) ActionBindings.FPDFAction_GetDest.invokeExact(rawDocSegment, actionSegment);
                    } catch (Throwable t) {
                        throw new JPDFiumException(t);
                    }
                    if (!destSegment.equals(MemorySegment.NULL)) {
                        pageIndex = boundedPageIndex(getDestPageIndex(rawDocSegment, destSegment), pageCount);
                        DestView view = getDestView(destSegment);
                        viewType = view.viewType();
                        destParams = view.params();
                    }
                }
                case URI -> uri = Optional.ofNullable(getActionUri(rawDocSegment, actionSegment));
                case LAUNCH, REMOTE_GOTO, EMBEDDED_GOTO ->
                        filePath = Optional.ofNullable(getActionFilePath(actionSegment));
                default -> {}
            }
        } else {
            MemorySegment destSegment;
            try {
                destSegment = (MemorySegment) BookmarkBindings.FPDFBookmark_GetDest.invokeExact(rawDocSegment, bookmarkSegment);
            } catch (Throwable t) {
                throw new JPDFiumException("FPDFBookmark_GetDest failed", t);
            }
            if (!destSegment.equals(MemorySegment.NULL)) {
                actionType = ActionType.GOTO;
                pageIndex = boundedPageIndex(getDestPageIndex(rawDocSegment, destSegment), pageCount);
                DestView view = getDestView(destSegment);
                viewType = view.viewType();
                destParams = view.params();
            }
        }

        List<Bookmark> children = collectChildren(rawDocSegment, bookmarkSegment, depth + 1, visited, pageCount);
        return new Bookmark(title, pageIndex, children, actionType, uri, filePath, viewType, destParams, count);
    }

    private record DestView(ViewType viewType, List<Float> params) {}

    private static int getDestPageIndex(MemorySegment rawDocSegment, MemorySegment destSegment) {
        try {
            return (int) ActionBindings.FPDFDest_GetDestPageIndex.invokeExact(rawDocSegment, destSegment);
        } catch (Throwable t) {
            throw new JPDFiumException(t);
        }
    }

    private static DestView getDestView(MemorySegment destSegment) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment numParams = arena.allocate(ValueLayout.JAVA_LONG);
            MemorySegment params = arena.allocate(ValueLayout.JAVA_FLOAT, 4);
            long viewCode = (long) ActionBindings.FPDFDest_GetView.invokeExact(destSegment, numParams, params);
            long np = numParams.get(ValueLayout.JAVA_LONG, 0);
            List<Float> values = new ArrayList<>((int) Math.min(Math.max(np, 0), 4));
            for (int i = 0; i < np && i < 4; i++) {
                values.add(params.getAtIndex(ValueLayout.JAVA_FLOAT, i));
            }
            return new DestView(ViewType.fromCode(viewCode), values);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return new DestView(ViewType.UNKNOWN, List.of());
        }
    }

    private static int getCount(MemorySegment bookmarkSegment) {
        if (BookmarkBindings.FPDFBookmark_GetCount == null) return 0;
        try {
            return (int) BookmarkBindings.FPDFBookmark_GetCount.invokeExact(bookmarkSegment);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return 0;
        }
    }

    private static String getTitle(MemorySegment bookmarkSegment) {
        try (Arena arena = Arena.ofConfined()) {
            long needed;
            try {
                needed = (long) BookmarkBindings.FPDFBookmark_GetTitle.invokeExact(bookmarkSegment,
                        MemorySegment.NULL, 0L);
            } catch (Throwable t) {
                throw new JPDFiumException(t);
            }
            if (needed <= 2) return "";

            MemorySegment bufferSegment = arena.allocate(needed);
            try {
                long _ = (long) BookmarkBindings.FPDFBookmark_GetTitle.invokeExact(bookmarkSegment, bufferSegment, needed);
            } catch (Throwable t) {
                throw new JPDFiumException(t);
            }
            return FfmHelper.fromWideString(bufferSegment, needed);
        }
    }

    private static String getActionUri(MemorySegment rawDocSegment, MemorySegment actionSegment) {
        try (Arena arena = Arena.ofConfined()) {
            long needed;
            try {
                needed = (long) ActionBindings.FPDFAction_GetURIPath.invokeExact(rawDocSegment, actionSegment,
                        MemorySegment.NULL, 0L);
            } catch (Throwable t) {
                throw new JPDFiumException(t);
            }
            if (needed <= 1) return null;

            MemorySegment bufferSegment = arena.allocate(needed);
            try {
                long _ = (long) ActionBindings.FPDFAction_GetURIPath.invokeExact(rawDocSegment, actionSegment, bufferSegment, needed);
            } catch (Throwable t) {
                throw new JPDFiumException(t);
            }
            return decodePdfTextBytes(bufferSegment, (int) needed - 1);
        }
    }

    private static String getActionFilePath(MemorySegment actionSegment) {
        try (Arena arena = Arena.ofConfined()) {
            long needed;
            try {
                needed = (long) ActionBindings.FPDFAction_GetFilePath.invokeExact(actionSegment,
                        MemorySegment.NULL, 0L);
            } catch (Throwable t) {
                throw new JPDFiumException(t);
            }
            if (needed <= 1) return null;

            MemorySegment bufferSegment = arena.allocate(needed);
            try {
                long _ = (long) ActionBindings.FPDFAction_GetFilePath.invokeExact(actionSegment, bufferSegment, needed);
            } catch (Throwable t) {
                throw new JPDFiumException(t);
            }
            return decodePdfTextBytes(bufferSegment, (int) needed - 1);
        }
    }

    /** Decode a PDF text string's raw bytes */
    private static String decodePdfTextBytes(MemorySegment bufferSegment, int byteLen) {
        if (byteLen <= 0) return "";
        byte[] data = bufferSegment.asSlice(0, byteLen).toArray(ValueLayout.JAVA_BYTE);
        if (byteLen >= 2 && data[0] == (byte) 0xFE && data[1] == (byte) 0xFF) {
            return new String(data, 2, byteLen - 2, StandardCharsets.UTF_16BE);
        }
        return new String(data, StandardCharsets.UTF_8);
    }
}
