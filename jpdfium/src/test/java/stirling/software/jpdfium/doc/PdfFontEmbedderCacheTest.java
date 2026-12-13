package stirling.software.jpdfium.doc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins font-index reuse across the files of a batch conversion: the system
 * font directories are scanned once per distinct directory list, not once
 * per file, and concurrent first touches build the index at most once.
 */
class PdfFontEmbedderCacheTest {

    private static final Path DEJAVU_SERIF = Path.of("src/test/resources/fonts/DejaVuSerif.ttf");

    @Test
    void sequentialFilesReuseOneIndexBuild(@TempDir Path temp) throws Exception {
        Path dir = fontDir(temp, "seq", 30);
        int before = PdfFontEmbedder.INDEX_BUILDS.get();

        for (int file = 0; file < 5; file++) {
            assertTrue(PdfFontEmbedder.diagnose("DejaVuSerif", dir).resolved());
        }

        assertEquals(1, PdfFontEmbedder.INDEX_BUILDS.get() - before,
                "five files against one font directory list must build the index once");
    }

    @Test
    void parallelFirstTouchBuildsIndexOnce(@TempDir Path temp) throws Exception {
        // Enough copies that a build takes far longer than thread start-up, so
        // an unguarded check-then-build would stampede.
        Path dir = fontDir(temp, "par", 60);
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<PdfFontEmbedder.FontStatus>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return PdfFontEmbedder.diagnose("DejaVuSerif", dir);
                }));
            }
            int before = PdfFontEmbedder.INDEX_BUILDS.get();
            start.countDown();
            for (Future<PdfFontEmbedder.FontStatus> future : futures) {
                assertTrue(future.get().resolved());
            }
            assertEquals(1, PdfFontEmbedder.INDEX_BUILDS.get() - before,
                    "parallel first touches must build the index once, not once per worker");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void distinctDirListsBuildIndependently(@TempDir Path temp) throws Exception {
        Path first = fontDir(temp, "first", 5);
        Path second = fontDir(temp, "second", 5);
        int before = PdfFontEmbedder.INDEX_BUILDS.get();

        assertTrue(PdfFontEmbedder.diagnose("DejaVuSerif", first).resolved());
        assertTrue(PdfFontEmbedder.diagnose("DejaVuSerif", second).resolved());
        assertTrue(PdfFontEmbedder.diagnose("DejaVuSerif", first).resolved());

        assertEquals(2, PdfFontEmbedder.INDEX_BUILDS.get() - before,
                "each distinct directory list builds once; revisiting the first reuses it");
    }

    private static Path fontDir(Path parent, String name, int copies) throws Exception {
        Path dir = Files.createDirectories(parent.resolve(name));
        for (int i = 0; i < copies; i++) {
            Files.copy(DEJAVU_SERIF, dir.resolve("copy" + i + ".ttf"));
        }
        return dir;
    }
}
