package stirling.software.jpdfium.jp20;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.panama.*;

import java.lang.foreign.*;
import java.nio.file.*;
import java.util.*;

public final class ImgProbe2 {
    private ImgProbe2() {}

    static String px(byte[] b, long off) {
        if (b == null || off < 0 || off + 4 > b.length) return "?off=" + off + " len=" + (b == null ? -1 : b.length);
        return hex(Arrays.copyOfRange(b, (int) off, (int) off + 4), 4);
    }

    static String hex(byte[] b, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(n, b.length); i++) sb.append(String.format("%02x", b[i]));
        return sb.toString();
    }

    static byte[] bitmapBytes(MemorySegment bmp, int[] whs) {
        try {
            int w = (int) PageEditBindings.FPDFBitmap_GetWidth.invokeExact(bmp);
            int h = (int) PageEditBindings.FPDFBitmap_GetHeight.invokeExact(bmp);
            int stride = (int) PageEditBindings.FPDFBitmap_GetStride.invokeExact(bmp);
            whs[0] = w; whs[1] = h; whs[2] = stride;
            if (w <= 0 || h <= 0 || stride <= 0) return null;
            MemorySegment buf = (MemorySegment) PageEditBindings.FPDFBitmap_GetBuffer.invokeExact(bmp);
            return buf.reinterpret((long) stride * h).toArray(ValueLayout.JAVA_BYTE);
        } catch (Throwable t) { return null; }
    }

    public static void main(String[] args) throws Exception {
        NativeLoader.ensureLoaded();
        Path zoo = ImgProbe.findUp("subagents/jp20-imgapi/zoo").resolve("subagents/jp20-imgapi/zoo");
        String[] cases = {"01-flate-rgb8", "03-flate-cmyk8", "10-ascii85-flate-rgb", "12-smask-rgb",
                "13-imagemask", "17-flipped-rgb", "19-decode-inverted-gray", "21-gray16-flate",
                "02-flate-gray8", "04-flate-gray1", "20-indexed-rgb", "06-dct-rgb", "15-form-nested", "14-inline-rgb"};
        for (String stem : cases) {
            Path pdf = zoo.resolve(stem + ".pdf");
            System.out.println("== " + stem);
            try (PdfDocument doc = PdfDocument.open(pdf); PdfPage page = doc.page(0)) {
                MemorySegment rawPage = page.rawHandle();
                int count = (int) PageEditBindings.FPDFPage_CountObjects.invokeExact(rawPage);
                System.out.println("  topLevelObjects=" + count);
                for (int i = 0; i < count; i++) {
                    MemorySegment obj = (MemorySegment) PageEditBindings.FPDFPage_GetObject.invokeExact(rawPage, i);
                    int type = (int) PageEditBindings.FPDFPageObj_GetType.invokeExact(obj);
                    System.out.println("  obj[" + i + "] type=" + type);
                    if (type == 5) {
                        int fc = PageEditBindings.formTraversalAvailable()
                                ? (int) PageEditBindings.FPDFFormObj_CountObjects.invokeExact(obj) : -1;
                        System.out.println("    form children=" + fc);
                        if (fc > 0) probeImage(doc.rawHandle(), rawPage, PageEditBindings.formObject(obj, 0), "formChild0");
                        continue;
                    }
                    if (type != 3) continue;
                    probeImage(doc.rawHandle(), rawPage, obj, "img");
                }
            } catch (Throwable t) { System.out.println("  THREW " + t); }
        }
    }

    static void probeImage(MemorySegment rawDoc, MemorySegment rawPage, MemorySegment obj, String tag) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment meta = arena.allocate(ImageObjBindings.IMAGE_METADATA_LAYOUT);
            int ok = (int) ImageObjBindings.FPDFImageObj_GetImageMetadata.invokeExact(obj, rawPage, meta);
            System.out.printf("  %s meta ok=%d w=%d h=%d hdpi=%f vdpi=%f bpp=%d cs=%d mcid=%d%n", tag, ok,
                    meta.get(ValueLayout.JAVA_INT, 0), meta.get(ValueLayout.JAVA_INT, 4),
                    meta.get(ValueLayout.JAVA_FLOAT, 8), meta.get(ValueLayout.JAVA_FLOAT, 12),
                    meta.get(ValueLayout.JAVA_INT, 16), meta.get(ValueLayout.JAVA_INT, 20),
                    meta.get(ValueLayout.JAVA_INT, 24));
            int fc = (int) ImageObjBindings.FPDFImageObj_GetImageFilterCount.invokeExact(obj);
            StringBuilder filters = new StringBuilder("filters(count=" + fc + "):");
            for (int f = 0; f < fc; f++) {
                long needed = (long) ImageObjBindings.FPDFImageObj_GetImageFilter.invokeExact(obj, f, MemorySegment.NULL, 0L);
                MemorySegment buf = arena.allocate(Math.max(needed, 1));
                long written = (long) ImageObjBindings.FPDFImageObj_GetImageFilter.invokeExact(obj, f, buf, Math.max(needed, 1));
                filters.append(" [").append(FfmHelper.fromByteString(buf, written)).append(']');
            }
            System.out.println("  " + filters);
            Object transp = "n/a";
            try {
                if (ImageObjBindings.FPDFImageObj_HasTransparency != null)
                    transp = (int) ImageObjBindings.FPDFImageObj_HasTransparency.invokeExact(obj);
            } catch (Throwable t) { transp = "THREW " + t; }
            System.out.println("  hasTransparency=" + transp);
            long rawLen = (long) ImageObjBindings.FPDFImageObj_GetImageDataRaw.invokeExact(obj, MemorySegment.NULL, 0L);
            long decLen = (long) ImageObjBindings.FPDFImageObj_GetImageDataDecoded.invokeExact(obj, MemorySegment.NULL, 0L);
            System.out.println("  rawLen=" + rawLen + " decodedLen=" + decLen + " (long-handle sizes)");
            System.out.println("  rawLenNative=" + ImageObjBindings.imageDataRawLength(obj)
                    + " decodedLenNative=" + ImageObjBindings.imageDataDecodedLength(obj));
            if (decLen > 0 && decLen < 100000) {
                MemorySegment buf = arena.allocate(decLen);
                long w = (long) ImageObjBindings.FPDFImageObj_GetImageDataDecoded.invokeExact(obj, buf, decLen);
                byte[] b = buf.asSlice(0, w).toArray(ValueLayout.JAVA_BYTE);
                System.out.println("  decodedBytes head=" + hex(b, 24)
                        + " tail=" + (b.length >= 12 ? hex(Arrays.copyOfRange(b, b.length - 12, b.length), 12) : hex(b, b.length)));
            }
            int[] whs = new int[3];
            MemorySegment bmp = (MemorySegment) ImageObjBindings.FPDFImageObj_GetBitmap.invokeExact(obj);
            if (bmp.equals(MemorySegment.NULL)) System.out.println("  GetBitmap=NULL");
            else {
                try {
                    byte[] b = bitmapBytes(bmp, whs);
                    System.out.printf("  GetBitmap %dx%d stride=%d len=%s head=%s px0=%s pxTR=%s pxBL=%s pxBR=%s%n",
                            whs[0], whs[1], whs[2], b == null ? "null" : b.length, b == null ? "" : hex(b, 16),
                            px(b, 0), px(b, (whs[0] - 1) * 4L),
                            px(b, (long) (whs[1] - 1) * whs[2]),
                            px(b, (long) (whs[1] - 1) * whs[2] + (whs[0] - 1) * 4L));
                } finally { PageEditBindings.FPDFBitmap_Destroy.invokeExact(bmp); }
            }
            MemorySegment rbmp = (MemorySegment) ImageObjBindings.FPDFImageObj_GetRenderedBitmap.invokeExact(rawDoc, rawPage, obj);
            if (rbmp.equals(MemorySegment.NULL)) System.out.println("  GetRenderedBitmap=NULL");
            else {
                try {
                    byte[] b = bitmapBytes(rbmp, whs);
                    System.out.printf("  GetRenderedBitmap %dx%d stride=%d len=%s head=%s%n",
                            whs[0], whs[1], whs[2], b == null ? "null" : b.length, b == null ? "" : hex(b, 16));
                } finally { PageEditBindings.FPDFBitmap_Destroy.invokeExact(rbmp); }
            }
        } catch (Throwable t) { System.out.println("  probe THREW " + t); t.printStackTrace(System.out); }
    }
}
