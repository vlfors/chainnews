package dev.vlfors.chainnews.events.internal.application.entity;

import dev.vlfors.chainnews.events.internal.application.embedding.EventMentionNotFoundException;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgument;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.port.EntityResolutionStore;
import dev.vlfors.chainnews.events.internal.application.port.PersistedEventMentionReader;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.ConfirmedIdentityFacts;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/** Deterministic canonical-name/alias cascade for one persisted mention. */
public final class ResolveMentionEntities {

    private final PersistedEventMentionReader mentionReader;
    private final EntityResolutionStore store;
    private final EntityNameNormalizer normalizer;
    private final EntityNameSimilarity similarity;
    private final EntityRoleTypePolicy roleTypePolicy;
    private final String algorithmVersion;
    private final double fuzzyThreshold;
    private final int candidateLimit;
    private final int catalogScanLimit;

    public ResolveMentionEntities(
            PersistedEventMentionReader mentionReader,
            EntityResolutionStore store,
            EntityNameNormalizer normalizer,
            EntityNameSimilarity similarity,
            EntityRoleTypePolicy roleTypePolicy,
            String algorithmVersion,
            double fuzzyThreshold,
            int candidateLimit,
            int catalogScanLimit) {
        this.mentionReader = Objects.requireNonNull(mentionReader);
        this.store = Objects.requireNonNull(store);
        this.normalizer = Objects.requireNonNull(normalizer);
        this.similarity = Objects.requireNonNull(similarity);
        this.roleTypePolicy = Objects.requireNonNull(roleTypePolicy);
        this.algorithmVersion = requireText(algorithmVersion);
        if (!Double.isFinite(fuzzyThreshold) || fuzzyThreshold <= 0.0 || fuzzyThreshold >= 1.0) {
            throw new IllegalArgumentException("fuzzyThreshold must be between 0 and 1");
        }
        if (candidateLimit < 1 || catalogScanLimit < candidateLimit) {
            throw new IllegalArgumentException("catalogScanLimit must be >= candidateLimit >= 1");
        }
        this.fuzzyThreshold = fuzzyThreshold;
        this.candidateLimit = candidateLimit;
        this.catalogScanLimit = catalogScanLimit;
    }

    public ConfirmedIdentityFacts execute(UUID mentionId) {
        return resolve(mentionId).confirmedIdentityFacts();
    }

    public MentionEntityResolutionBatch resolve(UUID mentionId) {
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        var existing = store.findCompleted(mentionId, algorithmVersion);
        if (existing.isPresent()) {
            return existing.orElseThrow();
        }
        var mention = mentionReader
                .findById(mentionId)
                .orElseThrow(() -> new EventMentionNotFoundException(mentionId))
                .mention();
        var variants = store.findConfirmedNameVariants(catalogScanLimit);
        var resolutions = new ArrayList<MentionEntityResolution>();
        for (int index = 0; index < mention.arguments().size(); index++) {
            resolutions.add(resolve(index, mention.arguments().get(index), variants));
        }
        var batch = new MentionEntityResolutionBatch(UUID.randomUUID(), mentionId, algorithmVersion, resolutions);
        store.save(batch);
        return batch;
    }

    /** «Ethereum (CRYPTO: ETH)», «Zcash (ZEC-USD)», «Samsung Electronics (SSNLF) shares». */
    private static final Pattern PARENTHETICAL = Pattern.compile("\\(([^()]{1,40})\\)");

