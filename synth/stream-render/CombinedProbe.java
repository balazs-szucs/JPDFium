import java.awt.image.BufferedImage;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfRenderer;
import stirling.software.jpdfium.model.ColorType;

public class CombinedProbe {
    private static final MemoryMXBean MEM = ManagementFactory.getMemoryMXBean();

    private static long heapMb() {
        return MEM.getHeapMemoryUsage().getUsed() >> 20;
    }

    public static void main(String[] args) throws Exception {
        System.out.println("pid=" + ProcessHandle.current().pid());
        float dpi = 72;
        try (PdfDocument doc = PdfDocument.open(Path.of(args[0]))) {
            PdfRenderer renderer = doc.renderer();
            List<Integer> indices = new ArrayList<>();
            for (int i = 0; i < doc.pageCount(); i++) {
                indices.add(i);
            }
            AtomicBoolean stop = new AtomicBoolean();
            Thread sampler = new Thread(() -> {
                long last = -1;
                while (!stop.get()) {
                    long h = heapMb();
                    if (Math.abs(h - last) > 20) {
                        System.out.println("heapMb=" + h);
                        last = h;
                    }
                    try {
                        Thread.sleep(50);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            });
            sampler.setDaemon(true);
            sampler.start();
            BufferedImage c = renderer.renderCombinedImage(indices, dpi, ColorType.RGB);
            System.out.println("combined done " + c.getWidth() + "x" + c.getHeight() + " heapMb=" + heapMb());
            c = null;
            System.gc();
            Thread.sleep(200);
            System.out.println("after gc heapMb=" + heapMb());
            stop.set(true);
            System.out.println("holding for jmap, sleep 45s");
            Thread.sleep(45_000);
        }
    }
}
