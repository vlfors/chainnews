package dev.vlfors.chainnews.events.internal.application.embedding;

import dev.vlfors.chainnews.events.internal.application.normalization.NormalizedEventArgument;
import dev.vlfors.chainnews.events.internal.application.normalization.NormalizedEventMention;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * Creates the stable compact text used by the first embedding contract.
 */
public final class EventMentionRepresentationBuilder {

    public static final String VERSION = "event-mention-representation-v4";

    private static final String UNKNOWN = "<unknown>";
    private static final Comparator<NormalizedEventArgument> ARGUMENT_ORDER = Comparator.comparing(
                    (NormalizedEventArgument argument) -> argument.role().name())
            .thenComparing(NormalizedEventArgument::normalizedName)
            .thenComparingInt(NormalizedEventArgument::argumentIndex);

    public EventMentionRepresentation build(NormalizedEventMention mention) {
        Objects.requireNonNull(mention, "mention must not be null");

        var content = new StringBuilder()
                .append("type: ")
                .append(mention.effectiveTypeLabel())
                .append('\n');
        if (mention.eventType() == null) {
            content.append("classification: ")
                    .append(mention.classificationState())
                    .append('\n');
        }
        content.append("description: ")
                .append(mention.description())
                .append('\n')
                .append("modality: ")
                .append(mention.modality().name())
                .append('\n')
                .append("trigger: ")
                .append(mention.trigger().orElse(UNKNOWN))
                .append('\n')
                .append("participants:");

        appendArguments(content, mention.participants());
        content.append("locations:");
        appendArguments(content, mention.locations());

        var time = mention.time();
        content.append("time-kind: ")
                .append(time.sourceKind())
                .append('\n')
                .append("time-granularity: ")
                .append(time.sourceGranularity())
                .append('\n')
                .append("time-start: ")
                .append(time.interval()
                        .map(interval -> interval.startInclusive().toString())
                        .orElse(UNKNOWN))
                .append('\n')
                .append("time-end: ")
                .append(time.interval()
                        .map(interval -> interval.endExclusive().toString())
                        .orElse(UNKNOWN));

        var representation = content.toString();
        return new EventMentionRepresentation(VERSION, sha256(representation), representation);
    }

    private static void appendArguments(StringBuilder content, List<NormalizedEventArgument> arguments) {
        if (arguments.isEmpty()) {
            content.append(' ').append(UNKNOWN).append('\n');
        } else {
            content.append('\n');
            arguments.stream()
                    .sorted(ARGUMENT_ORDER)
                    .forEach(argument -> content.append("- ")
                            .append(argument.role().name())
                            .append(": ")
                            .append(argument.normalizedName())
                            .append("; resolution=")
                            .append(argument.resolutionStatus())
                            .append("; entity=")
                            .append(argument.selectedEntityId()
                                    .map(Object::toString)
                                    .orElse(UNKNOWN))
                            .append('\n'));
        }
    }

    private static String sha256(String value) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
