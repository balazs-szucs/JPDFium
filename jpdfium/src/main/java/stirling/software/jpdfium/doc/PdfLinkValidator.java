package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Enumerates PDF text links and validates URLs without following unvalidated redirects.
 * Only plain-text URLs found by {@link PdfWebLinks} are inspected; annotation-only
 * actions are not. Unsafe schemes, hosts, and private network targets are rejected.
 */
public final class PdfLinkValidator {

    /** Maximum number of redirect hops followed when redirect following is enabled. */
    public static final int MAX_REDIRECTS = 5;

    private static final int MAX_URL_LENGTH = 8192;
    private static final String USER_AGENT = "JPDFium-LinkValidator/1.0";
    private static final HostResolver DEFAULT_RESOLVER = InetAddress::getAllByName;
    private static final HttpProbe DEFAULT_PROBE = (client, request) -> {
        HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
        String location = response.headers().firstValue("Location").orElse(null);
        return new ProbeResponse(response.statusCode(), location);
    };

    private PdfLinkValidator() {}

    /** Resolves a host name to all of its addresses. */
    @FunctionalInterface
    public interface HostResolver {
        /**
         * Resolve every address for a host.
         *
         * @param host host name or IP literal
         * @return non-empty resolved addresses
         * @throws UnknownHostException if resolution fails
         */
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    @FunctionalInterface
    interface HttpProbe {
        ProbeResponse head(HttpClient client, HttpRequest request)
                throws IOException, InterruptedException;
    }

    record ProbeResponse(int statusCode, String location) {}

    /** Status of a validated link. */
    public enum LinkStatus {
        /** Link was reachable with a 2xx response. */
        VALID,
        /** Link returned a redirect response. */
        REDIRECT,
        /** Link returned a non-success HTTP response. */
        BROKEN,
        /** Link request timed out. */
        TIMEOUT,
        /** URL failed validation before any connection was made. */
        INVALID_URL,
        /** Link validation failed while connecting or resolving. */
        ERROR,
        /** Link was enumerated but not validated. */
        UNCHECKED
    }

    /**
     * A validated link with its status.
     *
     * @param pageIndex zero-based page index
     * @param url link URL
     * @param status validation status
     * @param httpStatusCode HTTP status code, or zero if unavailable
     * @param redirectTarget redirect location if reported
     * @param responseTimeMs elapsed validation time in milliseconds
     */
    public record LinkResult(
            int pageIndex,
            String url,
            LinkStatus status,
            int httpStatusCode,
            String redirectTarget,
            long responseTimeMs
    ) {}

    /**
     * Complete report of all links in a document.
     *
     * @param links validation results
     */
    public record LinkReport(List<LinkResult> links) {
        public LinkReport {
            links = links == null ? List.of() : List.copyOf(links);
        }

        /** Number of links confirmed reachable. */
        public long valid() {
            return count(LinkStatus.VALID);
        }

        /** Number of links returning a non-success response. */
        public long broken() {
            return count(LinkStatus.BROKEN);
        }

        /** Number of links reporting a redirect. */
        public long redirected() {
            return count(LinkStatus.REDIRECT);
        }

        /** Number of links that timed out. */
        public long timeout() {
            return count(LinkStatus.TIMEOUT);
        }

        /** Number of links with validation or URL safety errors. */
        public long errors() {
            return links.stream()
                    .filter(l -> l.status() == LinkStatus.ERROR || l.status() == LinkStatus.INVALID_URL)
                    .count();
        }

        /** Number of enumerated links that were not checked. */
        public long unchecked() {
            return count(LinkStatus.UNCHECKED);
        }

        private long count(LinkStatus status) {
            return links.stream().filter(l -> l.status() == status).count();
        }

        /**
         * Human-readable one-line summary of the report counts.
         *
         * @return summary text
         */
        public String summary() {
            return String.format(Locale.ROOT,
                    "%d links: %d valid, %d broken, %d redirected, %d timeout, %d errors, %d unchecked",
                    links.size(), valid(), broken(), redirected(), timeout(), errors(), unchecked());
        }
    }

    /**
     * Validate all links using default settings.
     *
     * @param doc open PDF document
     * @return complete link report
     */
    public static LinkReport validate(PdfDocument doc) {
        return validate(doc, Duration.ofSeconds(5), 10, true);
    }

