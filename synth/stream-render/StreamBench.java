import java.awt.image.BufferedImage;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.ThreadMXBean;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfRenderer;
import stirling.software.jpdfium.model.ColorType;

/**
 * Scaling bench for ghfeat-perf stream-render: peak-heap delta and
 * wall/process-CPU per rep for renderCombinedImage(Iterable) and
 * renderToMultiPageTiff(Path) at 200 pages. Baseline retains every
 * rendered page image; candidate draws/streams one page at a time.
 * Usage: StreamBench <fixture.pdf> <dpi> <reps>
 */
public class StreamBench {
    private static final MemoryMXBean MEM = ManagementFactory.getMemoryMXBean();
    private static final ThreadMXBean THREAD = ManagementFactory.getThreadMXBean();

    private interface Call {
        void run() throws Exception;
    }

    private static long heapMb() {
        return MEM.getHeapMemoryUsage().getUsed() >> 20;
    }

    private static long[] gcTotals() {
        long count = 0;
        long timeMs = 0;
        for (var gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            count += gc.getCollectionCount();
            timeMs += gc.getCollectionTime();
        }
        return new long[] {count, timeMs};
    }

    private static void rep(String label, int i, Call call) throws Exception {
        System.gc();
        Thread.sleep(50);
        long base = heapMb();
        AtomicBoolean stop = new AtomicBoolean();
        AtomicLong peak = new AtomicLong(base);
        Thread sampler = new Thread(() -> {
            while (!stop.get()) {
                peak.accumulateAndGet(heapMb(), Math::max);
                try {
                    Thread.sleep(2);
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
        sampler.setDaemon(true);
        long[] gc0 = gcTotals();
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
        long[] gc1 = gcTotals();
        System.out.printf("BENCH %s rep%d wall=%.1fms cpu=%.1fms peakDeltaMb=%d gcCount=%d gcTimeMs=%d%n",
                label, i, (t1 - t0) / 1e6, (cpu1 - cpu0) / 1e6, peak.get() - base,
                gc1[0] - gc0[0], gc1[1] - gc0[1]);
    }

    public static void main(String[] args) throws Exception {
        Path fixture = Path.of(args[0]);
        float dpi = Float.parseFloat(args[1]);
        int reps = Integer.parseInt(args[2]);
        try (PdfDocument doc = PdfDocument.open(fixture)) {
            PdfRenderer renderer = doc.renderer();
            int count = doc.pageCount();
            List<Integer> indices = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                indices.add(i);
            }
            System.out.println("BENCH pages=" + count + " dpi=" + dpi);
            rep("warmup", 0, () -> {
                BufferedImage c = renderer.renderCombinedImage(indices, dpi, ColorType.RGB);
                if (c.getHeight() <= 0) throw new IllegalStateException();
            });
            for (int r = 1; r <= reps; r++) {
                rep("combined", r, () -> {
                    BufferedImage c = renderer.renderCombinedImage(indices, dpi, ColorType.RGB);
                    if (c.getHeight() <= 0) throw new IllegalStateException();
                });
                Path tiff = Files.createTempFile("ghfeat-bench", ".tiff");
                try {
                    rep("tiff", r, () -> renderer.renderToMultiPageTiff(tiff, dpi));
                } finally {
                    Files.deleteIfExists(tiff);
                }
            }
        }
    }
}
