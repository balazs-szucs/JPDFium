package stirling.software.jpdfium.panama;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class Pcre2UtfAdvanceTest {

    @Test
    void zeroLengthUtfMatchesAdvanceByCodePoint() {
        assumeTrue(Pcre2Lib.isSupported(), "PCRE2 not available in this build");
        long handle = Pcre2Lib.compile("(?=.)", Pcre2Lib.PCRE2_UTF);
        try {
            String json = Pcre2Lib.matchAll(handle, "éa");
            assertTrue(json.contains("\"start\":0,\"end\":0"), json);
            assertTrue(json.contains("\"start\":2,\"end\":2"), json);
        } finally {
            Pcre2Lib.free(handle);
        }
    }
}
