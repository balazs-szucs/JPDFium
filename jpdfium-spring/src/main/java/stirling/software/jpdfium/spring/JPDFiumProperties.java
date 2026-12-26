package stirling.software.jpdfium.spring;

import stirling.software.jpdfium.redact.RedactOptions;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Property holder for the settings a Spring Boot application exposes under the
 * {@code jpdfium} prefix.
 *
 * <p>The class is bound automatically by {@link JPDFiumAutoConfiguration} and
 * can also be used as a plain bean carrying
 * {@code @ConfigurationProperties(prefix = "jpdfium")}.
 *
 * <p><b>Example application.yml</b></p>
 * <pre>{@code
 * jpdfium:
 *   enabled: true
 *   native-path: /opt/jpdfium/lib   # custom native library path
 *   default-dpi: 150                # default render DPI
 *   warmup-on-startup: false        # preload native libraries on startup
 *   shutdown-on-close: false        # destroy the PDFium runtime on context close
 *   max-render-pixels: -1           # -1 leaves the system property unset
 *   max-save-result-bytes: -1       # -1 leaves the system property unset
 *   qpdf-max-concurrency: -1        # -1 leaves QpdfLib's bound unchanged
 *   redact:
 *     default-color: "#000000"      # default redaction box color
 *     default-padding: 1.0          # default padding in points
 *     convert-to-image: false       # default image conversion setting
 * }</pre>
 */
@NullMarked
@ConfigurationProperties(prefix = "jpdfium")
public class JPDFiumProperties {

    private boolean enabled = true;
    @Nullable
    private String nativePath;
    private int defaultDpi = 150;
    private boolean warmupOnStartup;
    private boolean shutdownOnClose;
    private long maxRenderPixels = -1L;
    private long maxSaveResultBytes = -1L;
    private int qpdfMaxConcurrency = -1;
    private RedactProperties redact = new RedactProperties();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /** Custom directory containing the PDFium and bridge native libraries, or {@code null}. */
    @Nullable
    public String getNativePath() {
        return nativePath;
    }

    public void setNativePath(@Nullable String nativePath) {
        this.nativePath = nativePath;
    }

    public int getDefaultDpi() {
        return defaultDpi;
    }

    public void setDefaultDpi(int defaultDpi) {
        this.defaultDpi = defaultDpi;
    }

    /** Preload native libraries during context startup to avoid cold-request latency. */
    public boolean isWarmupOnStartup() {
        return warmupOnStartup;
    }

    public void setWarmupOnStartup(boolean warmupOnStartup) {
        this.warmupOnStartup = warmupOnStartup;
    }

    /**
     * Destroy the process-wide PDFium runtime when the application context closes.
     * Off by default so multiple contexts in one JVM do not tear down a shared runtime.
     */
    public boolean isShutdownOnClose() {
        return shutdownOnClose;
    }

    public void setShutdownOnClose(boolean shutdownOnClose) {
        this.shutdownOnClose = shutdownOnClose;
    }

    /**
     * Maximum pixels for a render target: {@code -1} leaves the system property
     * unset, {@code 0} means unlimited, and a positive value caps render size.
     */
    public long getMaxRenderPixels() {
        return maxRenderPixels;
    }

    public void setMaxRenderPixels(long maxRenderPixels) {
        this.maxRenderPixels = maxRenderPixels;
    }

    /**
     * Maximum bytes accepted for a generated save result: {@code -1} leaves the
     * system property unset, {@code 0} means unlimited, and a positive value caps size.
     */
    public long getMaxSaveResultBytes() {
        return maxSaveResultBytes;
    }

    public void setMaxSaveResultBytes(long maxSaveResultBytes) {
        this.maxSaveResultBytes = maxSaveResultBytes;
    }

    /**
     * Maximum concurrent QPDF jobs: {@code -1} leaves {@code QpdfLib} unchanged,
     * {@code 0} means unlimited, and a positive value caps concurrency.
     */
    public int getQpdfMaxConcurrency() {
        return qpdfMaxConcurrency;
    }

    public void setQpdfMaxConcurrency(int qpdfMaxConcurrency) {
        this.qpdfMaxConcurrency = qpdfMaxConcurrency;
    }