    /**
     * REL-44: a name with a parenthetical ticker resolves by its name without the parenthetical, or, when the
     * parenthetical ends the value, by the symbol inside it; otherwise it continues as the stripped name, so
     * the same company with and without its ticker is one entity.
     */
    private MentionEntityResolution resolve(
            int argumentIndex, EventArgument argument, List<EntityNameVariant> variants) {
        var matcher = PARENTHETICAL.matcher(argument.value());
        if (!matcher.find() || hasExactMatch(argument.role(), argument.value())) {
            return resolveName(argumentIndex, argument, argument.value(), variants);
        }
        var before = argument.value().substring(0, matcher.start()).strip();
        var after = argument.value().substring(matcher.end()).strip();
        var stripped = (before + " " + after).strip().replaceAll("\\s+", " ");
        if (stripped.isEmpty() || !stripped.matches(".*[\\p{L}\\p{N}].*")) {
            return resolveName(argumentIndex, argument, argument.value(), variants);
        }
        // The argument (source name, evidence) stays verbatim; only the lookup uses the stripped name or symbol.
        if (!hasExactMatch(argument.role(), stripped) && after.isEmpty()) {
            var symbol = symbol(matcher.group(1));
            if (symbol != null && hasExactMatch(argument.role(), symbol)) {
                return resolveName(argumentIndex, argument, symbol, variants);
            }
        }
        return resolveName(argumentIndex, argument, stripped, variants);
    }

    /** «CRYPTO: ETH» → ETH, «ZEC-USD» → ZEC, «NASDAQ:NVDA» → NVDA; null when it is not a symbol. */
    private static String symbol(String parenthetical) {
        var value = parenthetical.contains(":")
                ? parenthetical.substring(parenthetical.lastIndexOf(':') + 1)
                : parenthetical;
        value = value.strip().replaceAll("[-/](USD|USDT|USDC|EUR)$", "");
        return value.matches("[A-Z][A-Z0-9.]{0,9}") ? value : null;
    }

    private boolean hasExactMatch(EventArgumentRole role, String value) {
        var normalized = normalizer.normalize(value);
        return store.findExactNameVariants(normalized).stream()
                        .anyMatch(variant -> roleTypePolicy.supports(role, variant.entityType()))
                || !identifierCandidates(role, value).isEmpty();
    }

