package dev.vlfors.chainnews.ingestion.internal.domain;

import java.net.IDN;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;

/**
 * Defines deterministic URL normalization and SHA-256 fingerprints used by article
 * identity, content comparison, and raw-payload integrity checks.
 */
public final class ArticleIdentityPolicy {

    private static final Set<String> TRACKING_PARAMETERS = Set.of("gclid", "fbclid");

    public URI normalizeUrl(URI uri) {
        requireHttpUri(uri);
        if (uri.getUserInfo() != null) {
            throw new IllegalArgumentException("Article URL must not contain user information");
        }

        var scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        var host = normalizedHost(uri.getHost());
        int port = normalizedPort(scheme, uri.getPort());
        var path = normalizedPath(uri);
        var query = normalizedQuery(uri.getRawQuery());
        var authority = port < 0 ? host : host + ":" + port;
        var base = scheme + "://" + authority + path;
        return URI.create(query == null ? base : base + "?" + query);
    }

    public String urlHash(URI uri) {
        return sha256(normalizeUrl(uri).toASCIIString().getBytes(StandardCharsets.UTF_8));
    }

    public String contentFingerprint(String content) {
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("content must not be blank");
        }
        var normalized =
                Normalizer.normalize(content, Normalizer.Form.NFC).strip().replaceAll("\\s+", " ");
        return sha256(normalized.getBytes(StandardCharsets.UTF_8));
    }

    public String payloadFingerprint(byte[] payload) {
        if (payload == null || payload.length == 0) {
            throw new IllegalArgumentException("payload must not be empty");
        }
        return sha256(payload);
    }

    private void requireHttpUri(URI uri) {
        if (uri == null || uri.getScheme() == null || uri.getHost() == null) {
            throw new IllegalArgumentException("Article URL must be an absolute HTTP URL");
        }
        var scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException("Article URL must use HTTP or HTTPS");
        }
    }

    private int normalizedPort(String scheme, int port) {
        if (("http".equals(scheme) && port == 80) || ("https".equals(scheme) && port == 443)) {
            return -1;
        }
        return port;
    }

    private String normalizedHost(String host) {
        var unwrapped = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
        if (unwrapped.contains(":")) {
            return "[" + unwrapped.toLowerCase(Locale.ROOT) + "]";
        }
        return IDN.toASCII(unwrapped).toLowerCase(Locale.ROOT);
    }

    private String normalizedPath(URI uri) {
        var path = uri.normalize().getRawPath();
        if (path == null || path.isBlank()) {
            return "/";
        }
        if (path.length() > 1 && path.endsWith("/")) {
            return path.substring(0, path.length() - 1);
        }
        return path;
    }

    private String normalizedQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return null;
        }
        var parameters = Arrays.stream(rawQuery.split("&"))
                .filter(parameter -> !parameter.isBlank())
                .filter(parameter -> !isTrackingParameter(parameter))
                .sorted()
                .toList();
        return parameters.isEmpty() ? null : String.join("&", parameters);
    }

    private boolean isTrackingParameter(String parameter) {
        int separator = parameter.indexOf('=');
        var rawName = separator < 0 ? parameter : parameter.substring(0, separator);
        String name;
        try {
            name = URLDecoder.decode(rawName, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException exception) {
            name = rawName;
        }
        var normalizedName = name.toLowerCase(Locale.ROOT);
        return normalizedName.startsWith("utm_") || TRACKING_PARAMETERS.contains(normalizedName);
    }

    private String sha256(byte[] value) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
