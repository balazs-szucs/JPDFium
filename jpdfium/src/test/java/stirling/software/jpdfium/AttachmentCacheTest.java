package stirling.software.jpdfium;

import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.doc.Attachment;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Guards the per-document attachment enumeration cache behind
 * {@link PdfDocument#attachments()}: repeat listings at one content
 * generation must return byte-identical snapshots without re-reading the
 * native streams, caller mutation of a returned array must not leak into
 * later listings, and any successful attachment edit must invalidate the
 * snapshot. No wall-clock assertions: identity is proven by content.
 */
class AttachmentCacheTest {

    private static final Path MINIMAL_PDF = Path.of("src/test/resources/pdfs/general/minimal.pdf");

    private static byte[] payload(String seed, int size) {
        byte[] block = seed.getBytes(StandardCharsets.UTF_8);
        byte[] data = new byte[size];
        for (int i = 0; i < size; i++) {
            data[i] = block[i % block.length];
        }
        return data;
    }

    private static void assertSnapshot(List<Attachment> actual, String[] names, byte[][] payloads) {
        assertEquals(names.length, actual.size(), "attachment count");
        for (int i = 0; i < names.length; i++) {
            assertEquals(i, actual.get(i).index(), "index of attachment " + i);
            assertEquals(names[i], actual.get(i).name(), "name of attachment " + i);
            assertArrayEquals(payloads[i], actual.get(i).data(), "bytes of attachment " + i);
        }
    }

    @Test
    void repeatedEnumerationIsIdenticalAndByteExact() {
        assumeTrue(NativeRuntime.isFull(), "attachments require the full native build");
        String[] names = {"alpha.bin", "beta.txt", "gamma.dat"};
        byte[][] payloads = {payload("alpha-", 300), payload("beta--", 512), payload("gamma-", 1024)};
        try (PdfDocument doc = PdfDocument.open(MINIMAL_PDF)) {
            for (int i = 0; i < names.length; i++) {
                assertTrue(doc.addAttachment(names[i], payloads[i]),
                        "attachment " + names[i] + " must be added");
            }

            List<Attachment> first = doc.attachments();
            assertSnapshot(first, names, payloads);

            int generationAfterAdds = doc.contentGeneration();
            for (int round = 0; round < 5; round++) {
                assertSnapshot(doc.attachments(), names, payloads);
            }
            assertEquals(generationAfterAdds, doc.contentGeneration(),
                    "repeat enumeration must not count as a content edit");
        }
    }

    @Test
    void callerMutationDoesNotPoisonCache() {
        assumeTrue(NativeRuntime.isFull(), "attachments require the full native build");
        byte[] expected = payload("keep-me-", 256);
        try (PdfDocument doc = PdfDocument.open(MINIMAL_PDF)) {
            assertTrue(doc.addAttachment("keep.bin", expected), "attachment must be added");

            List<Attachment> first = doc.attachments();
            first.get(0).data()[0] = (byte) (first.get(0).data()[0] ^ 0xFF);
            first.get(0).data()[100] = (byte) (first.get(0).data()[100] ^ 0xFF);

            List<Attachment> again = doc.attachments();
            assertArrayEquals(expected, again.get(0).data(),
                    "mutating a returned array must not affect later listings");
            assertTrue(!Arrays.equals(first.get(0).data(), again.get(0).data()),
                    "each listing must hand out independent arrays");
        }
    }

    @Test
    void addAndDeleteInvalidateSnapshot() {
        assumeTrue(NativeRuntime.isFull(), "attachments require the full native build");
        byte[] one = payload("one---", 128);
        byte[] two = payload("two---", 128);
        try (PdfDocument doc = PdfDocument.open(MINIMAL_PDF)) {
            assertTrue(doc.addAttachment("one.bin", one), "first attachment must be added");
            assertSnapshot(doc.attachments(), new String[] {"one.bin"}, new byte[][] {one});

            assertTrue(doc.addAttachment("two.bin", two), "second attachment must be added");
            assertSnapshot(doc.attachments(),
                    new String[] {"one.bin", "two.bin"}, new byte[][] {one, two});

            assertTrue(doc.deleteAttachment(0), "delete must succeed");
            assertSnapshot(doc.attachments(), new String[] {"two.bin"}, new byte[][] {two});
        }
    }

    @Test
    void failedAddLeavesSnapshotIntact() {
        assumeTrue(NativeRuntime.isFull(), "attachments require the full native build");
        byte[] expected = payload("stable-", 128);
        try (PdfDocument doc = PdfDocument.open(MINIMAL_PDF)) {
            assertTrue(doc.addAttachment("stable.bin", expected), "attachment must be added");
            assertSnapshot(doc.attachments(), new String[] {"stable.bin"}, new byte[][] {expected});

            assertTrue(!doc.addAttachment("", new byte[] {1, 2, 3}),
                    "PDFium must reject an attachment with an empty name");
            assertSnapshot(doc.attachments(), new String[] {"stable.bin"}, new byte[][] {expected});
        }
    }
}