    /**
     * Validate all links with options, disallowing private network addresses.
     *
     * @param doc open PDF document
     * @param timeout timeout per request
     * @param parallelism max concurrent HTTP requests
     * @param followRedirects if true, follow validated redirects
     * @return complete link report
     */
    public static LinkReport validate(PdfDocument doc, Duration timeout,
                                       int parallelism, boolean followRedirects) {
        return validate(doc, timeout, parallelism, followRedirects, false);
    }

    /**
     * Validate all links with options and an explicit private address policy.
     *
     * @param doc open PDF document
     * @param timeout positive timeout per request
     * @param parallelism concurrency limit of at least one
     * @param followRedirects if true, follow up to {@link #MAX_REDIRECTS} validated hops
     * @param allowPrivateAddresses if true, permit loopback and private targets
     * @return complete link report
     */
    public static LinkReport validate(PdfDocument doc, Duration timeout,
                                       int parallelism, boolean followRedirects,
                                       boolean allowPrivateAddresses) {
        return validate(doc, timeout, parallelism, followRedirects, allowPrivateAddresses,
                DEFAULT_RESOLVER, DEFAULT_PROBE);
    }

    static LinkReport validate(PdfDocument doc, Duration timeout, int parallelism,
                               boolean followRedirects, boolean allowPrivateAddresses,
                               HostResolver resolver, HttpProbe probe) {
        Objects.requireNonNull(timeout, "timeout");
        Objects.requireNonNull(resolver, "resolver");
        Objects.requireNonNull(probe, "probe");
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        if (parallelism < 1) {
            throw new IllegalArgumentException("parallelism must be at least 1");
        }
        Objects.requireNonNull(doc, "doc");

        List<PageLink> pageLinks = collectLinks(doc);
        if (pageLinks.isEmpty()) {
            return new LinkReport(List.of());
        }

        ExecutorService executor = Executors.newFixedThreadPool(
                Math.min(parallelism, pageLinks.size()));
        try (HttpClient client = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .proxy(HttpClient.Builder.NO_PROXY)
                .build()) {
            List<CompletableFuture<LinkResult>> futures = new ArrayList<>(pageLinks.size());
            for (PageLink pl : pageLinks) {
                futures.add(CompletableFuture.supplyAsync(
                        () -> validateLink(client, pl.pageIndex(), pl.url(), timeout,
                                followRedirects, allowPrivateAddresses, resolver, probe),
                        executor));
            }
            List<LinkResult> results = new ArrayList<>(pageLinks.size());
            for (CompletableFuture<LinkResult> future : futures) {
                results.add(future.join());
            }
            return new LinkReport(results);
        } finally {
            executor.shutdown();
        }
    }

    /**
     * Enumerate all URLs without validating them (no network access).
     *
     * @param doc open PDF document
     * @return unmodifiable results with {@link LinkStatus#UNCHECKED}
     */
    public static List<LinkResult> enumerate(PdfDocument doc) {
        Objects.requireNonNull(doc, "doc");
        List<LinkResult> results = new ArrayList<>();
        for (int p = 0; p < doc.pageCount(); p++) {
            try (PdfPage page = doc.page(p)) {
                List<WebLink> webLinks = PdfWebLinks.extract(page.rawHandleForRead(), p);
                for (WebLink wl : webLinks) {
                    results.add(new LinkResult(p, wl.url(), LinkStatus.UNCHECKED, 0, null, 0));
                }
            }
        }
        return List.copyOf(results);
    }

    /**
     * Check whether a URL is syntactically safe and resolves only to allowed addresses.
     *
     * @param url URL to check
     * @param allowPrivateAddresses if true, permit loopback and private targets
     * @return true when the URL is safe to request
     */
    public static boolean checkUrlSafety(String url, boolean allowPrivateAddresses) {
        return checkUrlSafety(url, allowPrivateAddresses, DEFAULT_RESOLVER);
    }

    static boolean checkUrlSafety(String url, boolean allowPrivateAddresses,
                                  HostResolver resolver) {
        return checkUrlSafetyStatus(url, allowPrivateAddresses, resolver) == LinkStatus.VALID;
    }

    static LinkStatus checkUrlSafetyStatus(String url, boolean allowPrivateAddresses,
                                           HostResolver resolver) {
        if (url == null || url.isEmpty() || url.length() > MAX_URL_LENGTH || hasUnsafeChars(url)) {
            return LinkStatus.INVALID_URL;
        }
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            return LinkStatus.INVALID_URL;
        }
        return checkUriSafety(uri, allowPrivateAddresses, resolver);
    }

