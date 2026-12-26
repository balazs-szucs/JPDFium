package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.doc.PdfLinkValidator.LinkResult;
import stirling.software.jpdfium.doc.PdfLinkValidator.LinkStatus;
import stirling.software.jpdfium.doc.PdfLinkValidator.PageLink;

class PdfLinkValidatorTest {

    @Test
    void validatesOnVirtualThreadsWithBoundedParallelismAndPreservesOrder() throws IOException {
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger peakInFlight = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/ok", exchange -> {
            int current = inFlight.incrementAndGet();
            peakInFlight.accumulateAndGet(current, Math::max);
            try {
                Thread.sleep(30);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                inFlight.decrementAndGet();
            }
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.createContext("/missing", exchange -> {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            List<PageLink> links = new ArrayList<>();
            String host = InetAddress.getLoopbackAddress().getHostAddress();
            for (int i = 0; i < 6; i++) {
                links.add(new PageLink(i, "http://" + host + ":" + port + "/ok?i=" + i));
            }
            links.add(new PageLink(6, "http://" + host + ":" + port + "/missing"));
            links.add(new PageLink(7, "ftp://example.com/file"));

            List<LinkResult> results =
                    PdfLinkValidator.validateAll(links, Duration.ofSeconds(5), 2, false);
            assertEquals(8, results.size());
            for (int i = 0; i < 6; i++) {
                assertEquals(i, results.get(i).pageIndex());
                assertEquals(LinkStatus.VALID, results.get(i).status());
                assertEquals(200, results.get(i).httpStatusCode());
            }
            assertEquals(LinkStatus.BROKEN, results.get(6).status());
            assertEquals(404, results.get(6).httpStatusCode());
            assertEquals(LinkStatus.INVALID_URL, results.get(7).status());
            assertTrue(peakInFlight.get() <= 2,
                    "peak in-flight exceeded parallelism bound: " + peakInFlight.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsNonPositiveParallelism() {
        assertThrows(IllegalArgumentException.class,
                () -> PdfLinkValidator.validateAll(List.of(), Duration.ofSeconds(1), 0, false));
    }
}
