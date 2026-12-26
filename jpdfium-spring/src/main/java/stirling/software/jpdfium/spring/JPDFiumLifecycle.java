package stirling.software.jpdfium.spring;

import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.PdfiumRuntime;

import java.nio.file.Files;
import java.nio.file.Path;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.NullMarked;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;

/**
 * Applies the native-path and warmup settings when the application context
 * starts, and optionally shuts down the process-wide PDFium runtime when it
 * closes.
 */
@NullMarked
public class JPDFiumLifecycle implements InitializingBean, DisposableBean {

    private static final Log LOG = LogFactory.getLog(JPDFiumLifecycle.class);

    private final JPDFiumProperties properties;

    public JPDFiumLifecycle(JPDFiumProperties properties) {
        this.properties = properties;
    }

    @Override
    public void afterPropertiesSet() {
        String nativePath = properties.getNativePath();
        Path pdfium = null;
        Path bridge = null;
        if (nativePath != null) {
            Path directory = Path.of(nativePath);
            if (!Files.isDirectory(directory)) {
                throw new IllegalStateException(
                        "jpdfium.native-path is not an existing directory: " + directory);
            }
            pdfium = directory.resolve(NativeLoader.libraryFileName("pdfium"));
            bridge = directory.resolve(NativeLoader.libraryFileName("jpdfium"));
            if (!Files.isRegularFile(pdfium)) {
                throw new IllegalStateException(
                        "jpdfium.native-path is missing the PDFium library: " + pdfium);
            }
            if (!Files.isRegularFile(bridge)) {
                throw new IllegalStateException(
                        "jpdfium.native-path is missing the JPDFium bridge library: " + bridge);
            }
        }
        if (properties.isWarmupOnStartup()) {
            if (pdfium != null && bridge != null) {
                if (NativeLoader.isLoaded()) {
                    LOG.debug("JPDFium native libraries are already loaded; skipping warmup");
                } else {
                    NativeLoader.loadPrepared(pdfium, bridge);
                    if (LOG.isDebugEnabled()) {
                        LOG.debug("Warmed up JPDFium natives from " + nativePath);
                    }
                }
            } else {
                NativeLoader.ensureLoaded();
                LOG.debug("Warmed up JPDFium natives from the classpath");
            }
        }
    }

    @Override
    public void destroy() {
        if (!properties.isShutdownOnClose()) {
            return;
        }
        PdfiumRuntime.State state = PdfiumRuntime.state();
        if (state != PdfiumRuntime.State.RUNNING
                && state != PdfiumRuntime.State.QUIESCING) {
            return;
        }
        try {
            PdfiumRuntime.shutdown();
        } catch (RuntimeException e) {
            LOG.warn("JPDFium runtime shutdown on context close failed", e);
        }
    }
}
