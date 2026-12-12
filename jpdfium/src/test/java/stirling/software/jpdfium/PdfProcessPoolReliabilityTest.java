package stirling.software.jpdfium;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import stirling.software.jpdfium.exception.JPDFiumException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Reliability edges of {@link PdfProcessPool} beyond the jp20-threads kill-wake fix: the {@code
 * jobTimeout} must also bound writing the job frame to a worker that stopped draining stdin, a
 * dead worker's exit code must reach the caller, and degenerate timeouts must be rejected at
 * configuration time instead of failing every job. Unix-signal tests skip on Windows.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfProcessPoolReliabilityTest {

    private static final List<String> TRIVIAL = List.of("compress"); // usage-error job

    @Test
    void zeroNegativeAndSubMillisecondTimeoutsAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> PdfProcessPool.builder().jobTimeout(Duration.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> PdfProcessPool.builder().startupTimeout(Duration.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> PdfProcessPool.builder().jobTimeout(Duration.ofSeconds(-5)));
        assertThrows(IllegalArgumentException.class,
                () -> PdfProcessPool.builder().jobTimeout(Duration.ofNanos(500_000)));
    }

    /**
     * A worker frozen before it can drain stdin plus a frame larger than the pipe buffer must
     * fail at the job deadline, not block the submitter forever in the frame write.
     */
    @Test
    @Timeout(120)
    void hugeFrameToFrozenWorkerFailsAtJobDeadline() throws Exception {
        assumeUnix();
        long pid = -1;
        try (PdfProcessPool pool = PdfProcessPool.builder().size(1)
                .jobTimeout(Duration.ofSeconds(2)).startupTimeout(Duration.ofSeconds(60)).build()) {
            pid = soleWorkerPid(pool);
            signal(pid, "STOP"); // worker never reads the frame
            AtomicReference<Throwable> thrown = new AtomicReference<>();
            Thread submitter = new Thread(() -> {
                try {
                    pool.submit(List.of("compress", "x".repeat(4 * 1024 * 1024)));
                } catch (Throwable t) {
                    thrown.set(t);
                }
            }, "jrel18-write-submitter");
            submitter.setDaemon(true);
            submitter.start();
            submitter.join(30_000);
            assertFalse(submitter.isAlive(),
                    "submit must fail at the job deadline, not block in the frame write");
            assertTrue(thrown.get() instanceof JPDFiumException,
                    "expected JPDFiumException, got " + thrown.get());
            assertTrue(String.valueOf(thrown.get().getMessage()).contains("did not accept job"),
                    "expected write-deadline failure, got: " + thrown.get().getMessage());
        } finally {
            cleanupPid(pid);
        }
    }

    /** Killing a worker mid-submit must surface its exit code in the failure message. */
    @Test
    @Timeout(120)
    void midSubmitKillReportsWorkerExitCode() throws Exception {
        assumeUnix();
        long pid = -1;
        try (PdfProcessPool pool = PdfProcessPool.builder().size(1)
                .jobTimeout(Duration.ofSeconds(120)).startupTimeout(Duration.ofSeconds(60)).build()) {
            pid = soleWorkerPid(pool);
            signal(pid, "STOP"); // submit blocks waiting for a reply that will never come
            AtomicReference<Throwable> thrown = new AtomicReference<>();
            Thread submitter = new Thread(() -> {
                try {
                    pool.submit(TRIVIAL);
                } catch (Throwable t) {
                    thrown.set(t);
                }
            }, "jrel18-kill-submitter");
            submitter.setDaemon(true);
            submitter.start();
            Thread.sleep(800);
            assertTrue(submitter.isAlive(), "submit should be blocked on the frozen worker");
            signal(pid, "9");
            submitter.join(30_000);
            assertFalse(submitter.isAlive(), "submit must notice the dead worker promptly");
            assertTrue(thrown.get() instanceof JPDFiumException,
                    "expected JPDFiumException, got " + thrown.get());
            assertTrue(String.valueOf(thrown.get().getMessage()).contains("worker exit="),
                    "expected exit code in message, got: " + thrown.get().getMessage());
        } finally {
            cleanupPid(pid);
        }
    }

    private static void assumeUnix() {
        assumeTrue(!System.getProperty("os.name", "").startsWith("Windows"),
                "signal-based probes need a Unix kill(1)");
    }

    private static long soleWorkerPid(PdfProcessPool pool) throws Exception {
        Field workersField = PdfProcessPool.class.getDeclaredField("workers");
        workersField.setAccessible(true);
        List<?> workers = (List<?>) workersField.get(pool);
        Field processField = workers.get(0).getClass().getDeclaredField("process");
        processField.setAccessible(true);
        return ((Process) processField.get(workers.get(0))).pid();
    }

    private static void signal(long pid, String sig) throws Exception {
        new ProcessBuilder("kill", "-" + sig, Long.toString(pid)).start().waitFor();
    }

    private static void cleanupPid(long pid) {
        if (pid <= 0) {
            return;
        }
        try {
            signal(pid, "CONT");
        } catch (Exception ignored) {
            // already gone
        }
        try {
            signal(pid, "9");
        } catch (Exception ignored) {
            // already gone
        }
    }
}
