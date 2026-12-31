package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Native-free validation tests for {@link PdfProcessPool.Builder} timeouts. */
class PdfProcessPoolTimeoutValidationTest {

    @ParameterizedTest
    @ValueSource(longs = {0L, -1L, Long.MIN_VALUE})
    void rejectsNonPositiveStartupTimeout(long millis) {
        assertThrows(IllegalArgumentException.class,
                () -> PdfProcessPool.builder().startupTimeout(Duration.ofMillis(millis)));
    }

    @ParameterizedTest
    @ValueSource(longs = {0L, -1L, Long.MIN_VALUE})
    void rejectsNonPositiveJobTimeout(long millis) {
        assertThrows(IllegalArgumentException.class,
                () -> PdfProcessPool.builder().jobTimeout(Duration.ofMillis(millis)));
    }

    @ParameterizedTest
    @ValueSource(longs = {1L, 30_000L, 600_000L})
    void acceptsPositiveTimeouts(long millis) {
        Duration timeout = Duration.ofMillis(millis);
        assertDoesNotThrow(() -> PdfProcessPool.builder().startupTimeout(timeout));
        assertDoesNotThrow(() -> PdfProcessPool.builder().jobTimeout(timeout));
    }

    @Test
    void nullTimeoutsAreRejectedWithIllegalArgumentException() {
        assertThrows(IllegalArgumentException.class,
                () -> PdfProcessPool.builder().startupTimeout(null));
        assertThrows(IllegalArgumentException.class,
                () -> PdfProcessPool.builder().jobTimeout(null));
    }
}
