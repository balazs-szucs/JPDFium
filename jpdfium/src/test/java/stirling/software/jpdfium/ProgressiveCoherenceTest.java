package stirling.software.jpdfium;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.model.ProgressiveStatus;
import stirling.software.jpdfium.model.RenderQuality;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Progressive-render coherence: a completed progressive render must match the
 * synchronous render byte-for-byte, an aborted session must never report
 * {@code DONE}, and synchronous renders must be rejected while a progressive
 * session is active on the page.
 *
 * <p>Whether a session is still in flight after {@code start} (returning
 * {@code TO_BE_CONTINUED} from steps) depends on machine speed, fast hosts
 * finish small pages inside the start call. Tests therefore branch on the
 * observed state: the abort/guard assertions run whenever an in-flight
 * session was actually observed, and the already-{@code DONE} assertions run
 * otherwise. Both branches validate the sticky-terminal invariant.
 */
class ProgressiveCoherenceTest {

    private static final int W = 1224;
    private static final int H = 1584;

    /** Hand-written one-page PDF with vector fills and text (deterministic). */
    static byte[] synthPdf() {
        return synthPdf(true);
    }

    static byte[] synthPdf(boolean withText) {
        StringBuilder content = new StringBuilder();
        for (int i = 0; i < 600; i++) {
            int x = (i * 37) % 560, y = (i * 91) % 750;
            content.append("0.").append(i % 10).append(" 0.").append((i * 3) % 10)
                    .append(" 0.").append((i * 7) % 10).append(" rg ")
                    .append(x).append(' ').append(y).append(" 20 12 re f\n");
        }
        if (withText) {
            content.append("0 0 0 rg BT /F1 18 Tf 80 500 Td (FD483 progressive coherence) Tj ET\n");
        }
        byte[] contentBytes = content.toString().getBytes(StandardCharsets.US_ASCII);
        String objects = "1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n"
                + "2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj\n"
                + "3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R "
                + "/Resources << /Font << /F1 5 0 R >> >> >> endobj\n";
        String head = "%PDF-1.4\n" + objects + "4 0 obj << /Length " + contentBytes.length + " >> stream\n";
        byte[] headBytes = head.getBytes(StandardCharsets.US_ASCII);
        byte[] tailBytes = ("\nendstream endobj\n5 0 obj << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> endobj\n")
                .getBytes(StandardCharsets.US_ASCII);
        java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
        try {
            baos.write(headBytes); baos.write(contentBytes); baos.write(tailBytes);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        byte[] body = baos.toByteArray();
        String xref = "xref\n0 6\n0000000000 65535 f \n"
                + String.format("%010d 00000 n \n", find(body, "1 0 obj"))
                + String.format("%010d 00000 n \n", find(body, "2 0 obj"))
                + String.format("%010d 00000 n \n", find(body, "3 0 obj"))
                + String.format("%010d 00000 n \n", find(body, "4 0 obj"))
                + String.format("%010d 00000 n \n", find(body, "5 0 obj"))
                + "trailer << /Size 6 /Root 1 0 R >>\nstartxref\n" + body.length + "\n%%EOF\n";
        byte[] xb = xref.getBytes(StandardCharsets.US_ASCII);
        byte[] all = Arrays.copyOf(body, body.length + xb.length);
        System.arraycopy(xb, 0, all, body.length, xb.length);
        return all;
    }

    private static int find(byte[] b, String s) {
        byte[] p = s.getBytes(StandardCharsets.US_ASCII);
        outer:
        for (int i = 0; i + p.length <= b.length; i++) {
            for (int j = 0; j < p.length; j++) {
                if (b[i + j] != p[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private static byte[] snap(MemorySegment seg) {
        byte[] out = new byte[(int) seg.byteSize()];
        MemorySegment.copy(seg, 0, MemorySegment.ofArray(out), 0, out.length);
        return out;
    }

    private Path writeSynth(@TempDir Path dir) throws IOException {
        return writeSynth(dir, true);
    }

    private Path writeSynth(@TempDir Path dir, boolean withText) throws IOException {
        Path pdf = dir.resolve(withText ? "fd483-synth.pdf" : "fd483-synth-rects.pdf");
        Files.write(pdf, synthPdf(withText));
        return pdf;
    }

    @Test
    void progressiveDonePixelsEqualSyncPixels(@TempDir Path dir) throws Exception {
        Path pdf = writeSynth(dir);
        try (PdfDocument doc = PdfDocument.open(pdf); PdfPage page = doc.page(0);
             Arena arena = Arena.ofConfined()) {
            MemorySegment syncBuf = arena.allocate((long) W * H * 4);
            MemorySegment progBuf = arena.allocate((long) W * H * 4);
            page.renderInto(syncBuf, W, H, RenderQuality.SCREEN);
            try (PdfPage.ProgressiveSession session =
                         page.startProgressiveRender(progBuf, W, H, RenderQuality.SCREEN)) {
                assertEquals(ProgressiveStatus.DONE, session.runToCompletion(null));
            }
            assertArrayEquals(snap(syncBuf), snap(progBuf),
                    "completed progressive render must match synchronous render byte-for-byte");
        }
    }

    @Test
    void stepAfterDoneStaysDone(@TempDir Path dir) throws Exception {
        Path pdf = writeSynth(dir);
        try (PdfDocument doc = PdfDocument.open(pdf); PdfPage page = doc.page(0);
             Arena arena = Arena.ofConfined()) {
            MemorySegment buf = arena.allocate((long) W * H * 4);
            try (PdfPage.ProgressiveSession session =
                         page.startProgressiveRender(buf, W, H, RenderQuality.SCREEN)) {
                assertEquals(ProgressiveStatus.DONE, session.runToCompletion(null));
                assertEquals(ProgressiveStatus.DONE, session.step(), "DONE must be sticky");
                assertEquals(ProgressiveStatus.DONE, session.step(), "DONE must stay sticky");
            }
        }
    }

    @Test
    void cancelledSessionReportsFailedStickily(@TempDir Path dir) throws Exception {
        Path pdf = writeSynth(dir);
        try (PdfDocument doc = PdfDocument.open(pdf); PdfPage page = doc.page(0);
             Arena arena = Arena.ofConfined()) {
            MemorySegment buf = arena.allocate((long) W * H * 4);
            try (PdfPage.ProgressiveSession session =
                         page.startProgressiveRender(buf, W, H, RenderQuality.SCREEN)) {
                if (session.isRetired()) {
                    // Finished inside start: cancel is a no-op, DONE (truthfully) sticks.
                    session.cancel();
                    assertEquals(ProgressiveStatus.DONE, session.step());
                    return;
                }
                ProgressiveStatus status = session.step();
                int guard = 0;
                while (status == ProgressiveStatus.TO_BE_CONTINUED && guard++ < 100_000) {
                    status = session.step();
                }
                if (status == ProgressiveStatus.DONE) {
                    // Finished before cancel could be issued.
                    session.cancel();
                    assertEquals(ProgressiveStatus.DONE, session.step());
                    return;
                }
                // In-flight session observed earlier? status here is terminal-FAILED
                // only via cancel below; loop above exits on DONE or FAILED(native).
                assertEquals(ProgressiveStatus.FAILED, status);
            }
            // Abort path with a genuinely in-flight session: cancel then step.
            try (PdfPage.ProgressiveSession session =
                         page.startProgressiveRender(buf, W, H, RenderQuality.SCREEN)) {
                session.cancel();
                ProgressiveStatus status = session.step();
                if (session.isRetired() && status == ProgressiveStatus.DONE) {
                    // Completed at start before cancel landed: DONE is truthful here.
                    return;
                }
                assertEquals(ProgressiveStatus.FAILED, status, "cancelled render must not report DONE");
                assertEquals(ProgressiveStatus.FAILED, session.step(), "FAILED must be sticky after cancel");
            }
            // Page reusable after abort: a fresh session completes.
            try (PdfPage.ProgressiveSession session =
                         page.startProgressiveRender(buf, W, H, RenderQuality.SCREEN)) {
                assertEquals(ProgressiveStatus.DONE, session.runToCompletion(null));
            }
        }
    }

    @Test
    void closeBeforeDoneReportsFailed(@TempDir Path dir) throws Exception {
        Path pdf = writeSynth(dir);
        try (PdfDocument doc = PdfDocument.open(pdf); PdfPage page = doc.page(0);
             Arena arena = Arena.ofConfined()) {
            MemorySegment buf = arena.allocate((long) W * H * 4);
            PdfPage.ProgressiveSession session =
                    page.startProgressiveRender(buf, W, H, RenderQuality.SCREEN);
            boolean completedTruthfully = session.isRetired();
            if (!completedTruthfully) {
                ProgressiveStatus status = session.step();
                completedTruthfully = status == ProgressiveStatus.DONE;
            }
            session.close();
            if (completedTruthfully) {
                assertEquals(ProgressiveStatus.DONE, session.step(),
                        "a session that finished stays DONE after close");
            } else {
                assertEquals(ProgressiveStatus.FAILED, session.step(),
                        "closing before DONE is an abort, never a success");
            }
        }
    }

    @Test
    void runToCompletionCallbackSeesTerminalLast(@TempDir Path dir) throws Exception {
        Path pdf = writeSynth(dir);
        try (PdfDocument doc = PdfDocument.open(pdf); PdfPage page = doc.page(0);
             Arena arena = Arena.ofConfined()) {
            MemorySegment buf = arena.allocate((long) W * H * 4);
            List<ProgressiveStatus> seen = new ArrayList<>();
            try (PdfPage.ProgressiveSession session =
                         page.startProgressiveRender(buf, W, H, RenderQuality.SCREEN)) {
                ProgressiveStatus terminal = session.runToCompletion(seen::add);
                assertEquals(ProgressiveStatus.DONE, terminal);
            }
            assertTrue(!seen.isEmpty(), "callback must observe at least the terminal step");
            assertEquals(ProgressiveStatus.DONE, seen.getLast());
            for (int i = 0; i < seen.size() - 1; i++) {
                assertEquals(ProgressiveStatus.TO_BE_CONTINUED, seen.get(i),
                        "only the terminal callback may be non-TO_BE_CONTINUED");
            }
        }
    }

    @Test
    void runToCompletionCallbackCancelAborts(@TempDir Path dir) throws Exception {
        Path pdf = writeSynth(dir);
        try (PdfDocument doc = PdfDocument.open(pdf); PdfPage page = doc.page(0);
             Arena arena = Arena.ofConfined()) {
            MemorySegment buf = arena.allocate((long) W * H * 4);
            AtomicReference<PdfPage.ProgressiveSession> ref = new AtomicReference<>();
            List<ProgressiveStatus> seen = new ArrayList<>();
            PdfPage.ProgressiveSession session =
                    page.startProgressiveRender(buf, W, H, RenderQuality.SCREEN);
            ref.set(session);
            ProgressiveStatus terminal = session.runToCompletion(status -> {
                seen.add(status);
                if (status == ProgressiveStatus.TO_BE_CONTINUED) {
                    ref.get().cancel();
                }
            });
            session.close();
            boolean sawInFlight = seen.contains(ProgressiveStatus.TO_BE_CONTINUED);
            if (sawInFlight) {
                assertEquals(ProgressiveStatus.FAILED, terminal,
                        "callback-cancelled render must end FAILED, not DONE");
                assertEquals(ProgressiveStatus.FAILED, session.step());
            } else {
                assertEquals(ProgressiveStatus.DONE, terminal);
            }
        }
    }

    @Test
    void runToCompletionCallbackThrowClosesSession(@TempDir Path dir) throws Exception {
        Path pdf = writeSynth(dir);
        try (PdfDocument doc = PdfDocument.open(pdf); PdfPage page = doc.page(0);
             Arena arena = Arena.ofConfined()) {
            MemorySegment buf = arena.allocate((long) W * H * 4);
            AtomicReference<ProgressiveStatus> firstSeen = new AtomicReference<>();
            PdfPage.ProgressiveSession session =
                    page.startProgressiveRender(buf, W, H, RenderQuality.SCREEN);
            assertThrows(IllegalStateException.class, () -> session.runToCompletion(status -> {
                firstSeen.set(status);
                throw new IllegalStateException("stop");
            }));
            if (firstSeen.get() == ProgressiveStatus.DONE) {
                assertEquals(ProgressiveStatus.DONE, session.step(),
                        "already-complete session stays DONE");
            } else {
                assertEquals(ProgressiveStatus.FAILED, session.step(),
                        "throw-closed in-flight session must report FAILED");
            }
            // Page must accept a fresh session after the failure path closed this one.
            try (PdfPage.ProgressiveSession next =
                         page.startProgressiveRender(buf, W, H, RenderQuality.SCREEN)) {
                assertEquals(ProgressiveStatus.DONE, next.runToCompletion(null));
            }
        }
    }

    @Test
    void synchronousRenderRejectedWhileProgressiveActive(@TempDir Path dir) throws Exception {
        Path pdf = writeSynth(dir);
        try (PdfDocument doc = PdfDocument.open(pdf); PdfPage page = doc.page(0);
             Arena arena = Arena.ofConfined()) {
            MemorySegment buf = arena.allocate((long) W * H * 4);
            MemorySegment other = arena.allocate((long) W * H * 4);
            PdfPage.ProgressiveSession session =
                    page.startProgressiveRender(buf, W, H, RenderQuality.SCREEN);
            boolean inFlight = !session.isRetired();
            if (inFlight) {
                ProgressiveStatus status = session.step();
                inFlight = status == ProgressiveStatus.TO_BE_CONTINUED;
            }
            if (inFlight) {
                assertThrows(IllegalStateException.class,
                        () -> page.renderInto(other, W, H, RenderQuality.SCREEN),
                        "renderInto during an active progressive session must be rejected");
                assertThrows(IllegalStateException.class,
                        () -> page.renderImage(72, RenderQuality.SCREEN),
                        "renderImage during an active progressive session must be rejected");
                session.close();
                // After abort the synchronous path works again.
                page.renderInto(other, W, H, RenderQuality.SCREEN);
            } else {
                // DONE-at-start: no session is active, guard must not false-positive.
                try (session) {
                    page.renderInto(other, W, H, RenderQuality.SCREEN);
                }
            }
        }
    }

    @Test
    void abortThenRestartOnFreshPageMatchesSyncPixels(@TempDir Path dir) throws Exception {
        // Rect-only content: repeated progressive renders of text-bearing pages
        // can differ from the synchronous render by small native antialiasing
        // deltas at glyph edges after earlier progressive sessions (probed;
        // first progressive render is byte-equal, see
        // progressiveDonePixelsEqualSyncPixels). Vector fills are exact.
        Path pdf = writeSynth(dir, false);
        try (PdfDocument doc = PdfDocument.open(pdf); Arena arena = Arena.ofConfined()) {
            MemorySegment syncBuf = arena.allocate((long) W * H * 4);
            MemorySegment progBuf = arena.allocate((long) W * H * 4);
            byte[] syncSnap;
            try (PdfPage page = doc.page(0)) {
                page.renderInto(syncBuf, W, H, RenderQuality.SCREEN);
                syncSnap = snap(syncBuf);
                // Abort whatever this session is (cancel immediate; may already be DONE).
                try (PdfPage.ProgressiveSession session =
                             page.startProgressiveRender(progBuf, W, H, RenderQuality.SCREEN)) {
                    session.cancel();
                    session.step();
                }
            }
            try (PdfPage page = doc.page(0)) {
                try (PdfPage.ProgressiveSession session =
                             page.startProgressiveRender(progBuf, W, H, RenderQuality.SCREEN)) {
                    assertEquals(ProgressiveStatus.DONE, session.runToCompletion(null));
                }
            }
            assertArrayEquals(syncSnap, snap(progBuf),
                    "restarted progressive render must match the synchronous final render");
        }
    }
}
