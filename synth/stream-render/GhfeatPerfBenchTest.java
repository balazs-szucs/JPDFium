package stirling.software.jpdfium;

import java.awt.image.BufferedImage;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Temporary scaling bench (ghfeat-perf agent 9). Not a correctness test:
 *  prints wall/cpu/peak-heap per rep for combined-image and TIFF renders. */
@EnabledIfEnvironmentVariable(named = "GHFEAT_BENCH", matches = "true")
class GhfeatPerfBenchTest {

    private static final MemoryMXBean MEM = ManagementFactory.getMemoryMXBean();
    private static final java.lang.management.ThreadMXBean THREAD =
            ManagementFactory.getThreadMXBean();

    private static long heapUsedMb() {
        return MEM.getHeapMemoryUsage().getUsed() >> 20;
    }

    private interface Call {
        void run() throws Exception;
    }

    private static void rep(String label, int i, Call call) throws Exception {
        System.gc();
        Thread.sleep(50);
        long base = heapUsedMb();
        AtomicBoolean stop = new AtomicBoolean();
        AtomicLong peak = new AtomicLong(base);
        Thread sampler = new Thread(() -> {
            while (!stop.get()) {
                peak.accumulateAndGet(heapUsedMb(), Math::max);
                try {
                    Thread.sleep(2);
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
        sampler.setDaemon(true);
        long cpu0 = THREAD.getCurrentThreadCpuTime();
        long t0 = System.nanoTime();
        sampler.start();
        try {
            call.run();
        } finally {
            stop.set(true);
            sampler.join(2000);
        }
        long cpu1 = THREAD.getCurrentThreadCpuTime();
        long t1 = System.nanoTime();
        System.out.printf("BENCH %s rep%d wall=%.1fms cpu=%.1fms peakDeltaMb=%d%n",
                label, i, (t1 - t0) / 1e6, (cpu1 - cpu0) / 1e6, peak.get() - base);
    }

    private static String prop(String name, String env, String def) {
        String v = System.getenv(env);
        if (v == null || v.isBlank()) {
            v = System.getProperty(name, def);
        }
        return v;
    }

    @Test
    void benchStreamRender() throws Exception {
        Path fixture = Path.of(prop("ghfeat.fixture", "GHFEAT_FIXTURE", ""));
        String mode = prop("ghfeat.mode", "GHFEAT_MODE", "both");
        int reps = Integer.parseInt(prop("ghfeat.reps", "GHFEAT_REPS", "3"));
        float dpi = Float.parseFloat(prop("ghfeat.dpi", "GHFEAT_DPI", "72"));
        try (PdfDocument doc = PdfDocument.open(fixture)) {
            PdfRenderer renderer = doc.renderer();
            int count = doc.pageCount();
            List<Integer> indices = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                indices.add(i);
            }
            System.out.println("BENCH fixture pages=" + count + " dpi=" + dpi + " mode=" + mode);
            // warmup
            rep(mode + "-warmup", 0, () -> {
                BufferedImage c = renderer.renderCombinedImage(indices, dpi,
                        stirling.software.jpdfium.model.ColorType.RGB);
                if (c.getHeight() <= 0) throw new IllegalStateException();
            });
            for (int i = 0; i < reps; i++) {
                if (mode.equals("both") || mode.equals("combined")) {
                    rep("combined-iterable", i + 1, () -> {
                        BufferedImage c = renderer.renderCombinedImage(indices, dpi,
                                stirling.software.jpdfium.model.ColorType.RGB);
                        if (c.getHeight() <= 0) throw new IllegalStateException();
                    });
                }
                if (mode.equals("both") || mode.equals("tiff")) {
                    Path tiff = Files.createTempFile("ghfeat-bench", ".tiff");
                    try {
                        rep("tiff-file", i + 1, () -> renderer.renderToMultiPageTiff(tiff, dpi));
                    } finally {
                        Files.deleteIfExists(tiff);
                    }
                }
            }
        }
    }
}
