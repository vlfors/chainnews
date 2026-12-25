package dev.vlfors.chainnews.ingestion.internal.adapter.http;

import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSourceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Clock;
import java.util.HashSet;

@Component
class RestClientHttpFetcher implements HttpFetcher {

    private static final Logger LOG = LoggerFactory.getLogger(RestClientHttpFetcher.class);
    private static final int MAX_REDIRECTS = 5;
    private static final int MAX_RESPONSE_BYTES = 5 * 1024 * 1024;

    private final RestClient restClient;
    private final HostAddressResolver hostAddressResolver;
    private final Clock clock;

    @Autowired
    RestClientHttpFetcher(@Qualifier("googleNewsRestClient") RestClient restClient, Clock clock) {
        this(restClient, InetAddress::getAllByName, clock);
    }

    RestClientHttpFetcher(RestClient restClient, HostAddressResolver hostAddressResolver) {
        this(restClient, hostAddressResolver, Clock.systemUTC());
    }

    private RestClientHttpFetcher(RestClient restClient, HostAddressResolver hostAddressResolver, Clock clock) {
        this.restClient = restClient;
        this.hostAddressResolver = hostAddressResolver;
        this.clock = clock;
    }

    @Override
    public FetchedResource get(URI uri) {
        var startedAt = System.nanoTime();
        var currentUri = requirePublicHttpUri(uri);
        var visitedUris = new HashSet<URI>();

        for (int redirectCount = 0; redirectCount <= MAX_REDIRECTS; redirectCount++) {
            if (!visitedUris.add(currentUri)) {
                throw new NewsSourceException("News request redirect loop: " + currentUri);
            }

            var response = exchange(currentUri);
            if (!isRedirect(response.statusCode())) {
                LOG.debug(
                        "News HTTP GET uri={} finalUri={} status={} redirects={} bytes={} durationMs={}",
                        uri,
                        currentUri,
                        response.statusCode(),
                        redirectCount,
                        response.body().length,
                        Duration.ofNanos(System.nanoTime() - startedAt).toMillis());
                return new FetchedResource(
                        currentUri, response.statusCode(), response.mediaType(), response.body(), clock.instant());
            }
            if (redirectCount == MAX_REDIRECTS) {
                throw new NewsSourceException("News request exceeded " + MAX_REDIRECTS + " redirects");
            }
            if (response.location() == null) {
                throw new NewsSourceException("News redirect has no Location header: " + currentUri);
            }

            var nextUri = requirePublicHttpUri(currentUri.resolve(response.location()));
            rejectHttpsDowngrade(currentUri, nextUri);
            currentUri = nextUri;
        }

        throw new IllegalStateException("Redirect loop completed unexpectedly");
    }

    private HttpResult exchange(URI uri) {
        try {
            return restClient
                    .get()
                    .uri(uri)
                    .exchangeForRequiredValue((request, response) -> new HttpResult(
                            response.getStatusCode().value(),
                            response.getHeaders().getLocation(),
                            response.getHeaders().getContentType() == null
                                    ? null
                                    : response.getHeaders().getContentType().toString(),
                            readBody(response.getBody())));
        } catch (RestClientException exception) {
            throw new NewsSourceException("News request failed", exception);
        }
    }

    private byte[] readBody(InputStream inputStream) throws IOException {
        var body = inputStream.readNBytes(MAX_RESPONSE_BYTES + 1);
        if (body.length > MAX_RESPONSE_BYTES) {
            throw new NewsSourceException("News response exceeds " + MAX_RESPONSE_BYTES + " bytes");
        }
        return body;
    }

    private boolean isRedirect(int statusCode) {
        return statusCode == HttpStatus.MOVED_PERMANENTLY.value()
                || statusCode == HttpStatus.FOUND.value()
                || statusCode == HttpStatus.SEE_OTHER.value()
                || statusCode == HttpStatus.TEMPORARY_REDIRECT.value()
                || statusCode == HttpStatus.PERMANENT_REDIRECT.value();
    }

