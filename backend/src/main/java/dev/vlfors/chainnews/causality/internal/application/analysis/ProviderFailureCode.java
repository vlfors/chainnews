package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Locale;

/** Bounded, non-sensitive provider transport code persisted instead of exception text or response bodies. */
public final class ProviderFailureCode {
    private ProviderFailureCode() {}

    public static String classify(Throwable failure) {
        if (failure == null) return "PROVIDER_FAILED";
        var queue = new ArrayDeque<Throwable>();
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        queue.add(failure);
        var rateLimit = false;
        var network = false;
        var tls = false;
        var timeout = false;
        var invalidResponse = false;
        var io = false;
        while (!queue.isEmpty()) {
            var item = queue.removeFirst();
            if (item == null || !seen.add(item)) continue;
            var type = item.getClass().getName().toLowerCase(Locale.ROOT);
            var message = item.getMessage() == null ? "" : item.getMessage().toLowerCase(Locale.ROOT);
            var value = type + " " + message;
            rateLimit |= value.contains("rate limit") || value.contains("http 429") || value.contains("status 429");
            network |= value.contains("network is unreachable")
                    || value.contains("no route to host")
                    || value.contains("unknownhost")
                    || value.contains("connectexception");
            tls |= value.contains("ssl") || value.contains("tls") || value.contains("handshake");
            timeout |= value.contains("timeout")
                    || value.contains("timed out")
                    || value.contains("interruptedioexception");
            invalidResponse |= value.contains("invaliddata")
                    || value.contains("error reading response")
                    || value.contains("stream was reset");
            io |= value.contains("ioexception") || value.contains("socketexception");
            if (item.getCause() != null) queue.addLast(item.getCause());
            for (var suppressed : item.getSuppressed()) queue.addLast(suppressed);
        }
        if (rateLimit) return "PROVIDER_RATE_LIMIT";
        if (network) return "PROVIDER_NETWORK_UNREACHABLE";
        if (tls) return "PROVIDER_TLS_FAILURE";
        if (timeout) return "PROVIDER_TIMEOUT";
        if (invalidResponse) return "PROVIDER_INVALID_RESPONSE";
        if (io) return "PROVIDER_IO_FAILURE";
        return "PROVIDER_FAILED";
    }
}
