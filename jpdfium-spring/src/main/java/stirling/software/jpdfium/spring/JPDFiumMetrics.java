package stirling.software.jpdfium.spring;

import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.PdfiumRuntime;
import stirling.software.jpdfium.panama.QpdfLib;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.jspecify.annotations.NullMarked;

/**
 * Binds JPDFium runtime live-resource counts, domain guard statistics, and the
 * QPDF concurrency bound as Micrometer gauges.
 */
@NullMarked
public class JPDFiumMetrics implements MeterBinder {

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder("jpdfium.runtime.live.documents", PdfiumRuntime.class,
                        type -> PdfiumRuntime.liveResources().documents())
                .description("Live PDFium documents tracked by the runtime")
                .register(registry);
        Gauge.builder("jpdfium.runtime.live.pages", PdfiumRuntime.class,
                        type -> PdfiumRuntime.liveResources().pages())
                .description("Live PDFium pages tracked by the runtime")
                .register(registry);
        Gauge.builder("jpdfium.runtime.live.sessions", PdfiumRuntime.class,
                        type -> PdfiumRuntime.liveResources().sessions())
                .description("Live PDFium progressive sessions tracked by the runtime")
                .register(registry);
        Gauge.builder("jpdfium.runtime.guard.acquisitions", PdfiumRuntime.class,
                        type -> PdfiumRuntime.stats().acquisitions())
                .description("Cumulative PDFium domain lock acquisitions")
                .register(registry);
        Gauge.builder("jpdfium.runtime.guard.wait.nanos", PdfiumRuntime.class,
                        type -> PdfiumRuntime.stats().waitNanos())
                .description("Cumulative nanoseconds spent waiting for the PDFium domain")
                .register(registry);
        Gauge.builder("jpdfium.runtime.guard.hold.nanos", PdfiumRuntime.class,
                        type -> PdfiumRuntime.stats().holdNanos())
                .description("Cumulative nanoseconds the PDFium domain was held")
                .register(registry);
        Gauge.builder("jpdfium.qpdf.max.concurrency", PdfiumRuntime.class,
                        type -> qpdfMaxConcurrency())
                .description("Configured QPDF concurrency bound (0 means unlimited)")
                .register(registry);
    }

    /**
     * Reads the live QpdfLib bound only when the natives are loaded because
     * QpdfLib's static initializer itself triggers native loading.
     */
    private static int qpdfMaxConcurrency() {
        if (NativeLoader.isLoaded()) {
            return QpdfLib.maxConcurrency();
        }
        return Integer.getInteger("jpdfium.qpdf.maxConcurrency", 0);
    }
}