    private MentionEntityResolution resolveName(
            int argumentIndex, EventArgument argument, String lookupValue, List<EntityNameVariant> variants) {
        var normalizedName = normalizer.normalize(lookupValue);
        var compatible = variants.stream()
                .filter(variant -> roleTypePolicy.supports(argument.role(), variant.entityType()))
                .toList();
        var exact = bestByEntity(store.findExactNameVariants(normalizedName).stream()
                .filter(variant -> roleTypePolicy.supports(argument.role(), variant.entityType()))
                .map(variant -> candidate(variant, 1.0, true))
                .toList());
        if (exact.size() == 1) {
            var selected = exact.getFirst();
            var reason = selected.matchKind() == EntityNameMatchKind.CANONICAL_NAME
                    ? EntityResolutionReason.EXACT_CANONICAL_NAME
                    : EntityResolutionReason.EXACT_CONFIRMED_ALIAS;
            return result(
                    argumentIndex,
                    argument,
                    normalizedName,
                    EntityResolutionStatus.RESOLVED,
                    selected.entityId(),
                    1.0,
                    List.of(reason),
                    exact);
        }
        if (exact.size() > 1) {
            var preferred = roleTypePolicy.preferredTypesOnExactTie(argument.role());
            var actors = exact.stream()
                    .filter(candidate -> preferred.contains(candidate.entityType()))
                    .toList();
            if (actors.size() == 1) {
                return result(
                        argumentIndex,
                        argument,
                        normalizedName,
                        EntityResolutionStatus.RESOLVED,
                        actors.getFirst().entityId(),
                        1.0,
                        List.of(EntityResolutionReason.EXACT_NAME_ROLE_PREFERENCE),
                        exact);
            }
            return result(
                    argumentIndex,
                    argument,
                    normalizedName,
                    EntityResolutionStatus.AMBIGUOUS,
                    null,
                    1.0,
                    List.of(EntityResolutionReason.MULTIPLE_EXACT_MATCHES),
                    exact);
        }

        var identified = identifierCandidates(argument.role(), lookupValue);
        if (identified.size() == 1) {
            return result(
                    argumentIndex,
                    argument,
                    normalizedName,
                    EntityResolutionStatus.RESOLVED,
                    identified.getFirst().entityId(),
                    1.0,
                    List.of(EntityResolutionReason.EXACT_IDENTIFIER),
                    identified);
        }
        if (identified.size() > 1) {
            return result(
                    argumentIndex,
                    argument,
                    normalizedName,
                    EntityResolutionStatus.AMBIGUOUS,
                    null,
                    1.0,
                    List.of(EntityResolutionReason.MULTIPLE_EXACT_MATCHES),
                    identified);
        }

        var fuzzy = bestByEntity(compatible.stream()
                        .map(variant ->
                                new ScoredVariant(variant, similarity.score(normalizedName, variant.normalizedName())))
                        .filter(scored -> scored.score() >= fuzzyThreshold)
                        .map(scored -> candidate(scored.variant(), scored.score(), false))
                        .toList())
                .stream()
                .limit(candidateLimit)
                .toList();
        if (!fuzzy.isEmpty()) {
            return result(
                    argumentIndex,
                    argument,
                    normalizedName,
                    EntityResolutionStatus.AMBIGUOUS,
                    null,
                    fuzzy.getFirst().confidence(),
                    List.of(EntityResolutionReason.FUZZY_MATCH_REQUIRES_REVIEW),
                    fuzzy);
        }

        // REL-51: a descriptive phrase is not an actor. In a pure actor role it gets no entity; a SUBJECT is often
        // a thing (a rule, a tariff), so it keeps an OTHER entity and the event keeps its required participant.
        var describes = roleTypePolicy.actorRole(argument.role()) && genericDescriptions.describesActor(lookupValue);
        var subject = argument.role() == EventArgumentRole.SUBJECT;
        if (genericDescriptions.generic(lookupValue) || describes && !subject) {
            return result(
                    argumentIndex,
                    argument,
                    normalizedName,
                    EntityResolutionStatus.AMBIGUOUS,
                    null,
                    0.0,
                    List.of(EntityResolutionReason.GENERIC_DESCRIPTION),
                    List.of());
        }
        var provisionalType = describes && subject
                ? CanonicalEntityType.OTHER
                : roleTypePolicy.provisionalType(argument.role(), lookupValue);
        // REL-44: the same name already provisional under another actor type is the same participant.
        if (roleTypePolicy.actorRole(argument.role())
                && store.findProvisionalByNames(provisionalType, List.of(normalizedName))
                        .isEmpty()) {
            for (var other :
                    List.of(CanonicalEntityType.ORGANIZATION, CanonicalEntityType.PERSON, CanonicalEntityType.OTHER)) {
                if (other == provisionalType) continue;
                var existing = store.findProvisionalByNames(other, List.of(normalizedName));
                if (existing.isPresent()) {
                    return result(
                            argumentIndex,
                            argument,
                            normalizedName,
                            EntityResolutionStatus.PROVISIONAL,
                            existing.get(),
                            0.0,
                            List.of(EntityResolutionReason.NO_CANDIDATES_PROVISIONAL),
                            List.of());
                }
            }
        }
        var nameVariants = provisionalVariants.variants(provisionalType, normalizedName);
        var variant = nameVariants.isEmpty()
                ? Optional.<UUID>empty()
                : store.findProvisionalByNames(provisionalType, nameVariants);
        // The same name already provisional is plain reuse (getOrCreateProvisional below), not a variant.
        if (variant.isPresent()
                && !variant.equals(store.findProvisionalByNames(provisionalType, List.of(normalizedName)))) {
            return result(
                    argumentIndex,
                    argument,
                    normalizedName,
                    EntityResolutionStatus.PROVISIONAL,
                    variant.get(),
                    0.0,
                    List.of(EntityResolutionReason.PROVISIONAL_NAME_VARIANT),
                    List.of());
        }
        var provisionalId =
                store.getOrCreateProvisional(UUID.randomUUID(), provisionalType, lookupValue.strip(), normalizedName);
        return result(
                argumentIndex,
                argument,
                normalizedName,
                EntityResolutionStatus.PROVISIONAL,
                provisionalId,
                0.0,
                List.of(EntityResolutionReason.NO_CANDIDATES_PROVISIONAL),
                List.of());
    }

