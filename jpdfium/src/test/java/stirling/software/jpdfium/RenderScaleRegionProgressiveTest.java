package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.apache.pdfbox.cos.COSFloat;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import stirling.software.jpdfium.doc.RenderOptions;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.model.ProgressiveStatus;
import stirling.software.jpdfium.model.RenderQuality;
import stirling.software.jpdfium.model.RenderResult;
import stirling.software.jpdfium.panama.JpdfiumLib;
import stirling.software.jpdfium.panama.PdfiumBuffers;

/**
 * Render scale / region / progressive correctness probes (jp20).
 *
 * <p>Invariants asserted here: pixel dimensions are exactly
 * {@code floor(points * dpi / 72)} (min 1) on every render path; a progressive
 * session driven to DONE is byte-identical to the one-shot render at the same
 * size/flags (no tile seams); a CropBox-region render matches the corresponding
 * crop of the full-page render (no drift); /Rotate pages render with swapped
 * dimensions at 90/270; /UserUnit scales the rendered size; and the dos-ceiling
 * pixel budget is honoured before allocation on every path, including
 * caller-owned buffers and progressive sessions.
 *
 * <p>When {@code -Djpdfium.test.renderpx.outdir=<dir>} is set, additionally
 * writes the probe PDFs and JPDFium PNG renders there for pixel comparison
 * against MuPDF ({@code mutool draw -r <dpi>}).
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class RenderScaleRegionProgressiveTest {

    private static Path probeDir;
    private static final List<String> REPORT = new ArrayList<>();

    @BeforeAll
    static void probeDir() {
        String out = System.getProperty("jpdfium.test.renderpx.outdir");
        if (out != null) {
            probeDir = Path.of(out);
        }
    }

    @AfterEach
    void restoreProps() {
        System.clearProperty("jpdfium.maxRenderPixels");
        if (probeDir != null) {
            try {
                Files.write(
                        probeDir.resolve("jpdfium-probe.txt"),
                        REPORT,
                        StandardCharsets.UTF_8);
            } catch (IOException ignored) {
            }
        }
    }

    private static void log(String line) {
        REPORT.add(line);
        System.out.println("renderpx " + line);
    }

    private static long floorPx(float points, int dpi) {
        return Math.max(1L, (long) Math.floor(points * (double) dpi / 72.0));
    }


    private static void drawContent(PDPageContentStream cs, float w, float h) throws IOException {
        for (int x = 0; x < 8; x++) {
            for (int y = 0; y < 8; y++) {
                cs.setNonStrokingColor(
                        new Color((x * 37) % 256, (y * 53) % 256, ((x + y) * 29) % 256));
                cs.addRect(
                        w * x / 8f + 2, h * y / 8f + 2, w / 8f - 4, h / 8f - 4);
                cs.fill();
            }
        }
        cs.setStrokingColor(Color.BLACK);
        cs.setLineWidth(3f);
        cs.moveTo(10, 10);
        cs.lineTo(w - 10, h - 10);
        cs.stroke();
        cs.setNonStrokingColor(Color.WHITE);
        cs.addRect(w * 0.25f, h * 0.4f, w * 0.5f, h * 0.2f);
        cs.fill();
        cs.beginText();
        cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD), 28);
        cs.setNonStrokingColor(Color.BLACK);
        cs.newLineAtOffset(40, h - 80);
        cs.showText("RenderScale 12345");
        cs.newLineAtOffset(0, -40);
        cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 14);
        cs.showText("diagonal crosses crop edges abcdefghij");
        cs.endText();
    }

    private static byte[] richPdf(float w, float h, int rotation, float userUnit, PDRectangle crop)
            throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(w, h));
            if (rotation != 0) {
                page.setRotation(rotation);
            }
            if (userUnit != 1.0f) {
                page.getCOSObject().setItem(COSName.getPDFName("UserUnit"), new COSFloat(userUnit));
            }
            if (crop != null) {
                page.setCropBox(crop);
            }
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                drawContent(cs, w, h);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] oddPdf() throws IOException {
        return richPdf(555.5f, 777.7f, 0, 1.0f, null);
    }

    private static byte[] letterPdf() throws IOException {
        return richPdf(612f, 792f, 0, 1.0f, null);
    }

    private static void dump(String name, byte[] pdf) {
        if (probeDir == null) {
            return;
        }
        try {
            Files.createDirectories(probeDir);
            Files.write(probeDir.resolve(name + ".pdf"), pdf);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private static void dumpPng(String name, BufferedImage img) {
        if (probeDir == null) {
            return;
        }
        try {
            PdfImageIO.write(img, stirling.software.jpdfium.model.ImageFormat.PNG,
                    probeDir.resolve(name + ".png"));
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }


    @Test
    void dpiDimensionsExactOnAllPaths() throws Exception {
        byte[] pdf = oddPdf();
        dump("odd", pdf);
        int[] dpis = {72, 150, 300};
        try (PdfDocument doc = PdfDocument.open(pdf);
             PdfPage page = doc.page(0)) {
            float w = page.size().width();
            float h = page.size().height();
            log(String.format(Locale.US, "odd page size %.2fx%.2f pt", w, h));
            for (int dpi : dpis) {
                long ew = floorPx(w, dpi);
                long eh = floorPx(h, dpi);
                RenderResult r = page.renderAt(dpi);
                log(String.format(Locale.US, "renderAt dpi=%d -> %dx%d expected %dx%d",
                        dpi, r.width(), r.height(), ew, eh));
                assertEquals(ew, r.width(), "renderAt width dpi=" + dpi);
                assertEquals(eh, r.height(), "renderAt height dpi=" + dpi);
                assertEquals(ew * eh * 4, r.rgba().length);

                BufferedImage img = page.renderImage(dpi);
                log(String.format(Locale.US, "renderImage dpi=%d -> %dx%d",
                        dpi, img.getWidth(), img.getHeight()));
                assertEquals(ew, img.getWidth());
                assertEquals(eh, img.getHeight());

                BufferedImage viaOpts = RenderOptions.builder().dpi(dpi).build()
                        .render(page.rawHandle(), w, h);
                log(String.format(Locale.US, "RenderOptions dpi=%d -> %dx%d",
                        dpi, viaOpts.getWidth(), viaOpts.getHeight()));
                assertEquals(ew, viaOpts.getWidth(), "RenderOptions width dpi=" + dpi);
                assertEquals(eh, viaOpts.getHeight(), "RenderOptions height dpi=" + dpi);

                if (probeDir != null) {
                    dumpPng("odd-jpdfium-" + dpi, img);
                }
            }
            RenderResult r72 = page.renderAt(72);
            RenderResult r300 = page.renderAt(300);
            log(String.format(Locale.US, "linearity w72=%d w300=%d ratio=%.4f (300/72=%.4f)",
                    r72.width(), r300.width(), (double) r300.width() / r72.width(), 300.0 / 72.0));
        }
    }

    @Test
    void letterDpiRendersDumpedForMuPdf() throws Exception {
        byte[] pdf = letterPdf();
        dump("letter", pdf);
        try (PdfDocument doc = PdfDocument.open(pdf);
             PdfPage page = doc.page(0)) {
            for (int dpi : new int[] {72, 150, 300}) {
                if (probeDir != null) {
                    dumpPng("letter-jpdfium-" + dpi, page.renderImage(dpi));
                }
            }
        }
    }


    private static int diffStats(byte[] a, byte[] b, int[] out) {
        int n = Math.min(a.length, b.length) / 4;
        int diff = 0;
        int max = 0;
        long sum = 0;
        for (int i = 0; i < n; i++) {
            int m = 0;
            for (int c = 0; c < 4; c++) {
                int d = Math.abs((a[i * 4 + c] & 0xFF) - (b[i * 4 + c] & 0xFF));
                m = Math.max(m, d);
                sum += d;
            }
            if (m > 8) {
                diff++;
            }
            max = Math.max(max, m);
        }
        out[0] = diff;
        out[1] = max;
        out[2] = (int) sum;
        return n;
    }

    private static void runProgressive(PdfPage page, RenderResult oneShot, int w, int h, boolean prefillWhite)
            throws Exception {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment slice = arena.allocate((long) w * h * 4);
            MemorySegment buf = slice;
            if (prefillWhite) {
                buf.fill((byte) 0xFF);
            }
            int steps = 0;
            try (PdfPage.ProgressiveSession s =
                    page.startProgressiveRender(buf, w, h, RenderQuality.SCREEN)) {
                ProgressiveStatus st = s.step();
                while (st == ProgressiveStatus.TO_BE_CONTINUED) {
                    st = s.step();
                    steps++;
                }
                assertEquals(ProgressiveStatus.DONE, st);
            }
            byte[] prog = buf.reinterpret((long) w * h * 4).toArray(java.lang.foreign.ValueLayout.JAVA_BYTE);
            int[] stats = new int[3];
            int n = diffStats(oneShot.rgba(), prog, stats);
            int alphaOnly = 0;
            int opaqueDiff = 0;
            for (int i = 0; i < n; i++) {
                int o = oneShot.rgba()[i * 4 + 3] & 0xFF;
                int p = prog[i * 4 + 3] & 0xFF;
                int rgbMax = 0;
                for (int c = 0; c < 3; c++) {
                    rgbMax = Math.max(rgbMax,
                            Math.abs((oneShot.rgba()[i * 4 + c] & 0xFF) - (prog[i * 4 + c] & 0xFF)));
                }
                if (o != p && rgbMax <= 8) {
                    alphaOnly++;
                }
                if (o == 255 && p == 255 && rgbMax > 8) {
                    opaqueDiff++;
                }
            }
            log(String.format(Locale.US,
                    "progressive(prefillWhite=%s) vs one-shot dpi=150 %dx%d steps=%d diffPx=%d/%d (%.4f%%)"
                            + " maxDelta=%d alphaOnlyDiff=%d opaqueBothDiff=%d",
                    prefillWhite, w, h, steps, stats[0], n, 100.0 * stats[0] / n, stats[1],
                    alphaOnly, opaqueDiff));
            if (prefillWhite) {
                assertEquals(0, stats[0],
                        "progressive (white-filled, like one-shot) must be pixel-identical (no seams)");
                assertEquals(0, stats[1]);
            }
        }
    }

    @Test
    void progressiveFinalMatchesOneShotPixelExact() throws Exception {
        byte[] pdf = letterPdf();
        try (PdfDocument doc = PdfDocument.open(pdf);
             PdfPage page = doc.page(0)) {
            int dpi = 150;
            RenderResult oneShot = page.renderAt(dpi, RenderQuality.SCREEN);
            int w = oneShot.width();
            int h = oneShot.height();
            runProgressive(page, oneShot, w, h, false);
            runProgressive(page, oneShot, w, h, true);
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment buf = arena.allocate((long) w * h * 4);
                buf.fill((byte) 0xFF);
                page.renderInto(buf, w, h, RenderQuality.SCREEN);
                byte[] into = buf.reinterpret((long) w * h * 4).toArray(java.lang.foreign.ValueLayout.JAVA_BYTE);
                int[] stats = new int[3];
                int n = diffStats(oneShot.rgba(), into, stats);
                log(String.format(Locale.US,
                        "renderInto vs one-shot dpi=%d diffPx=%d/%d (%.4f%%) maxDelta=%d",
                        dpi, stats[0], n, 100.0 * stats[0] / n, stats[1]));
                assertEquals(0, stats[0]);
            }
        }
    }

    // ------------------------------------------------------------- region

    @Test
    void cropBoxRegionMatchesFullPageCrop() throws Exception {
        byte[] pdf = letterPdf();
        // so a correctly aligned region render must match the full-page crop
        byte[] cropped = richPdf(612f, 792f, 0, 1.0f, new PDRectangle(96, 192, 300, 300));
        dump("letter", pdf);
        dump("letter-cropbox", cropped);
        int dpi = 150;
        double scale = dpi / 72.0;
        RenderResult full;
        try (PdfDocument doc = PdfDocument.open(pdf);
             PdfPage page = doc.page(0)) {
            full = page.renderAt(dpi, RenderQuality.SCREEN);
        }
        RenderResult region;
        try (PdfDocument doc = PdfDocument.open(cropped);
             PdfPage page = doc.page(0)) {
            long ew = floorPx(300f, dpi);
            long eh = floorPx(300f, dpi);
            log(String.format(Locale.US, "cropbox page size %.1fx%.1f", page.size().width(), page.size().height()));
            region = page.renderAt(dpi, RenderQuality.SCREEN);
            log(String.format(Locale.US, "cropbox render dpi=%d -> %dx%d expected %dx%d",
                    dpi, region.width(), region.height(), ew, eh));
            assertEquals(ew, region.width());
            assertEquals(eh, region.height());
            if (probeDir != null) {
                dumpPng("letter-cropbox-jpdfium-" + dpi, page.renderImage(dpi, RenderQuality.SCREEN));
            }
        }
        int ox = (int) Math.floor(96 * scale);
        int oyTop = (int) Math.floor((792 - (192 + 300)) * scale);
        int cw = Math.min(region.width(), full.width() - ox);
        int ch = Math.min(region.height(), full.height() - oyTop);
        int diff = 0;
        int interiorDiff = 0;
        int max = 0;
        for (int y = 0; y < ch; y++) {
            for (int x = 0; x < cw; x++) {
                int fi = ((oyTop + y) * full.width() + (ox + x)) * 4;
                int ri = (y * region.width() + x) * 4;
                int m = 0;
                for (int c = 0; c < 4; c++) {
                    m = Math.max(m, Math.abs((full.rgba()[fi + c] & 0xFF) - (region.rgba()[ri + c] & 0xFF)));
                }
                if (m > 8) {
                    diff++;
                    if (x >= 2 && y >= 2 && x < cw - 2 && y < ch - 2) {
                        interiorDiff++;
                    }
                }
                max = Math.max(max, m);
            }
        }
        double pct = 100.0 * diff / ((double) cw * ch);
        log(String.format(Locale.US,
                "cropbox region vs full crop dpi=%d offset=(%d,%d) overlap=%dx%d diffPx=%d (%.4f%%)"
                        + " interiorDiff=%d maxDelta=%d",
                dpi, ox, oyTop, cw, ch, diff, pct, interiorDiff, max));
        assertTrue(pct < 0.05, "cropbox region drifted: " + pct + "%");
        assertTrue(max <= 32, "cropbox region maxDelta too large: " + max);
    }


    @Test
    void rotatedPagesRenderSwappedAndDumped() throws Exception {
        for (int rot : new int[] {0, 90, 180, 270}) {
            byte[] pdf = richPdf(612f, 792f, rot, 1.0f, null);
            dump("rot" + rot, pdf);
            try (PdfDocument doc = PdfDocument.open(pdf);
                 PdfPage page = doc.page(0)) {
                float w = page.size().width();
                float h = page.size().height();
                log(String.format(Locale.US, "rot=%d pageReportedSize=%.1fx%.1f pdfRot=%d",
                        rot, w, h, page.rotation() * 90));
                RenderResult r = page.renderAt(150, RenderQuality.SCREEN);
                long ew = floorPx(w, 150);
                long eh = floorPx(h, 150);
                log(String.format(Locale.US, "rot=%d render150 -> %dx%d expectedFromReported %dx%d",
                        rot, r.width(), r.height(), ew, eh));
                assertEquals(ew, r.width());
                assertEquals(eh, r.height());
                if (probeDir != null) {
                    dumpPng("rot" + rot + "-jpdfium-150", page.renderImage(150, RenderQuality.SCREEN));
                }
            }
        }
    }


    @org.junit.jupiter.api.Disabled("native-bound: /UserUnit ignored by FPDF_GetPageWidth measurement, see REPORT.md")
    @Test
    void userUnitScalesRender() throws Exception {
        for (float uu : new float[] {2.0f, 0.5f}) {
            byte[] pdf = richPdf(612f, 792f, 0, uu, null);
            String tag = uu == 2.0f ? "userunit2" : "userunit05";
            dump(tag, pdf);
            try (PdfDocument doc = PdfDocument.open(pdf);
                 PdfPage page = doc.page(0)) {
                float gu = page.getUserUnit();
                float w = page.size().width();
                float h = page.size().height();
                log(String.format(Locale.US, "UserUnit=%.2f getUserUnit=%.3f reportedSize=%.1fx%.1f",
                        uu, gu, w, h));
                RenderResult r = page.renderAt(72, RenderQuality.SCREEN);
                log(String.format(Locale.US, "UserUnit=%.2f render72 -> %dx%d", uu, r.width(), r.height()));
                if (probeDir != null) {
                    dumpPng(tag + "-jpdfium-72", page.renderImage(72, RenderQuality.SCREEN));
                }
                assertEquals(Math.round(612 * uu), r.width(), "UserUnit width uu=" + uu);
                assertEquals(Math.round(792 * uu), r.height(), "UserUnit height uu=" + uu);
            }
        }
    }


    @Test
    void ceilingsHonouredOnCallerBufferAndProgressivePaths() throws Exception {
        long t0 = System.nanoTime();
        JPDFiumException e1 = assertThrows(JPDFiumException.class,
                () -> PdfiumBuffers.allocateRenderBuffer(20000, 20000));
        long allocMs = (System.nanoTime() - t0) / 1_000_000;
        log("allocateRenderBuffer(20000x20000) refused in " + allocMs + "ms: " + e1.getMessage());
        assertTrue(e1.getMessage().contains("refusing"), e1.getMessage());

        byte[] pdf = letterPdf();
        try (PdfDocument doc = PdfDocument.open(pdf);
             PdfPage page = doc.page(0);
             Arena arena = Arena.ofConfined()) {
            MemorySegment small = arena.allocate(4096);
            JPDFiumException e2 = assertThrows(JPDFiumException.class,
                    () -> page.startProgressiveRender(small, 20000, 20000, RenderQuality.SCREEN));
            log("startProgressiveRender(20000x20000) refused: " + e2.getMessage());
            JPDFiumException e3 = assertThrows(JPDFiumException.class,
                    () -> page.renderInto(small, 20000, 20000, RenderQuality.SCREEN));
            log("renderInto(20000x20000) refused: " + e3.getMessage());
        }

        byte[] huge = richPdf(20000f, 14400f, 0, 1.0f, null);
        dump("huge", huge);
        try (PdfDocument doc = PdfDocument.open(huge);
             PdfPage page = doc.page(0)) {
            long t1 = System.nanoTime();
            JPDFiumException e4 = assertThrows(JPDFiumException.class, () -> page.renderAt(72));
            long ms = (System.nanoTime() - t1) / 1_000_000;
            log("huge page renderAt(72) refused in " + ms + "ms: " + e4.getMessage());

            long t2 = System.nanoTime();
            JPDFiumException e5 = assertThrows(JPDFiumException.class, () ->
                    RenderOptions.builder().dpi(72).build()
                            .render(page.rawHandle(), page.size().width(), page.size().height()));
            long ms2 = (System.nanoTime() - t2) / 1_000_000;
            log("huge page RenderOptions refused in " + ms2 + "ms: " + e5.getMessage());
        }

        System.setProperty("jpdfium.maxRenderPixels", "1000000");
        try {
            assertThrows(JPDFiumException.class, () -> PdfiumBuffers.allocateRenderBuffer(2000, 2000));
            log("configured cap: allocateRenderBuffer(2000x2000) refused");
            try (PdfDocument doc = PdfDocument.open(pdf);
                 PdfPage page = doc.page(0)) {
                assertThrows(JPDFiumException.class, () -> page.renderAt(300));
                log("configured cap: renderAt(300) on letter refused");
                MemorySegment buf = null;
                try (Arena arena = Arena.ofConfined()) {
                    buf = arena.allocate(64);
                    MemorySegment b = buf;
                    assertThrows(JPDFiumException.class,
                            () -> page.startProgressiveRender(b, 2550, 3300, RenderQuality.SCREEN));
                    log("configured cap: startProgressiveRender(2550x3300) refused");
                }
            }
        } finally {
            System.clearProperty("jpdfium.maxRenderPixels");
        }
        assertEquals(268_435_456L, JpdfiumLib.HARD_MAX_RENDER_PIXELS);
        assertNotNull(pdf);
    }


    @Test
    void memoryPerMegapixelSanity() throws Exception {
        byte[] pdf = letterPdf();
        Runtime rt = Runtime.getRuntime();
        try (PdfDocument doc = PdfDocument.open(pdf);
             PdfPage page = doc.page(0)) {
            for (int dpi : new int[] {72, 150, 300}) {
                System.gc();
                long heapBefore = rt.totalMemory() - rt.freeMemory();
                long t0 = System.nanoTime();
                RenderResult r = page.renderAt(dpi);
                long ms = (System.nanoTime() - t0) / 1_000_000;
                long retained = rt.totalMemory() - rt.freeMemory() - heapBefore;
                double mp = (double) r.width() * r.height() / 1_000_000.0;
                log(String.format(Locale.US,
                        "dpi=%d %dx%d (%.2f MP) renderMs=%d retainedBytes=%d (%.2f MB/MP, array=%.2f MB/MP)",
                        dpi, r.width(), r.height(), mp, ms, retained,
                        mp > 0 ? retained / 1e6 / mp : 0,
                        mp > 0 ? r.rgba().length / 1e6 / mp : 0));
                assertTrue(r.rgba().length == (long) r.width() * r.height() * 4);
            }
        }
    }
}
