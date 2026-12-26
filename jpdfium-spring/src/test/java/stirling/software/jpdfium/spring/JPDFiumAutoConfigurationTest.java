package stirling.software.jpdfium.spring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.PdfiumRuntime;
import stirling.software.jpdfium.panama.QpdfLib;
import stirling.software.jpdfium.redact.RedactOptions;

import java.nio.file.Path;
import java.util.Map;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class JPDFiumAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JPDFiumAutoConfiguration.class));

    @Test
    void registersDefaultBeansAndBindsDefaults() {
        String previousRender = System.getProperty("jpdfium.maxRenderPixels");
        String previousSave = System.getProperty("jpdfium.maxSaveResultBytes");
        String previousQpdfProperty =
                System.getProperty("jpdfium.qpdf.maxConcurrency");
        int previousQpdf = currentQpdfMaxConcurrency();
        System.clearProperty("jpdfium.maxRenderPixels");
        System.clearProperty("jpdfium.maxSaveResultBytes");
        try {
            contextRunner.run(context -> {
                assertNull(context.getStartupFailure(), "default context should start");
                JPDFiumProperties properties =
                        context.getBean(JPDFiumProperties.class);
                assertTrue(properties.isEnabled());
                assertNull(properties.getNativePath());
                assertEquals(150, properties.getDefaultDpi());
                assertFalse(properties.isWarmupOnStartup());
                assertFalse(properties.isShutdownOnClose());
                assertEquals(-1L, properties.getMaxRenderPixels());
                assertEquals(-1L, properties.getMaxSaveResultBytes());
                assertEquals(-1, properties.getQpdfMaxConcurrency());
                assertEquals("#000000", properties.getRedact().getDefaultColor());
                assertEquals(0.0f, properties.getRedact().getDefaultPadding());
                assertFalse(properties.getRedact().isConvertToImage());

                assertNotNull(context.getBean(JPDFiumLifecycle.class));
                assertTrue(context.containsBean("jpdfiumLifecycle"));
                assertTrue(context.containsBean("jpdfiumHealthIndicator"));
                assertNotNull(context.getBean(JPDFiumHealthIndicator.class));
                assertEquals(0,
                        context.getBeanNamesForType(JPDFiumMetrics.class).length);
                assertEquals(previousQpdf, currentQpdfMaxConcurrency());
            });
            assertNull(System.getProperty("jpdfium.maxRenderPixels"));
            assertNull(System.getProperty("jpdfium.maxSaveResultBytes"));
        } finally {
            restoreSystemProperty("jpdfium.maxRenderPixels", previousRender);
            restoreSystemProperty("jpdfium.maxSaveResultBytes", previousSave);
            restoreQpdf(previousQpdf, previousQpdfProperty);
        }
    }

    @Test
    void disabledPropertyRegistersNoBeans() {
        contextRunner
                .withPropertyValues("jpdfium.enabled=false")
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertEquals(0,
                            context.getBeanNamesForType(JPDFiumProperties.class).length);
                    assertEquals(0,
                            context.getBeanNamesForType(JPDFiumLifecycle.class).length);
                    assertEquals(0,
                            context.getBeanNamesForType(JPDFiumHealthIndicator.class).length);
                    assertEquals(0,
                            context.getBeanNamesForType(JPDFiumMetrics.class).length);
                });
    }

    @Test
    void bindsCustomPropertiesAndAppliesRuntimeLimits() {
        String previousRender = System.getProperty("jpdfium.maxRenderPixels");
        String previousSave = System.getProperty("jpdfium.maxSaveResultBytes");
        String previousQpdfProperty =
                System.getProperty("jpdfium.qpdf.maxConcurrency");
        int previousQpdf = currentQpdfMaxConcurrency();
        try {
            contextRunner
                    .withPropertyValues(
                            "jpdfium.default-dpi=300",
                            "jpdfium.max-render-pixels=123456",
                            "jpdfium.max-save-result-bytes=654321",
                            "jpdfium.qpdf-max-concurrency=4",
                            "jpdfium.redact.default-color=#80FF0000",
                            "jpdfium.redact.default-padding=2.5",
                            "jpdfium.redact.convert-to-image=true")
                    .run(context -> {
                        assertNull(context.getStartupFailure());
                        JPDFiumProperties properties =
                                context.getBean(JPDFiumProperties.class);
                        assertEquals(300, properties.getDefaultDpi());
                        assertEquals(123456L, properties.getMaxRenderPixels());
                        assertEquals(654321L, properties.getMaxSaveResultBytes());
                        assertEquals(4, properties.getQpdfMaxConcurrency());
                        assertEquals("#80FF0000",
                                properties.getRedact().getDefaultColor());
                        assertEquals(2.5f,
                                properties.getRedact().getDefaultPadding());
                        assertTrue(properties.getRedact().isConvertToImage());
                        assertEquals(0x80FF0000,
                                properties.getRedact().parseColorArgb());

                        RedactOptions options = properties.getRedact()
                                .toOptionsBuilder(properties.getDefaultDpi())
                                .addWord("secret")
                                .build();
                        assertEquals(0x80FF0000, options.boxColor());
                        assertEquals(2.5f, options.padding());
                        assertTrue(options.convertToImage());
                        assertEquals(300, options.imageDpi());
                    });
            assertEquals("123456", System.getProperty("jpdfium.maxRenderPixels"));
            assertEquals("654321", System.getProperty("jpdfium.maxSaveResultBytes"));
            assertEquals("4", System.getProperty("jpdfium.qpdf.maxConcurrency"));
            assertEquals(4, currentQpdfMaxConcurrency());
        } finally {
            restoreSystemProperty("jpdfium.maxRenderPixels", previousRender);
            restoreSystemProperty("jpdfium.maxSaveResultBytes", previousSave);
            restoreQpdf(previousQpdf, previousQpdfProperty);
        }
    }

    @Test
    void invalidPropertiesFailStartup() {
        assertStartupFailure("default-dpi", "jpdfium.default-dpi=0");
        assertStartupFailure("max-render-pixels",
                "jpdfium.max-render-pixels=-2");
        assertStartupFailure("max-save-result-bytes",
                "jpdfium.max-save-result-bytes=-2");
        assertStartupFailure("qpdf-max-concurrency",
                "jpdfium.qpdf-max-concurrency=-2");
        assertStartupFailure("default-color",
                "jpdfium.redact.default-color=not-a-color");
        assertStartupFailure("default-padding",
                "jpdfium.redact.default-padding=-1");
        assertStartupFailure("native-path", "jpdfium.native-path=   ");
    }

    @Test
    void nonexistentNativePathFailsStartup(@TempDir Path tempDir) {
        Path missing = tempDir.resolve("missing-natives");
        assertStartupFailure("native-path",
                "jpdfium.native-path=" + missing);
    }

    @Test
    void redactPropertiesParseColorAndBuildOptions() {
        JPDFiumProperties.RedactProperties props =
                new JPDFiumProperties.RedactProperties();
        assertEquals("#000000", props.getDefaultColor());
        assertEquals(0xFF000000, props.parseColorArgb());

        props.setDefaultColor("#ff00ff");
        assertEquals(0xFFFF00FF, props.parseColorArgb());
        props.setDefaultColor("#80FF0000");
        assertEquals(0x80FF0000, props.parseColorArgb());

        props.setDefaultPadding(2.5f);
        props.setConvertToImage(true);
        RedactOptions options = props.toOptionsBuilder(220)
                .addWord("secret")
                .build();
        assertEquals(0x80FF0000, options.boxColor());
        assertEquals(2.5f, options.padding());
        assertTrue(options.convertToImage());
        assertEquals(220, options.imageDpi());

        props.setDefaultColor("red");
        assertThrows(IllegalArgumentException.class, props::parseColorArgb);
        props.setDefaultColor("#12345");
        assertThrows(IllegalArgumentException.class, props::parseColorArgb);
        props.setDefaultColor("#GGGGGG");
        assertThrows(IllegalArgumentException.class, props::parseColorArgb);
        props.setDefaultColor(null);
        assertThrows(IllegalArgumentException.class, props::parseColorArgb);
    }

    @Test
    void healthIndicatorReportsUpWithoutForcingNativeLoad() {
        contextRunner.run(context -> {
            assertNull(context.getStartupFailure());
            assertFalse(NativeLoader.isLoaded(),
                    "health setup must not load native libraries");
            JPDFiumHealthIndicator indicator =
                    context.getBean(JPDFiumHealthIndicator.class);
            Health health = indicator.health();
            assertEquals(Status.UP, health.getStatus());

            Map<String, Object> details = health.getDetails();
            PdfiumRuntime.LiveResources live = PdfiumRuntime.liveResources();
            PdfiumRuntime.GuardStats stats = PdfiumRuntime.stats();
            assertEquals(PdfiumRuntime.state().name(), details.get("state"));
            assertFalse((Boolean) details.get("nativeLoaded"));
            assertFalse(details.containsKey("nativeMode"));
            assertEquals(live.documents(), details.get("liveDocuments"));
            assertEquals(live.pages(), details.get("livePages"));
            assertEquals(live.sessions(), details.get("liveSessions"));
            assertEquals(currentQpdfMaxConcurrency(),
                    details.get("qpdfMaxConcurrency"));
            assertEquals(stats.acquisitions(), details.get("acquisitions"));
            assertEquals(stats.waitNanos(), details.get("waitNanos"));
            assertEquals(stats.holdNanos(), details.get("holdNanos"));
            assertFalse(NativeLoader.isLoaded(),
                    "health checks must not load native libraries");
        });
    }

    @Test
    void customHealthIndicatorOverridesDefault() {
        HealthIndicator custom = () -> Health.up()
                .withDetail("custom", true)
                .build();
        contextRunner
                .withBean("jpdfiumHealthIndicator", HealthIndicator.class,
                        () -> custom)
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertSame(custom,
                            context.getBean("jpdfiumHealthIndicator"));
                    assertEquals(0, context
                            .getBeanNamesForType(JPDFiumHealthIndicator.class)
                            .length);
                });
    }

    @Test
    void metricsBindAllGaugesToMeterRegistry() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        try {
            new JPDFiumMetrics().bindTo(registry);
            assertEquals(7, registry.getMeters().size());
            PdfiumRuntime.LiveResources live = PdfiumRuntime.liveResources();
            PdfiumRuntime.GuardStats stats = PdfiumRuntime.stats();
            assertGauge(registry, "jpdfium.runtime.live.documents",
                    (double) live.documents());
            assertGauge(registry, "jpdfium.runtime.live.pages",
                    (double) live.pages());
            assertGauge(registry, "jpdfium.runtime.live.sessions",
                    (double) live.sessions());
            assertGauge(registry, "jpdfium.runtime.guard.acquisitions",
                    (double) stats.acquisitions());
            assertGauge(registry, "jpdfium.runtime.guard.wait.nanos",
                    (double) stats.waitNanos());
            assertGauge(registry, "jpdfium.runtime.guard.hold.nanos",
                    (double) stats.holdNanos());
            assertGauge(registry, "jpdfium.qpdf.max.concurrency",
                    (double) currentQpdfMaxConcurrency());
        } finally {
            registry.close();
        }
    }

    @Test
    void metricsBeanAppearsWhenMeterRegistryIsPresent() {
        contextRunner
                .withBean(SimpleMeterRegistry.class)
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertTrue(context.containsBean("jpdfiumMetrics"));
                    assertNotNull(context.getBean(JPDFiumMetrics.class));
                });
    }

    private void assertStartupFailure(String property, String... propertyValues) {
        contextRunner
                .withPropertyValues(propertyValues)
                .run(context -> {
                    Throwable failure = context.getStartupFailure();
                    assertNotNull(failure,
                            "context should fail for " + property);
                    assertTrue(hasMessageContaining(failure, property),
                            "startup failure should mention " + property
                                    + " but was: " + failure);
                });
    }

    private static boolean hasMessageContaining(Throwable failure,
            String needle) {
        for (Throwable current = failure; current != null;
                current = current.getCause()) {
            String message = current.getMessage();
            if (message != null && message.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static void assertGauge(MeterRegistry registry, String name,
            double expected) {
        Gauge gauge = registry.find(name).gauge();
        assertNotNull(gauge, "missing gauge " + name);
        assertEquals(expected, gauge.value(), "unexpected value for " + name);
    }

    private static void restoreSystemProperty(String name, String previous) {
        if (previous == null) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, previous);
        }
    }

    private static int currentQpdfMaxConcurrency() {
        if (NativeLoader.isLoaded()) {
            return QpdfLib.maxConcurrency();
        }
        return Integer.getInteger("jpdfium.qpdf.maxConcurrency", 0);
    }

    private static void restoreQpdf(int previousBound, String previousProperty) {
        restoreSystemProperty("jpdfium.qpdf.maxConcurrency", previousProperty);
        if (NativeLoader.isLoaded()) {
            QpdfLib.setMaxConcurrency(previousBound);
        }
    }
}
