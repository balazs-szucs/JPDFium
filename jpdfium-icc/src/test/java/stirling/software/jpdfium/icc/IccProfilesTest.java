package stirling.software.jpdfium.icc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.doc.PdfIccProfiles;

class IccProfilesTest {

    @Test
    void bundledProfilesIncludeTheCompactCmykFallback() {
        List<IccProfile> bundled = IccProfiles.bundled();
        assertTrue(bundled.stream().anyMatch(p -> p.name().equals("sRGB")));
        IccProfile cmyk = bundled.stream()
                .filter(IccProfile::isCmyk)
                .findFirst()
                .orElseThrow();
        assertEquals(4, cmyk.components());
        assertEquals(PdfIccProfiles.COMPACT_CMYK_CONDITION, cmyk.name());
    }

    @Test
    void installedProfilesSkipInvalidFilesAndKeepCmyk(@TempDir Path temp) throws Exception {
        Path profile = temp.resolve("press.icc");
        Files.write(profile, PdfIccProfiles.compactCmyk());
        Files.writeString(temp.resolve("broken.icc"), "not an ICC profile");
        Files.writeString(temp.resolve("ignored.txt"), "not a profile");

        List<IccProfile> installed = IccProfiles.installedFrom(List.of(temp));
        assertEquals(1, installed.size());
        assertEquals("press", installed.get(0).name());
        assertEquals(IccProfile.Source.SYSTEM, installed.get(0).source());
        assertTrue(installed.get(0).isCmyk());
    }

    @Test
    void findMatchesNamesCaseInsensitivelyAndDataIsDefensive(@TempDir Path temp) throws Exception {
        Path profile = temp.resolve("FOGRA39_Test.icc");
        Files.write(profile, PdfIccProfiles.compactCmyk());
        IccProfile found = IccProfiles.installedFrom(List.of(temp)).stream()
                .filter(p -> p.name().equals("FOGRA39_Test"))
                .findFirst()
                .orElseThrow();
        byte[] first = found.data();
        first[0] = (byte) 0xFF;
        assertEquals(first.length, found.data().length);
        assertFalse(first[0] == found.data()[0], "data() must return a fresh copy");
        assertTrue(IccProfiles.find("srgb").isPresent(), "bundled names are searchable");
    }
}
