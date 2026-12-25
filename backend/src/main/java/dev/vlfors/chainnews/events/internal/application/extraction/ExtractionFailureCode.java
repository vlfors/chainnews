package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Bounded extraction failure code. The persisted value is one of {@link #CODES};
 * exception text, prompts and provider bodies are never copied into it.
 */
public final class ExtractionFailureCode {

    public static final List<String> CODES = List.of(
            "PROVIDER_TIMEOUT",
            "TLS_FAILURE",
            "NETWORK_UNREACHABLE",
            "HTTP_4XX",
            "INVALID_RESPONSE",
            "PERSISTENCE_FAILED",
            "PROVIDER_FAILED");

    private static final Pattern HTTP_4XX =
            Pattern.compile("\\bhttp\\s*4\\d\\d\\b|\\bstatus(?:\\s+code)?\\s*[:=]?\\s*4\\d\\d\\b");

    private ExtractionFailureCode() {}

    public static String classify(Throwable failure) {
        if (failure == null) return "PROVIDER_FAILED";
        var queue = new ArrayDeque<Throwable>();
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        queue.add(failure);
        var persistence = false;
        var invalidResponse = false;
        var network = false;
        var tls = false;
        var http4xx = false;
        var timeout = false;
        while (!queue.isEmpty()) {
            var item = queue.removeFirst();
            if (item == null || !seen.add(item)) continue;
            var typeName = hierarchy(item.getClass());
            var message = item.getMessage() == null ? "" : item.getMessage().toLowerCase(Locale.ROOT);
            var value = typeName + " " + message;
            persistence |= typeName.contains("dataaccessexception")
                    || typeName.contains("dataintegrityviolation")
                    || typeName.contains("sqlexception");
            invalidResponse |= typeName.contains("eventextractionresponseexception")
                    || value.contains("invaliddata")
                    || value.contains("error reading response")
                    || value.contains("stream was reset");
            network |= value.contains("network is unreachable")
                    || value.contains("no route to host")
                    || value.contains("unknownhost")
                    || value.contains("connectexception");
            tls |= value.contains("ssl") || value.contains("tls") || value.contains("handshake");
            http4xx |= HTTP_4XX.matcher(value).find();
            timeout |= value.contains("timeout")
                    || value.contains("timed out")
                    || value.contains("interruptedioexception")
                    || value.contains("sockettimeoutexception");
            if (item.getCause() != null) queue.addLast(item.getCause());
            for (var suppressed : item.getSuppressed()) queue.addLast(suppressed);
        }
        if (persistence) return "PERSISTENCE_FAILED";
        if (invalidResponse) return "INVALID_RESPONSE";
        if (network) return "NETWORK_UNREACHABLE";
        if (tls) return "TLS_FAILURE";
        if (http4xx) return "HTTP_4XX";
        if (timeout) return "PROVIDER_TIMEOUT";
        return "PROVIDER_FAILED";
    }

    private static String hierarchy(Class<?> type) {
        var names = new StringBuilder();
        for (var current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            if (!names.isEmpty()) names.append(' ');
            names.append(current.getName().toLowerCase(Locale.ROOT));
        }
        return names.toString();
    }

    public static String require(String code) {
        if (code == null || !CODES.contains(code)) {
            throw new IllegalArgumentException("extraction failure code is not bounded");
        }
        return code;
    }

    public static int attempts(int value) {
        if (value < 1 || value > 1_000) {
            throw new IllegalArgumentException("extraction attempt count is out of range");
        }
        return value;
    }
}
