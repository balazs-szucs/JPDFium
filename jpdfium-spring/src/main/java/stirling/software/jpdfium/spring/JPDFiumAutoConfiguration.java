package stirling.software.jpdfium.spring;

import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.QpdfLib;

import io.micrometer.core.instrument.MeterRegistry;
import org.jspecify.annotations.NullMarked;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Spring Boot auto-configuration for JPDFium properties, lifecycle, health
 * indicator, and Micrometer metrics.
 */
@NullMarked
@AutoConfiguration(afterName = {
        "org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.export.simple.SimpleMetricsExportAutoConfiguration"
})
@ConditionalOnProperty(prefix = "jpdfium", name = "enabled", havingValue = "true",
        matchIfMissing = true)
@EnableConfigurationProperties(JPDFiumProperties.class)
public class JPDFiumAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public JPDFiumLifecycle jpdfiumLifecycle(JPDFiumProperties properties) {
        properties.validate();
        applyRuntimeLimits(properties);
        return new JPDFiumLifecycle(properties);
    }

    private static void applyRuntimeLimits(JPDFiumProperties properties) {
        if (properties.getMaxRenderPixels() >= 0L) {
            System.setProperty("jpdfium.maxRenderPixels",
                    Long.toString(properties.getMaxRenderPixels()));
        }
        if (properties.getMaxSaveResultBytes() >= 0L) {
            System.setProperty("jpdfium.maxSaveResultBytes",
                    Long.toString(properties.getMaxSaveResultBytes()));
        }
        if (properties.getQpdfMaxConcurrency() >= 0) {
            // QpdfLib's static initializer resolves native symbols, so avoid
            // touching the class until the natives are already loaded. The
            // system property is read by QpdfLib on first initialization.
            System.setProperty("jpdfium.qpdf.maxConcurrency",
                    Integer.toString(properties.getQpdfMaxConcurrency()));
            if (NativeLoader.isLoaded()) {
                QpdfLib.setMaxConcurrency(properties.getQpdfMaxConcurrency());
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.health.contributor.HealthIndicator")
    public static class HealthConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "jpdfiumHealthIndicator")
        public JPDFiumHealthIndicator jpdfiumHealthIndicator() {
            return new JPDFiumHealthIndicator();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")
    @ConditionalOnBean(MeterRegistry.class)
    public static class MetricsConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public JPDFiumMetrics jpdfiumMetrics() {
            return new JPDFiumMetrics();
        }
    }
}