    private static List<EntityResolutionCandidate> bestByEntity(List<EntityResolutionCandidate> candidates) {
        var best = new LinkedHashMap<UUID, EntityResolutionCandidate>();
        candidates.stream()
                .sorted(candidateOrder())
                .forEach(candidate -> best.putIfAbsent(candidate.entityId(), candidate));
        return best.values().stream().sorted(candidateOrder()).toList();
    }

    private static Comparator<EntityResolutionCandidate> candidateOrder() {
        return Comparator.comparingDouble(EntityResolutionCandidate::confidence)
                .reversed()
                .thenComparing(candidate -> candidate.matchKind() == EntityNameMatchKind.CANONICAL_NAME ? 0 : 1)
                .thenComparing(EntityResolutionCandidate::entityId);
    }

    private final ProvisionalNameVariants provisionalVariants = new ProvisionalNameVariants();
    private final GenericDescriptionPolicy genericDescriptions = new GenericDescriptionPolicy();

    /** {@code NVDA} or {@code NASDAQ:NVDA} / {@code (NASDAQ: NVDA)}: upper-case only, so ordinary words never match. */
    private static final Pattern TICKER =
            Pattern.compile("^\\(?(?:([A-Z][A-Z]{1,9})\\s*:\\s*)?([A-Z][A-Z0-9.]{0,5})\\)?$");

    /** Exact identifier matches (REL-38): one entity resolves, several (a shared ticker) stay ambiguous. */
    private List<EntityResolutionCandidate> identifierCandidates(EventArgumentRole role, String value) {
        var matcher = TICKER.matcher(value.strip());
        if (!matcher.matches()) {
            return List.of();
        }
        return bestByEntity(store.findIdentifierVariants("TICKER", matcher.group(1), matcher.group(2)).stream()
                .filter(variant -> roleTypePolicy.supports(role, variant.entityType()))
                .map(variant -> candidate(variant, 1.0, true))
                .toList());
    }

    private static EntityResolutionCandidate candidate(EntityNameVariant variant, double confidence, boolean exact) {
        var reason = variant.matchKind() == EntityNameMatchKind.IDENTIFIER
                ? EntityResolutionReason.EXACT_IDENTIFIER
                : exact
                        ? variant.matchKind() == EntityNameMatchKind.CANONICAL_NAME
                                ? EntityResolutionReason.EXACT_CANONICAL_NAME
                                : EntityResolutionReason.EXACT_CONFIRMED_ALIAS
                        : variant.matchKind() == EntityNameMatchKind.CANONICAL_NAME
                                ? EntityResolutionReason.FUZZY_CANONICAL_NAME
                                : EntityResolutionReason.FUZZY_CONFIRMED_ALIAS;
        return new EntityResolutionCandidate(
                variant.entityId(),
                variant.entityType(),
                variant.canonicalName(),
                confidence,
                variant.matchKind(),
                List.of(reason));
    }

    private static MentionEntityResolution result(
            int argumentIndex,
            EventArgument argument,
            String normalizedName,
            EntityResolutionStatus status,
            UUID selectedEntityId,
            double confidence,
            List<EntityResolutionReason> reasons,
            List<EntityResolutionCandidate> candidates) {
        return new MentionEntityResolution(
                argumentIndex,
                argument.role(),
                argument.value(),
                normalizedName,
                status,
                Optional.ofNullable(selectedEntityId),
                confidence,
                reasons,
                candidates,
                argument.evidence());
    }

    private static String requireText(String value) {
        Objects.requireNonNull(value, "algorithmVersion must not be null");
        var stripped = value.strip();
        if (stripped.isEmpty()) {
            throw new IllegalArgumentException("algorithmVersion must not be blank");
        }
        return stripped;
    }

    private record ScoredVariant(EntityNameVariant variant, double score) {}
}
