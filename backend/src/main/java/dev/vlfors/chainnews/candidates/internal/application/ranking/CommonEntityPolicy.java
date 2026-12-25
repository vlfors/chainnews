package dev.vlfors.chainnews.candidates.internal.application.ranking;

import dev.vlfors.chainnews.candidates.internal.domain.CandidateEntityRole;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventType;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts.EntityFact;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;

/**
 * Portable candidate-entity-policy-v3 artifact; UUID never participates. v2 adds the same-asset rule: two
 * MARKET_MOVEMENT events whose asset sets are identical and share nothing else are consecutive moves of one
 * market, not a causal candidate. v3 adds the probable-duplicate rule: same type, the same non-empty set of
 * confirmed entities in the same roles and at most {@link #DUPLICATE_WINDOW} apart are most likely one event split by resolution
 * (a restatement), so analysing the pair would be paid for nothing. v4 (REL-31) lets entities of one anchor group
 * (issuer ↔ security, fund ↔ underlying asset) anchor a pair with the common-entity weight. v5 (REL-37) defines which
 * provisional entities may anchor search when that is enabled: recognised role, name not on the generic stoplist.
 * v6 excludes referential pronouns even if historical entity resolution persisted one as a provisional entity.
 */
public final class CommonEntityPolicy {
    public static final String VERSION = "candidate-entity-policy-v6";
    static final String PROVISIONAL_ANCHOR_RULE = "PROVISIONAL_ANCHOR_UNLESS_GENERIC";
    /**
     * Words that are never entities (REL-37 stoplist; seed from the REL-34 trace). Candidates only see entity policy
     * keys, so the stoplist is kept as the keys of these names for every entity type.
     */
    static final List<String> GENERIC_NAMES = List.of(
            "company",
            "the company",
            "companies",
            "firm",
            "the firm",
            "investors",
            "traders",
            "analysts",
            "market",
            "the market",
            "markets",
            "shares",
            "the shares",
            "stock",
            "the stock",
            "stocks",
            "exchange",
            "the exchange",
            "government",
            "regulators",
            "officials",
            "users",
            "customers",
            "he",
            "she",
            "him",
            "her",
            "it",
            "they",
            "them",
            "his",
            "hers",
            "its",
            "their",
            "theirs",
            "himself",
            "herself",
            "itself",
            "themselves",
            "people",
            "the platform",
            "platform",
            "the fund");

    private static final List<String> ENTITY_TYPES = List.of(
            "ORGANIZATION", "PERSON", "PRODUCT", "SERVICE", "FACILITY", "ASSET", "VEHICLE", "LOCATION", "OTHER");
    private static final Set<PolicyKey> GENERIC_KEYS = genericKeys();
    static final String ANCHOR_GROUP_RULE = "ANCHOR_GROUP_BRIDGE_COMMON_WEIGHT";
    static final String SAME_ASSET_RULE = "MARKET_MOVEMENT_SAME_ASSET_SET";
    static final String DUPLICATE_RULE = "SAME_TYPE_SAME_CONFIRMED_ENTITY_ROLES";
    public static final Duration DUPLICATE_WINDOW = Duration.ofDays(7);
    private final Map<PolicyKey, Classification> overrides;

    public CommonEntityPolicy() {
        this(mvpOverrides());
    }

    public CommonEntityPolicy(Map<PolicyKey, Classification> overrides) {
        this.overrides = Map.copyOf(overrides);
    }

    public Classification classify(EntityFact fact) {
        var location = fact.recognizedRole().orElse(null) == CandidateEntityRole.LOCATION;
        return overrides.getOrDefault(
                new PolicyKey(fact.keyVersion(), fact.policyKey()),
                location ? Classification.COMMON : Classification.REGULAR);
    }

    /**
     * True when both events are MARKET_MOVEMENT, every shared entity is the ASSET in both, and each event's asset
     * set equals the shared set (e.g. "BTC rose" then "BTC fell"). A source pricing another asset too stays a
     * candidate, which keeps the reference chain "chip prices -> PC prices".
     *
     * @param source confirmed entity facts of the source by entity id
     * @param target confirmed entity facts of the target by entity id
     */
    public boolean sameAssetOnly(
            CandidateEventType sourceType,
            CandidateEventType targetType,
            Map<UUID, List<EntityFact>> source,
            Map<UUID, List<EntityFact>> target) {
        if (sourceType != CandidateEventType.MARKET_MOVEMENT || targetType != CandidateEventType.MARKET_MOVEMENT) {
            return false;
        }
        var shared = new HashSet<>(source.keySet());
        shared.retainAll(target.keySet());
        if (shared.isEmpty()) return false;
        for (var id : shared) {
            if (!assetOnly(source.get(id)) || !assetOnly(target.get(id))) return false;
        }
        return assets(source).equals(shared) && assets(target).equals(shared);
    }

