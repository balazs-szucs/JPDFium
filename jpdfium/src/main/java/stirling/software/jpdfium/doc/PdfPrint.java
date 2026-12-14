package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.model.PageSize;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.panama.DocBindings;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.panama.PageEditBindings;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Objects;

/**
 * Print preparation utilities: saddle-stitch booklet imposition.
 *
 * <p>Each output side is one landscape sheet with two scaled source pages side by
 * side, ordered so that folding and trimming the sheets yields the source pages
 * in reading order. A document with an odd page count is padded with blank pages
 * up to a multiple of four.
 *
 * <pre>{@code
 * try (PdfDocument doc = PdfDocument.open(Path.of("document.pdf"));
 *      PdfDocument booklet = PdfPrint.booklet(doc, BookletOptions.builder()
 *          .sheetSize(PageSize.A3)
 *          .build())) {
 *     booklet.save(Path.of("booklet.pdf"));
 * }
 * }</pre>
 */
public final class PdfPrint {

    private static final float CREEP_POINTS_PER_SHEET = 0.25f;

    private PdfPrint() {}

    /**
     * Create a saddle-stitch booklet using default A3 sheets and left binding.
     *
     * @param doc the source document
     * @return new document with pages arranged for booklet printing
     */
    public static PdfDocument booklet(PdfDocument doc) {
        return booklet(doc, BookletOptions.builder().build());
    }

    /**
     * Create a saddle-stitch booklet with custom sheet size, binding and creep.
     *
     * @param doc     the source document
     * @param options booklet options
     * @return new document with pages arranged for booklet printing
     */
    public static PdfDocument booklet(PdfDocument doc, BookletOptions options) {
        Objects.requireNonNull(doc, "doc");
        Objects.requireNonNull(options, "options");
        int srcPages = doc.pageCount();
        if (srcPages == 0) {
            throw new IllegalArgumentException("Document has no pages");
        }

        int padded = ((srcPages + 3) / 4) * 4;
        int sheets = padded / 4;
        float sheetW = options.sheetSize().width();
        float sheetH = options.sheetSize().height();
        if (sheetW < sheetH) {
            float swap = sheetW;
            sheetW = sheetH;
            sheetH = swap;
        }

        PdfDocument result = PdfDocument.createEmpty();
        try {
            for (int sheet = 0; sheet < sheets; sheet++) {
                float creep = options.creepCompensation()
                        ? CREEP_POINTS_PER_SHEET * sheet : 0f;
                int[] front = sideOrder(padded, sheet, true, options.binding());
                int[] back = sideOrder(padded, sheet, false, options.binding());
                appendSide(result, doc, front[0], front[1], srcPages, sheetW, sheetH, creep);
                appendSide(result, doc, back[0], back[1], srcPages, sheetW, sheetH, creep);
            }
            return result;
        } catch (RuntimeException | Error e) {
            result.close();
            throw e;
        }
    }

    private static int[] sideOrder(int padded, int sheet, boolean front, Binding binding) {
        int left;
        int right;
        if (front) {
            left = padded - 1 - 2 * sheet;
            right = 2 * sheet;
        } else {
            left = 2 * sheet + 1;
            right = padded - 2 - 2 * sheet;
        }
        return binding == Binding.RIGHT ? new int[] {right, left} : new int[] {left, right};
    }

    private static void appendSide(PdfDocument out, PdfDocument source, int leftIndex, int rightIndex,
            int sourcePages, float sheetW, float sheetH, float creep) {
        byte[] sidePdf = renderSide(source, leftIndex, rightIndex, sourcePages, sheetW, sheetH, creep);
        try (PdfDocument side = PdfDocument.open(sidePdf)) {
            if (side.pageCount() != 1) {
                throw new JPDFiumException("Booklet side has " + side.pageCount() + " pages, expected 1");
            }
            int insertAt = pageCount(out.rawHandle());
            boolean imported = PdfPageImporter.importPagesByIndex(
                    out.rawHandle(), side.rawHandleForRead(), new int[] {0}, insertAt);
            if (!imported) {
                throw new JPDFiumException("Failed to append booklet side " + insertAt);
            }
        }
    }

    private static byte[] renderSide(PdfDocument source, int leftIndex, int rightIndex,
            int sourcePages, float sheetW, float sheetH, float creep) {
        try (PdfDocument pair = PdfDocument.createEmpty()) {
            MemorySegment rawPair = pair.rawHandle();
            addHalf(rawPair, source, leftIndex, sourcePages, sheetW / 2f, sheetH);
            addHalf(rawPair, source, rightIndex, sourcePages, sheetW / 2f, sheetH);
            if (creep > 0f) {
                applyCreep(pair, 0, true, creep);
                applyCreep(pair, 1, false, creep);
            }
            return PdfPageImporter.importNPagesToOne(rawPair, sheetW, sheetH, 2, 1);
        }
    }