    static LinkResult validateLink(HttpClient client, int pageIndex, String url, Duration timeout,
                                   boolean followRedirects, boolean allowPrivateAddresses) {
        return validateLink(client, pageIndex, url, timeout, followRedirects,
                allowPrivateAddresses, DEFAULT_RESOLVER, DEFAULT_PROBE);
    }

    static LinkResult validateLink(HttpClient client, int pageIndex, String url, Duration timeout,
                                   boolean followRedirects, boolean allowPrivateAddresses,
                                   HostResolver resolver, HttpProbe probe) {
        long start = System.nanoTime();
        LinkStatus initialSafety = checkUrlSafetyStatus(url, allowPrivateAddresses, resolver);
        if (initialSafety != LinkStatus.VALID) {
            return result(pageIndex, url, initialSafety, 0, null, start);
        }
        URI current;
        try {
            current = URI.create(url);
        } catch (IllegalArgumentException e) {
            return result(pageIndex, url, LinkStatus.INVALID_URL, 0, null, start);
        }

        int redirectsFollowed = 0;
        try {
            while (true) {
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(current)
                        .method("HEAD", HttpRequest.BodyPublishers.noBody())
                        .timeout(timeout)
                        .header("User-Agent", USER_AGENT)
                        .build();
                ProbeResponse response = probe.head(client, request);
                int status = response.statusCode();
                if (status >= 200 && status < 300) {
                    return result(pageIndex, url, LinkStatus.VALID, status, null, start);
                }
                if (status < 300 || status >= 400) {
                    return result(pageIndex, url, LinkStatus.BROKEN, status, null, start);
                }

                String location = response.location();
                if (!isFollowableRedirect(status) || !followRedirects) {
                    return result(pageIndex, url, LinkStatus.REDIRECT, status, location, start);
                }
                if (location == null || location.isBlank() || redirectsFollowed >= MAX_REDIRECTS) {
                    return result(pageIndex, url, LinkStatus.REDIRECT, status, location, start);
                }
                if (location.length() > MAX_URL_LENGTH || hasUnsafeChars(location)) {
                    return result(pageIndex, url, LinkStatus.INVALID_URL, status, location, start);
                }
                URI next;
                try {
                    next = current.resolve(location);
                } catch (IllegalArgumentException e) {
                    return result(pageIndex, url, LinkStatus.INVALID_URL, status, location, start);
                }
                LinkStatus hopSafety = checkUriSafety(next, allowPrivateAddresses, resolver);
                if (hopSafety != LinkStatus.VALID) {
                    return result(pageIndex, url, hopSafety, 0, location, start);
                }
                current = next;
                redirectsFollowed++;
            }
        } catch (HttpTimeoutException e) {
            return result(pageIndex, url, LinkStatus.TIMEOUT, 0, null, start);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return result(pageIndex, url, LinkStatus.ERROR, 0, null, start);
        } catch (IOException | RuntimeException e) {
            return result(pageIndex, url, LinkStatus.ERROR, 0, null, start);
        }
    }

    private static List<PageLink> collectLinks(PdfDocument doc) {
        List<PageLink> pageLinks = new ArrayList<>();
        for (int p = 0; p < doc.pageCount(); p++) {
            try (PdfPage page = doc.page(p)) {
                List<WebLink> webLinks = PdfWebLinks.extract(page.rawHandleForRead(), p);
                for (WebLink wl : webLinks) {
                    pageLinks.add(new PageLink(p, wl.url()));
                }
            }
        }
        return pageLinks;
    }

    private static LinkResult result(int pageIndex, String url, LinkStatus status,
                                     int httpStatusCode, String redirectTarget, long startNanos) {
        long elapsedMs = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
        return new LinkResult(pageIndex, url, status, httpStatusCode, redirectTarget, elapsedMs);
    }

    private static boolean isFollowableRedirect(int status) {
        return switch (status) {
            case 301, 302, 303, 307, 308 -> true;
            default -> false;
        };
    }

