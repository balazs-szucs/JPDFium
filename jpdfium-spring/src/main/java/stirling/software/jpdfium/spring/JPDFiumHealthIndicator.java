package stirling.software.jpdfium.spring;

import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.panama.PdfiumRuntime;
import stirling.software.jpdfium.panama.QpdfLib;

import org.jspecify.annotations.NullMarked;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

/**
 * Exposes the JPDFium runtime lifecycle and domain telemetry through the
 * Spring Boot health endpoint.
 *
 * <p>Inspecting health never forces the native libraries to load: the native
 * mode is reported only when {@link NativeLoader#isLoaded()} is already true.
 */
@NullMarked
public class JPDFiumHealthIndicator implements HealthIndicator {

    @Override
    public Health health() {
        PdfiumRuntime.State state = PdfiumRuntime.state();
        Health.Builder builder;
        if (state == PdfiumRuntime.State.RUNNING) {
            builder = Health.up();
        } else if (state == PdfiumRuntime.State.QUIESCING
                || state == PdfiumRuntime.State.DESTROYING) {
            builder = Health.outOfService();
        } else {
            builder = Health.down();
        }

        boolean nativeLoaded = NativeLoader.isLoaded();
        PdfiumRuntime.LiveResources live = PdfiumRuntime.liveResources();
        PdfiumRuntime.GuardStats stats = PdfiumRuntime.stats();
        builder.withDetail("state", state.name())
                .withDetail("nativeLoaded", nativeLoaded)
                .withDetail("liveDocuments", live.documents())
                .withDetail("livePages", live.pages())
                .withDetail("liveSessions", live.sessions())
                .withDetail("qpdfMaxConcurrency", qpdfMaxConcurrency(nativeLoaded))
                .withDetail("acquisitions", stats.acquisitions())
                .withDetail("waitNanos", stats.waitNanos())
                .withDetail("holdNanos", stats.holdNanos());
        if (nativeLoaded) {
            builder.withDetail("nativeMode", NativeRuntime.mode().name());
        }
        return builder.build();
    }

    /**
     * Reads the live QpdfLib bound only when the natives are loaded because
     * QpdfLib's static initializer itself triggers native loading.
     */
    private static int qpdfMaxConcurrency(boolean nativeLoaded) {
        if (nativeLoaded) {
            return QpdfLib.maxConcurrency();
        }
        return Integer.getInteger("jpdfium.qpdf.maxConcurrency", 0);
    }
}