    /**
     * Entity part of the probable-duplicate rule: same event type and identical non-empty sets of confirmed
     * (entity, role) pairs. A shared entity in another role (company vs. asset) is not a duplicate, which keeps the
     * v2 same-asset exception. The caller adds the time condition ({@link #DUPLICATE_WINDOW}).
     */
    public boolean sameTypeSameEntityRoles(
            CandidateEventType sourceType,
            CandidateEventType targetType,
            Map<UUID, List<EntityFact>> source,
            Map<UUID, List<EntityFact>> target) {
        if (sourceType != targetType) return false;
        var sourceRoles = entityRoles(source);
        return !sourceRoles.isEmpty() && sourceRoles.equals(entityRoles(target));
    }

    private static Set<String> entityRoles(Map<UUID, List<EntityFact>> facts) {
        var result = new HashSet<String>();
        facts.forEach((id, list) -> list.forEach(fact ->
                result.add(id + ":" + fact.recognizedRole().map(Enum::name).orElse("-"))));
        return result;
    }

    /**
     * A provisional entity may anchor candidate search (REL-37, behind a flag) when its role is recognised and its
     * name is not a generic word. Confirmed entities are not affected by this rule.
     */
    public boolean anchorableProvisional(EntityFact fact) {
        return fact.provisional()
                && fact.recognized()
                && !GENERIC_KEYS.contains(new PolicyKey(fact.keyVersion(), fact.policyKey()));
    }

    private static Set<PolicyKey> genericKeys() {
        var result = new HashSet<PolicyKey>();
        for (var type : ENTITY_TYPES) {
            for (var name : GENERIC_NAMES) result.add(key(type, name));
        }
        return Set.copyOf(result);
    }

    private static boolean assetOnly(List<EntityFact> facts) {
        return facts.stream().allMatch(fact -> fact.recognizedRole().orElse(null) == CandidateEntityRole.ASSET);
    }

    private static Set<UUID> assets(Map<UUID, List<EntityFact>> facts) {
        var result = new HashSet<UUID>();
        facts.forEach((id, list) -> {
            if (list.stream().anyMatch(fact -> fact.recognizedRole().orElse(null) == CandidateEntityRole.ASSET)) {
                result.add(id);
            }
        });
        return result;
    }

    public String canonicalContent() {
        var result = new StringBuilder(VERSION)
                .append("|rule=")
                .append(SAME_ASSET_RULE)
                .append("|rule=")
                .append(DUPLICATE_RULE)
                .append(':')
                .append(DUPLICATE_WINDOW)
                .append("|rule=")
                .append(ANCHOR_GROUP_RULE)
                .append("|rule=")
                .append(PROVISIONAL_ANCHOR_RULE)
                .append(':')
                .append(String.join(",", GENERIC_NAMES));
        overrides.entrySet().stream()
                .sorted((a, b) -> a.getKey().toString().compareTo(b.getKey().toString()))
                .forEach(
                        it -> result.append('|').append(it.getKey()).append('=').append(it.getValue()));
        return result.toString();
    }

    /** Portable MVP fixture. Keys use the public entity-key-v1 formula, never runtime UUIDs. */
    private static Map<PolicyKey, Classification> mvpOverrides() {
        return Map.of(
                key("LOCATION", "usa"), Classification.COMMON,
                key("LOCATION", "united states"), Classification.COMMON,
                key("ORGANIZATION", "fed"), Classification.COMMON,
                key("ORGANIZATION", "federal reserve"), Classification.COMMON);
    }

    private static PolicyKey key(String entityType, String normalizedName) {
        try {
            var value = entityType + "\0" + normalizedName;
            var digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return new PolicyKey(1, HexFormat.of().formatHex(digest));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public enum Classification {
        REGULAR,
        COMMON
    }

    public record PolicyKey(int keyVersion, String policyKey) {}
}