    private static LinkStatus checkUriSafety(URI uri, boolean allowPrivateAddresses,
                                             HostResolver resolver) {
        if (uri == null || uri.isOpaque()) {
            return LinkStatus.INVALID_URL;
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            return LinkStatus.INVALID_URL;
        }
        if (uri.getRawUserInfo() != null) {
            return LinkStatus.INVALID_URL;
        }
        String host = uri.getHost();
        if (host == null || host.isEmpty()) {
            return LinkStatus.INVALID_URL;
        }
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        if (host.isEmpty() || hasUnsafeChars(host)) {
            return LinkStatus.INVALID_URL;
        }
        int port = uri.getPort();
        if (port > 65535) {
            return LinkStatus.INVALID_URL;
        }
        if (!allowPrivateAddresses && isBlockedHostName(host)) {
            return LinkStatus.INVALID_URL;
        }
        if (resolver == null) {
            return LinkStatus.ERROR;
        }
        InetAddress[] addresses;
        try {
            addresses = resolver.resolve(host);
        } catch (UnknownHostException | RuntimeException e) {
            return LinkStatus.ERROR;
        }
        if (addresses == null || addresses.length == 0) {
            return LinkStatus.ERROR;
        }
        if (!allowPrivateAddresses) {
            for (InetAddress address : addresses) {
                if (address == null || isBlockedAddress(address)) {
                    return address == null ? LinkStatus.ERROR : LinkStatus.INVALID_URL;
                }
            }
        }
        return LinkStatus.VALID;
    }

    private static boolean hasUnsafeChars(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= 0x20 || c == 0x7F || Character.isWhitespace(c)
                    || Character.isSpaceChar(c) || Character.isISOControl(c)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBlockedHostName(String host) {
        String lower = host.toLowerCase(Locale.ROOT);
        return "localhost".equals(lower) || lower.endsWith(".localhost");
    }

    private static boolean isBlockedAddress(InetAddress address) {
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            return isBlockedIpv4(bytes, 0);
        }
        if (bytes.length == 16) {
            return isBlockedIpv6(bytes);
        }
        return true;
    }

    private static boolean isBlockedIpv4(byte[] bytes, int offset) {
        int a = bytes[offset] & 0xFF;
        int b = bytes[offset + 1] & 0xFF;
        int c = bytes[offset + 2] & 0xFF;
        if (a == 0 || a == 10 || a == 127) {
            return true;
        }
        if (a == 100 && b >= 64 && b <= 127) {
            return true;
        }
        if (a == 169 && b == 254) {
            return true;
        }
        if (a == 172 && b >= 16 && b <= 31) {
            return true;
        }
        if (a == 192 && b == 168) {
            return true;
        }
        if (a == 192 && b == 0 && (c == 0 || c == 2)) {
            return true;
        }
        if (a == 192 && b == 88 && c == 99) {
            return true;
        }
        if (a == 198 && (b == 18 || b == 19 || (b == 51 && c == 100))) {
            return true;
        }
        if (a == 203 && b == 0 && c == 113) {
            return true;
        }
        return a >= 224;
    }

    private static boolean isBlockedIpv6(byte[] b) {
        boolean allZero = true;
        for (byte value : b) {
            if (value != 0) {
                allZero = false;
                break;
            }
        }
        if (allZero) {
            return true;
        }
        boolean first10Zero = true;
        for (int i = 0; i < 10; i++) {
            if (b[i] != 0) {
                first10Zero = false;
                break;
            }
        }
        boolean first12Zero = first10Zero && b[10] == 0 && b[11] == 0;
        boolean first15Zero = first12Zero && b[12] == 0 && b[13] == 0 && b[14] == 0;
        if (first15Zero && b[15] == 1) {
            return true;
        }
        if (first10Zero && (b[10] & 0xFF) == 0xFF && (b[11] & 0xFF) == 0xFF) {
            return isBlockedIpv4(b, 12);
        }
        if (first12Zero) {
            return isBlockedIpv4(b, 12);
        }
        int b0 = b[0] & 0xFF;
        int b1 = b[1] & 0xFF;
        if ((b0 & 0xFE) == 0xFC) {
            return true;
        }
        if (b0 == 0xFE && (b1 & 0xC0) == 0x80) {
            return true;
        }
        if (b0 == 0xFE && (b1 & 0xC0) == 0xC0) {
            return true;
        }
        if (b0 == 0xFF) {
            return true;
        }
        if (b0 == 0x00 && b1 == 0x64 && (b[2] & 0xFF) == 0xFF && (b[3] & 0xFF) == 0x9B
                && bytesZero(b, 4, 12)) {
            return isBlockedIpv4(b, 12);
        }
        if (b0 == 0x20 && b1 == 0x02) {
            return isBlockedIpv4(b, 2);
        }
        return b0 == 0x20 && b1 == 0x01 && b[2] == 0 && b[3] == 0;
    }

    private static boolean bytesZero(byte[] bytes, int from, int to) {
        for (int i = from; i < to; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private record PageLink(int pageIndex, String url) {}
}
