package dev.vlfors.chainnews.query;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;

@Component
@ConditionalOnProperty(prefix = "chainnews.query", name = "enabled", havingValue = "true")
@Order(Ordered.HIGHEST_PRECEDENCE + 40)
final class QueryHttpFilter extends OncePerRequestFilter {
    static final String CORRELATION_ID = "dev.vlfors.chainnews.query.correlationId";
    static final String STARTED_AT_NANOS = "dev.vlfors.chainnews.query.startedAtNanos";
    private static final int MAX_IN_FLIGHT = 8;
    private static final int MAX_URI_BYTES = 2048;
    private static final byte[] RATE_LIMIT_DOMAIN = "rate-limit-v1\0".getBytes(StandardCharsets.UTF_8);
    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private static final PathPattern EVENTS = PathPatternParser.defaultInstance.parse("/api/v1/events");
    private static final PathPattern CHAINS = PathPatternParser.defaultInstance.parse("/api/v1/chains");
    private static final PathPattern EVENT_CHAINS =
            PathPatternParser.defaultInstance.parse("/api/v1/events/{eventId}/chains");
    private static final PathPattern CHAIN_DETAIL = PathPatternParser.defaultInstance.parse("/api/v1/chains/{chainId}");

    private final QueryRateLimitStore rateLimits;
    private final ObjectMapper json;
    private final SecretKeySpec digestKey;
    private final Semaphore inFlight = new Semaphore(MAX_IN_FLIGHT);

    QueryHttpFilter(
            QueryRateLimitStore rateLimits,
            ObjectMapper json,
            @Value("${chainnews.query.cursor-secret:}") String secret) {
        this.rateLimits = rateLimits;
        this.json = json;
        var key = secret.getBytes(StandardCharsets.UTF_8);
        if (secret.isBlank() || key.length < 32) {
            throw new IllegalArgumentException("The Query API requires a signing secret of at least 32 bytes");
        }
        this.digestKey = new SecretKeySpec(key, HMAC_ALGORITHM);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var family = quotaFamily(request);
        if (family == null) {
            chain.doFilter(request, response);
            return;
        }

        var correlationId = UUID.randomUUID();
        request.setAttribute(CORRELATION_ID, correlationId);
        request.setAttribute(STARTED_AT_NANOS, System.nanoTime());
        response.setHeader("X-Correlation-Id", correlationId.toString());
        try (var ignored = MDC.putCloseable("correlationId", correlationId.toString())) {
            if (uriBytes(request) > MAX_URI_BYTES) {
                problem(request, response, 400, "Bad Request", "INVALID_REQUEST");
                return;
            }
            if (!inFlight.tryAcquire()) {
                unavailable(request, response, "SERVICE_OVERLOADED");
                return;
            }
            try {
                if (rateLimit(request, response, family)) {
                    chain.doFilter(request, response);
                }
            } finally {
                inFlight.release();
            }
        }
    }

    private boolean rateLimit(
            HttpServletRequest request, HttpServletResponse response, QueryRateLimitStore.Family family)
            throws IOException {
        int retryAfter;
        try {
            retryAfter = rateLimits.admit(clientKey(request.getRemoteAddr()), family);
        } catch (DataAccessException | TransactionException | IllegalArgumentException unavailable) {
            unavailable(request, response, "UPSTREAM_READ_UNAVAILABLE");
            return false;
        }

        if (retryAfter < 0) {
            unavailable(request, response, "SERVICE_OVERLOADED");
        } else if (retryAfter > 0) {
            response.setHeader("Retry-After", Integer.toString(retryAfter));
            problem(request, response, 429, "Too Many Requests", "RATE_LIMIT_EXCEEDED");
        }
        return retryAfter == 0;
    }

    private static QueryRateLimitStore.Family quotaFamily(HttpServletRequest request) {
        if (!"GET".equals(request.getMethod()) && !"HEAD".equals(request.getMethod())) {
            return null;
        }
        var path = ServletRequestPathUtils.parse(request).pathWithinApplication();
        if (EVENTS.matches(path)) {
            return QueryRateLimitStore.Family.EVENTS;
        }
        if (CHAINS.matches(path) || EVENT_CHAINS.matches(path)) {
            return QueryRateLimitStore.Family.CHAINS;
        }
        return CHAIN_DETAIL.matches(path) ? QueryRateLimitStore.Family.CHAIN_DETAIL : null;
    }

    private static int uriBytes(HttpServletRequest request) {
        var bytes = request.getRequestURI().getBytes(StandardCharsets.UTF_8).length;
        var query = request.getQueryString();
        return query == null ? bytes : bytes + 1 + query.getBytes(StandardCharsets.UTF_8).length;
    }

    private byte[] clientKey(String remoteAddress) {
        var address = InetAddress.ofLiteral(remoteAddress).getAddress();
        var network = address.length == 16 ? Arrays.copyOf(address, 8) : address;
        try {
            var mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(digestKey);
            mac.update(RATE_LIMIT_DOMAIN);
            return mac.doFinal(network);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Unable to initialize the Query API client digest", e);
        }
    }

    private void unavailable(HttpServletRequest request, HttpServletResponse response, String code) throws IOException {
        problem(request, response, 503, "Service Unavailable", code);
    }

    private void problem(
            HttpServletRequest request, HttpServletResponse response, int status, String title, String code)
            throws IOException {
        response.setStatus(status);
        response.setHeader("Cache-Control", "no-store");
        response.setContentType("application/problem+json");
        if (!"HEAD".equals(request.getMethod())) {
            json.writeValue(
                    response.getOutputStream(),
                    Map.of("type", "about:blank", "title", title, "status", status, "code", code));
        }
    }
}
