package stirling.software.jpdfium.doc;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure unit tests for link URL safety and manual redirect validation. */
class PdfLinkValidatorTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(3);

    private final AtomicInteger secretHits = new AtomicInteger();
    private final AtomicInteger loopHits = new AtomicInteger();

    private HttpServer server;
    private ExecutorService serverExecutor;
    private String baseUrl;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(
                new InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
        serverExecutor = Executors.newFixedThreadPool(2);
        server.setExecutor(serverExecutor);
        server.createContext("/ok", exchange -> respond(exchange, 200, null));
        server.createContext("/missing", exchange -> respond(exchange, 404, null));
        server.createContext("/secret", exchange -> {
            secretHits.incrementAndGet();
            respond(exchange, 200, null);
        });
        server.createContext("/redirect", exchange -> respond(exchange, 302, "/ok"));
        server.createContext("/loop", exchange -> {
            loopHits.incrementAndGet();
            respond(exchange, 302, "/loop");
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
        if (serverExecutor != null) {
            serverExecutor.shutdownNow();
        }
    }

    @ParameterizedTest(name = "rejects unsafe syntax: {0}")
    @ValueSource(strings = {
            "javascript:alert(1)",
            "file:///etc/passwd",
            "data:text/plain,hello",
            "ftp://example.com/file",
            "http://user@example.com/",
            "http://user:pass@example.com/",
            "http://",
            "http:///path",
            "http://exa mple.com/",
            "http://example.com/\r\nX-Injected: 1",
            "http://example.com/\t",
            ""
    })
    void rejectsUnsafeUrlSyntax(String url) {
        assertFalse(PdfLinkValidator.checkUrlSafety(url, false));
        assertFalse(PdfLinkValidator.checkUrlSafety(url, true));
    }

    @ParameterizedTest(name = "blocks target: {0}")
    @ValueSource(strings = {
            "http://127.0.0.1/",
            "http://[::1]/",
            "http://169.254.169.254/latest/meta-data/",
            "http://10.0.0.1/",
            "http://172.16.5.4/",
            "http://192.168.1.1/",
            "http://100.64.0.1/",
            "http://[fc00::1]/",
            "http://[fe80::1]/",
            "http://0.0.0.0/",
            "http://[::ffff:127.0.0.1]/",
            "http://[::ffff:169.254.169.254]/",
            "http://localhost/"
    })
    void blocksPrivateAndSpecialTargetsByDefault(String url) {
        assertFalse(PdfLinkValidator.checkUrlSafety(url, false));
    }

    @Test
    void allowsPublicIpLiteralAndPrivateTargetsWhenExplicitlyAllowed() {
        assertTrue(PdfLinkValidator.checkUrlSafety("http://93.184.216.34/", false));
        assertTrue(PdfLinkValidator.checkUrlSafety("http://127.0.0.1/", true));
        assertTrue(PdfLinkValidator.checkUrlSafety("http://169.254.169.254/", true));
    }

    @Test
    void dnsFailureFailsClosedWithoutConnecting() throws Exception {
        PdfLinkValidator.HostResolver failing = host -> {
            throw new UnknownHostException(host);
        };
        assertFalse(PdfLinkValidator.checkUrlSafety("http://example.invalid/", false, failing));

        AtomicInteger probes = new AtomicInteger();
        PdfLinkValidator.HttpProbe probe = (client, request) -> {
            probes.incrementAndGet();
            return new PdfLinkValidator.ProbeResponse(200, null);
        };
        try (HttpClient client = testClient()) {
            PdfLinkValidator.LinkResult result = PdfLinkValidator.validateLink(
                    client, 3, "http://example.invalid/", TIMEOUT,
                    false, false, failing, probe);
            assertEquals(PdfLinkValidator.LinkStatus.ERROR, result.status());
            assertEquals(3, result.pageIndex());
        }
        assertEquals(0, probes.get(), "unresolvable host must not be requested");
    }

    @Test
    void defaultPolicyBlocksLoopbackBeforeConnecting() throws Exception {
        try (HttpClient client = testClient()) {
            PdfLinkValidator.LinkResult result = PdfLinkValidator.validateLink(
                    client, 0, baseUrl + "/secret", TIMEOUT, true, false);
            assertEquals(PdfLinkValidator.LinkStatus.INVALID_URL, result.status());
        }
        assertEquals(0, secretHits.get(), "blocked loopback target must not reach the server");
    }

    @Test
    void redirectToLoopbackIsBlockedBeforeSecondHop() throws Exception {
        PdfLinkValidator.HostResolver resolver = host -> {
            if ("public.example".equals(host)) {
                return new InetAddress[] {
                        InetAddress.getByAddress("public.example",
                                new byte[] {(byte) 93, (byte) 184, (byte) 216, (byte) 34})
                };
            }
            return InetAddress.getAllByName(host);
        };
        AtomicInteger probes = new AtomicInteger();
        AtomicReference<URI> first = new AtomicReference<>();
        PdfLinkValidator.HttpProbe probe = (client, request) -> {
            probes.incrementAndGet();
            first.set(request.uri());
            return new PdfLinkValidator.ProbeResponse(302, baseUrl + "/secret");
        };
        try (HttpClient client = testClient()) {
            PdfLinkValidator.LinkResult result = PdfLinkValidator.validateLink(
                    client, 0, "http://public.example/start", TIMEOUT,
                    true, false, resolver, probe);
            assertEquals(PdfLinkValidator.LinkStatus.INVALID_URL, result.status());
            assertEquals(baseUrl + "/secret", result.redirectTarget());
        }
        assertEquals(1, probes.get(), "blocked redirect hop must not be requested");
        assertEquals(URI.create("http://public.example/start"), first.get());
        assertEquals(0, secretHits.get());
    }

    @Test
    void redirectToNonHttpSchemeIsRejected() throws Exception {
        PdfLinkValidator.HostResolver resolver = host -> new InetAddress[] {
                InetAddress.getByAddress("public.example",
                        new byte[] {(byte) 93, (byte) 184, (byte) 216, (byte) 34})
        };
        AtomicInteger probes = new AtomicInteger();
        PdfLinkValidator.HttpProbe probe = (client, request) -> {
            probes.incrementAndGet();
            return new PdfLinkValidator.ProbeResponse(302, "javascript:alert(1)");
        };
        try (HttpClient client = testClient()) {
            PdfLinkValidator.LinkResult result = PdfLinkValidator.validateLink(
                    client, 0, "http://public.example/start", TIMEOUT,
                    true, false, resolver, probe);
            assertEquals(PdfLinkValidator.LinkStatus.INVALID_URL, result.status());
        }
        assertEquals(1, probes.get());
    }

    @Test
    void allowPrivateAddressesValidatesLocalResponsesAndRedirects() throws Exception {
        try (HttpClient client = testClient()) {
            var ok = PdfLinkValidator.validateLink(
                    client, 0, baseUrl + "/ok", TIMEOUT, true, true);
            assertEquals(PdfLinkValidator.LinkStatus.VALID, ok.status());
            assertEquals(200, ok.httpStatusCode());

            var missing = PdfLinkValidator.validateLink(
                    client, 0, baseUrl + "/missing", TIMEOUT, false, true);
            assertEquals(PdfLinkValidator.LinkStatus.BROKEN, missing.status());
            assertEquals(404, missing.httpStatusCode());

            var redirect = PdfLinkValidator.validateLink(
                    client, 0, baseUrl + "/redirect", TIMEOUT, false, true);
            assertEquals(PdfLinkValidator.LinkStatus.REDIRECT, redirect.status());
            assertEquals(302, redirect.httpStatusCode());
            assertEquals("/ok", redirect.redirectTarget());

            var followed = PdfLinkValidator.validateLink(
                    client, 0, baseUrl + "/redirect", TIMEOUT, true, true);
            assertEquals(PdfLinkValidator.LinkStatus.VALID, followed.status());
            assertEquals(200, followed.httpStatusCode());
        }
    }

    @Test
    void redirectLoopStopsAtMaximumHops() throws Exception {
        try (HttpClient client = testClient()) {
            var result = PdfLinkValidator.validateLink(
                    client, 0, baseUrl + "/loop", TIMEOUT, true, true);
            assertEquals(PdfLinkValidator.LinkStatus.REDIRECT, result.status());
            assertEquals(302, result.httpStatusCode());
            assertEquals("/loop", result.redirectTarget());
        }
        assertEquals(PdfLinkValidator.MAX_REDIRECTS + 1, loopHits.get());
    }

    @Test
    void timeoutMapsToTimeoutStatus() throws Exception {
        PdfLinkValidator.HttpProbe probe = (client, request) -> {
            throw new HttpTimeoutException("timed out");
        };
        try (HttpClient client = testClient()) {
            PdfLinkValidator.LinkResult result = PdfLinkValidator.validateLink(
                    client, 0, "http://93.184.216.34/", TIMEOUT,
                    false, false, InetAddress::getAllByName, probe);
            assertEquals(PdfLinkValidator.LinkStatus.TIMEOUT, result.status());
        }
    }

    @Test
    void enumerateStatusIsUncheckedAndReportCountsSeparately() {
        var unchecked = new PdfLinkValidator.LinkResult(
                0, "https://example.com", PdfLinkValidator.LinkStatus.UNCHECKED, 0, null, 0);
        var report = new PdfLinkValidator.LinkReport(List.of(unchecked));
        assertEquals(1, report.unchecked());
        assertEquals(0, report.valid());
        assertEquals(0, report.errors());
        assertTrue(report.summary().contains("1 unchecked"));
    }

    @Test
    void validateRejectsInvalidArgumentsBeforeOpeningDocument() {
        assertThrows(NullPointerException.class, () -> PdfLinkValidator.validate(null));
        assertThrows(IllegalArgumentException.class,
                () -> PdfLinkValidator.validate(null, TIMEOUT, 0, false));
        assertThrows(IllegalArgumentException.class,
                () -> PdfLinkValidator.validate(null, Duration.ZERO, 1, false));
    }

    private static HttpClient testClient() {
        return HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .proxy(HttpClient.Builder.NO_PROXY)
                .build();
    }

    private static void respond(HttpExchange exchange, int status, String location)
            throws IOException {
        try {
            if (location != null) {
                exchange.getResponseHeaders().set("Location", location);
            }
            exchange.sendResponseHeaders(status, -1);
        } finally {
            exchange.close();
        }
    }
}
