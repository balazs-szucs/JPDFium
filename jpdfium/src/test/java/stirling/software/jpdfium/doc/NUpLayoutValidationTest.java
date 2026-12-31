package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.PdfDocument;

class NUpLayoutValidationTest {

    @Test
    void rejectsNonFiniteOrNonPositivePageSize() throws Exception {
        try (PdfDocument doc = PdfDocument.createEmpty()) {
            NUpLayout.Builder b = NUpLayout.from(doc);
            assertThrows(IllegalArgumentException.class, () -> b.pageSize(Float.NaN, 100));
            assertThrows(IllegalArgumentException.class,
                    () -> b.pageSize(100, Float.POSITIVE_INFINITY));
            assertThrows(IllegalArgumentException.class, () -> b.pageSize(0, 100));
            assertThrows(IllegalArgumentException.class, () -> b.pageSize(100, -1));
            assertDoesNotThrow(() -> b.pageSize(100, 100));
        }
    }

    @Test
    void rejectsGridProductOverflow() throws Exception {
        try (PdfDocument doc = PdfDocument.createEmpty()) {
            NUpLayout.Builder b = NUpLayout.from(doc);
            assertThrows(IllegalArgumentException.class, () -> b.grid(65536, 65536));
            assertThrows(IllegalArgumentException.class, () -> b.grid(46341, 46341));
            assertDoesNotThrow(() -> b.grid(46340, 46340));
        }
    }
}
