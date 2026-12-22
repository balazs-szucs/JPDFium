package stirling.software.jpdfium.vips;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Jazzer target for {@link VipsNatives#extractSolidBundleStream} manifest
 * parsing, path-traversal guards, padding validation, and cleanup.
 *
 * <p>Lives in {@code stirling.software.jpdfium.vips} inside the fuzz source
 * set so it exercises the package-private extractor without widening the
 * module's public API.
 */
public final class VipsBundleFuzzTarget {

    private static final Path WORK_ROOT;

    static {
        try {
            WORK_ROOT = Files.createTempDirectory("jpdfium-vips-bundle-fuzz-");
            WORK_ROOT.toFile().deleteOnExit();
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private VipsBundleFuzzTarget() {}

    public static void fuzzerTestOneInput(byte[] data) {
        if (data.length < 3 || data.length > 65_536) {
            return;
        }
        int split = ((data[0] & 0xFF) << 8 | (data[1] & 0xFF)) % (data.length - 2);
        String manifest = new String(data, 2, split, StandardCharsets.UTF_8);
        byte[] stream = Arrays.copyOfRange(data, 2 + split, data.length);
        List<String> lines = new ArrayList<>();
        for (String line : manifest.split("\n", -1)) {
            if (!line.isEmpty() && lines.size() < 16) {
                lines.add(line);
            }
        }
        for (String line : lines) {
            int tab = line.indexOf('\t');
            if (tab > 0) {
                try {
                    long sz = Long.parseLong(line.substring(tab + 1).trim());
                    if (sz > 1_048_576L) {
                        return;
                    }
                } catch (NumberFormatException ignored) {
                    // Let extractor validate malformed sizes.
                }
            }
        }

        for (String line : lines) {
            VipsNatives.isVipsLib(line);
            VipsNatives.isGlibLib(line);
            VipsNatives.isGobjectLib(line);
        }

        Path dir = null;
        try {
            dir = Files.createTempDirectory(WORK_ROOT, "run-");
            List<Path> out = VipsNatives.extractSolidBundleStream(
                    lines, new ByteArrayInputStream(stream), dir);
            Path realDir = dir.toRealPath();
            for (Path p : out) {
                if (!p.toRealPath().startsWith(realDir)) {
                    throw new IllegalStateException("bundle extraction escaped target dir: " + p);
                }
            }
        } catch (IOException | RuntimeException expected) {
            // Invalid manifests, unsafe names, and corrupt XZ streams take this path.
        } finally {
            if (dir != null) {
                deleteQuietly(dir);
            }
        }
    }

    private static void deleteQuietly(Path dir) {
        try (var s = Files.walk(dir)) {
            s.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // Best-effort cleanup inside temp dir.
                }
            });
        } catch (IOException ignored) {
            // Best-effort cleanup inside temp dir.
        }
    }
}
