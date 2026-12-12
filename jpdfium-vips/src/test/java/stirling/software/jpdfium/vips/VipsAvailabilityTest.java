package stirling.software.jpdfium.vips;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.Test;

class VipsAvailabilityTest {

    @Test
    void probeDiscriminatesUnknownOperations() {
        VipsAvailability.State state = VipsAvailability.probe();
        assumeTrue(state.available(), "libvips unavailable: " + VipsAvailability.installMessage(state));
        assertFalse(VipsAvailability.probeOperation("bogussave_xyz_jp_vips"),
                "unknown operation must probe false, not be assumed present");
        assertTrue(VipsAvailability.probeOperation("pngsave"), "pngsave must probe true on a full libvips");
        assertTrue(VipsAvailability.probeOperation("jpegsave"), "jpegsave must probe true on a full libvips");
        assertTrue(VipsAvailability.probeOperation("jpegload"), "jpegload must probe true on a full libvips");
    }

    @Test
    void versionIsReportedWhenAvailable() {
        VipsAvailability.State state = VipsAvailability.probe();
        assumeTrue(state.available(), "libvips unavailable: " + VipsAvailability.installMessage(state));
        assertNotEquals("unknown", state.version(), "libvips version must be probed, not left unknown");
    }
}