    private URI requireHttpUri(URI uri) {
        if (uri == null
                || uri.getHost() == null
                || (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme()))) {
            throw new UnsafeNewsUrlException("News request requires an absolute HTTP URL");
        }
        return uri;
    }

    private URI requirePublicHttpUri(URI uri) {
        try {
            return checkPublicHttpUri(uri);
        } catch (UnsafeNewsUrlException exception) {
            LOG.warn(
                    "Blocked unsafe news request host={} reason={}",
                    uri == null ? null : uri.getHost(),
                    exception.getMessage());
            throw exception;
        }
    }

    private URI checkPublicHttpUri(URI uri) {
        var validatedUri = requireHttpUri(uri);
        if (validatedUri.getUserInfo() != null) {
            throw new UnsafeNewsUrlException("News request URL must not contain user information");
        }
        requireStandardPort(validatedUri);

        InetAddress[] addresses;
        try {
            addresses = hostAddressResolver.resolve(validatedUri.getHost());
        } catch (UnknownHostException exception) {
            throw new NewsSourceException("News request host could not be resolved", exception);
        }
        if (addresses.length == 0) {
            throw new NewsSourceException("News request host resolved to no addresses");
        }
        for (var address : addresses) {
            if (isNonPublic(address)) {
                throw new UnsafeNewsUrlException("News request host resolves to a non-public address");
            }
        }
        return validatedUri;
    }

    private void requireStandardPort(URI uri) {
        int port = uri.getPort();
        if (port == -1) {
            return;
        }
        boolean standardPort = "http".equalsIgnoreCase(uri.getScheme()) && port == 80
                || "https".equalsIgnoreCase(uri.getScheme()) && port == 443;
        if (!standardPort) {
            throw new UnsafeNewsUrlException("News request URL uses a non-standard port");
        }
    }

    private boolean isNonPublic(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        if (address instanceof Inet4Address) {
            return isSpecialUseIpv4(address.getAddress());
        }
        if (address instanceof Inet6Address) {
            return isSpecialUseIpv6(address.getAddress());
        }
        return true;
    }

    private boolean isSpecialUseIpv4(byte[] address) {
        int first = Byte.toUnsignedInt(address[0]);
        int second = Byte.toUnsignedInt(address[1]);
        int third = Byte.toUnsignedInt(address[2]);
        return first == 0
                || first == 10
                || first == 127
                || first == 100 && second >= 64 && second <= 127
                || first == 169 && second == 254
                || first == 172 && second >= 16 && second <= 31
                || first == 192 && second == 0 && (third == 0 || third == 2)
                || first == 192 && second == 168
                || first == 198 && (second == 18 || second == 19)
                || first == 198 && second == 51 && third == 100
                || first == 203 && second == 0 && third == 113
                || first >= 224;
    }

    private boolean isSpecialUseIpv6(byte[] address) {
        int first = Byte.toUnsignedInt(address[0]);
        int second = Byte.toUnsignedInt(address[1]);
        int third = Byte.toUnsignedInt(address[2]);
        int fourth = Byte.toUnsignedInt(address[3]);
        if ((first & 0xfe) == 0xfc) {
            return true;
        }
        if (first == 0x20 && second == 0x01 && third == 0x0d && fourth == 0xb8) {
            return true;
        }
        if (isIpv4Mapped(address)) {
            return isSpecialUseIpv4(new byte[] {address[12], address[13], address[14], address[15]});
        }
        return false;
    }

    private boolean isIpv4Mapped(byte[] address) {
        for (int index = 0; index < 10; index++) {
            if (address[index] != 0) {
                return false;
            }
        }
        return address[10] == (byte) 0xff && address[11] == (byte) 0xff;
    }

    private void rejectHttpsDowngrade(URI currentUri, URI nextUri) {
        if ("https".equalsIgnoreCase(currentUri.getScheme()) && "http".equalsIgnoreCase(nextUri.getScheme())) {
            throw new UnsafeNewsUrlException("News redirect from HTTPS to HTTP is not allowed");
        }
    }

    private record HttpResult(int statusCode, URI location, String mediaType, byte[] body) {}

    @FunctionalInterface
    interface HostAddressResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }
}