    public RedactProperties getRedact() {
        return redact;
    }

    public void setRedact(@Nullable RedactProperties redact) {
        this.redact = redact == null ? new RedactProperties() : redact;
    }

    /**
     * Validates the bound values and throws {@link IllegalArgumentException}
     * naming the offending property when a value is invalid.
     */
    public void validate() {
        if (defaultDpi <= 0) {
            throw new IllegalArgumentException(
                    "jpdfium.default-dpi must be > 0, was " + defaultDpi);
        }
        if (maxRenderPixels < -1L) {
            throw new IllegalArgumentException(
                    "jpdfium.max-render-pixels must be >= -1, was " + maxRenderPixels);
        }
        if (maxSaveResultBytes < -1L) {
            throw new IllegalArgumentException(
                    "jpdfium.max-save-result-bytes must be >= -1, was " + maxSaveResultBytes);
        }
        if (qpdfMaxConcurrency < -1) {
            throw new IllegalArgumentException(
                    "jpdfium.qpdf-max-concurrency must be >= -1, was " + qpdfMaxConcurrency);
        }
        if (nativePath != null && nativePath.isBlank()) {
            throw new IllegalArgumentException(
                    "jpdfium.native-path must not be blank when set");
        }
        redact.validate();
    }

    /**
     * Redaction defaults configured under {@code jpdfium.redact}.
     */
    public static class RedactProperties {

        @Nullable
        private String defaultColor = "#000000";
        private float defaultPadding;
        private boolean convertToImage;

        @Nullable
        public String getDefaultColor() {
            return defaultColor;
        }

        public void setDefaultColor(@Nullable String defaultColor) {
            this.defaultColor = defaultColor;
        }

        public float getDefaultPadding() {
            return defaultPadding;
        }

        public void setDefaultPadding(float defaultPadding) {
            this.defaultPadding = defaultPadding;
        }

        public boolean isConvertToImage() {
            return convertToImage;
        }

        public void setConvertToImage(boolean convertToImage) {
            this.convertToImage = convertToImage;
        }

        /**
         * Parses {@link #getDefaultColor()} as {@code #RRGGBB} (opaque alpha
         * {@code 0xFF}) or {@code #AARRGGBB} into the ARGB integer expected by
         * {@link RedactOptions.Builder#boxColor(int)}.
         *
         * @throws IllegalArgumentException if the color is missing or not hex
         */
        public int parseColorArgb() {
            if (defaultColor == null) {
                throw new IllegalArgumentException(
                        "jpdfium.redact.default-color must not be null");
            }
            String value = defaultColor.trim();
            if (!value.startsWith("#")) {
                throw new IllegalArgumentException(
                        "jpdfium.redact.default-color must start with '#', was '"
                                + defaultColor + "'");
            }
            String hex = value.substring(1);
            if (hex.length() != 6 && hex.length() != 8) {
                throw new IllegalArgumentException(
                        "jpdfium.redact.default-color must be #RRGGBB or #AARRGGBB, was '"
                                + defaultColor + "'");
            }
            for (int i = 0; i < hex.length(); i++) {
                if (Character.digit(hex.charAt(i), 16) < 0) {
                    throw new IllegalArgumentException(
                            "jpdfium.redact.default-color contains a non-hex digit: '"
                                    + defaultColor + "'");
                }
            }
            int rgb = Integer.parseUnsignedInt(hex, 16);
            return hex.length() == 6 ? (0xFF000000 | rgb) : rgb;
        }

        /**
         * Builds a {@link RedactOptions.Builder} pre-populated with this
         * section's color, padding, image conversion flag, and render DPI.
         */
        public RedactOptions.Builder toOptionsBuilder(int defaultDpi) {
            return RedactOptions.builder()
                    .boxColor(parseColorArgb())
                    .padding(defaultPadding)
                    .convertToImage(convertToImage)
                    .imageDpi(defaultDpi);
        }

        private void validate() {
            if (Float.isNaN(defaultPadding) || defaultPadding < 0.0f) {
                throw new IllegalArgumentException(
                        "jpdfium.redact.default-padding must be >= 0, was " + defaultPadding);
            }
            parseColorArgb();
        }
    }
}