    private static void addHalf(MemorySegment rawPair, PdfDocument source, int sourceIndex,
            int sourcePages, float blankWidth, float blankHeight) {
        int insertAt = pageCount(rawPair);
        if (sourceIndex >= 0 && sourceIndex < sourcePages) {
            boolean ok = PdfPageImporter.importPagesByIndex(
                    rawPair, source.rawHandleForRead(), new int[] {sourceIndex}, insertAt);
            if (!ok) {
                throw new JPDFiumException("Failed to import source page " + sourceIndex);
            }
            return;
        }
        MemorySegment blank = PdfPageEditor.newPage(rawPair, insertAt, blankWidth, blankHeight);
        try {
            PageEditBindings.FPDF_ClosePage.invokeExact(blank);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            throw new JPDFiumException("Failed to close blank booklet page", t);
        }
    }

    /**
     * Shrink a half slightly toward the spine for inner sheets. The page box grows
     * by {@code creep} on the spine side and left-hand content shifts with it, so
     * nothing is clipped and NUp scales the page down by that small amount.
     */
    private static void applyCreep(PdfDocument pair, int pageIndex, boolean leftHalf, float creep) {
        try (var page = pair.page(pageIndex)) {
            float width = page.size().width();
            float height = page.size().height();
            page.setMediaBox(new Rect(0f, 0f, width + creep, height));
            if (!leftHalf) {
                return;
            }
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment matrix = arena.allocate(PageEditBindings.FS_MATRIX_LAYOUT);
                matrix.set(ValueLayout.JAVA_FLOAT, 0, 1f);
                matrix.set(ValueLayout.JAVA_FLOAT, 4, 0f);
                matrix.set(ValueLayout.JAVA_FLOAT, 8, 0f);
                matrix.set(ValueLayout.JAVA_FLOAT, 12, 1f);
                matrix.set(ValueLayout.JAVA_FLOAT, 16, creep);
                matrix.set(ValueLayout.JAVA_FLOAT, 20, 0f);
                MemorySegment clip = arena.allocate(PageEditBindings.FS_RECTF_LAYOUT);
                clip.set(ValueLayout.JAVA_FLOAT, 0, 0f);
                clip.set(ValueLayout.JAVA_FLOAT, 4, 0f);
                clip.set(ValueLayout.JAVA_FLOAT, 8, width + creep);
                clip.set(ValueLayout.JAVA_FLOAT, 12, height);
                int ok = (int) PageEditBindings.FPDFPage_TransFormWithClip.invokeExact(
                        page.rawHandle(), matrix, clip);
                if (ok == 0) {
                    throw new JPDFiumException("Failed to apply booklet creep transform");
                }
            } catch (JPDFiumException e) {
                throw e;
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                throw new JPDFiumException("Failed to apply booklet creep transform", t);
            }
        }
    }

    private static int pageCount(MemorySegment rawDoc) {
        try {
            return (int) DocBindings.FPDF_GetPageCount.invokeExact(rawDoc);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            throw new JPDFiumException("Failed to read page count", t);
        }
    }

    /** Binding side for booklet printing. */
    public enum Binding {
        LEFT,
        RIGHT
    }

    /** Options for booklet creation. */
    public static final class BookletOptions {
        private final PageSize sheetSizeValue;
        private final Binding bindingMode;
        private final boolean isCreepCompensated;

        private BookletOptions(Builder b) {
            this.sheetSizeValue = b.sheetSizeValue;
            this.bindingMode = b.bindingMode;
            this.isCreepCompensated = b.isCreepCompensated;
        }

        /** Landscape sheet size; portrait values are rotated. */
        public PageSize sheetSize() { return sheetSizeValue; }

        /** Binding edge; RIGHT swaps the two halves on every side. */
        public Binding binding() { return bindingMode; }

        /** Whether inner sheets are shifted slightly toward the spine. */
        public boolean creepCompensation() { return isCreepCompensated; }

        public static Builder builder() { return new Builder(); }

        public static final class Builder {
            private PageSize sheetSizeValue = PageSize.A3;
            private Binding bindingMode = Binding.LEFT;
            private boolean isCreepCompensated;

            private Builder() {}

            public Builder sheetSize(PageSize size) {
                this.sheetSizeValue = Objects.requireNonNull(size, "sheetSize");
                return this;
            }

            public Builder binding(Binding binding) {
                this.bindingMode = Objects.requireNonNull(binding, "binding");
                return this;
            }

            public Builder creepCompensation(boolean v) {
                this.isCreepCompensated = v;
                return this;
            }

            public BookletOptions build() { return new BookletOptions(this); }
        }
    }
}
