package dev.vlfors.chainnews.candidates.internal.application.ranking;

import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventType;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Directed, default-deny candidate-type-compatibility policy (v2: ontology v3 types; v3: PRODUCTION_CHANGE, REL-64). */
public final class CandidateTypePolicy {
    public static final String VERSION = "candidate-type-compatibility-v3";
    private static final String DEFAULT_DENY = "default deny: no directed family rule or type override";
    /** Adjacent links of the reference chain that every policy version must allow. */
    static final List<TypePair> REFERENCE_PAIRS = List.of(
            new TypePair(CandidateEventType.NATURAL_DISASTER, CandidateEventType.INFRASTRUCTURE_FAILURE),
            new TypePair(CandidateEventType.INFRASTRUCTURE_FAILURE, CandidateEventType.MARKET_MOVEMENT),
            new TypePair(CandidateEventType.MARKET_MOVEMENT, CandidateEventType.MARKET_MOVEMENT));

    private final Map<CandidateEventType, EventFamily> families;
    private final Map<FamilyPair, Double> familyScores;
    private final Map<FamilyPair, String> familyRationales;
    private final Map<TypePair, Double> overrides;
    private final Map<TypePair, String> overrideRationales;

    public CandidateTypePolicy() {
        this.families = defaultFamilies();
        this.familyScores = Map.of(
                new FamilyPair(EventFamily.EMERGENCY, EventFamily.EMERGENCY), 0.90,
                new FamilyPair(EventFamily.EMERGENCY, EventFamily.FINANCE), 0.75,
                new FamilyPair(EventFamily.TECHNOLOGY, EventFamily.FINANCE), 0.80,
                new FamilyPair(EventFamily.REGULATION, EventFamily.FINANCE), 0.85,
                new FamilyPair(EventFamily.ORGANIZATION, EventFamily.FINANCE), 0.80,
                new FamilyPair(EventFamily.FINANCE, EventFamily.FINANCE), 0.70);
        this.familyRationales = Map.of(
                new FamilyPair(EventFamily.EMERGENCY, EventFamily.EMERGENCY),
                "a physical disruption can cause another disruption in the same place",
                new FamilyPair(EventFamily.EMERGENCY, EventFamily.FINANCE),
                "a disruption can move the price of exposed assets",
                new FamilyPair(EventFamily.TECHNOLOGY, EventFamily.FINANCE),
                "a technology failure or release can move related markets",
                new FamilyPair(EventFamily.REGULATION, EventFamily.FINANCE),
                "a regulatory action can reprice the assets it governs",
                new FamilyPair(EventFamily.ORGANIZATION, EventFamily.FINANCE),
                "an organizational change can move the finances of its participants",
                new FamilyPair(EventFamily.FINANCE, EventFamily.FINANCE),
                "a market move can propagate to a dependent market");
        this.overrides = Map.of(
                new TypePair(CandidateEventType.NATURAL_DISASTER, CandidateEventType.INFRASTRUCTURE_FAILURE), 1.0,
                new TypePair(CandidateEventType.INFRASTRUCTURE_FAILURE, CandidateEventType.MARKET_MOVEMENT), 0.95,
                new TypePair(CandidateEventType.MARKET_MOVEMENT, CandidateEventType.MARKET_MOVEMENT), 0.85,
                new TypePair(CandidateEventType.PRODUCTION_CHANGE, CandidateEventType.MARKET_MOVEMENT), 0.95);
        this.overrideRationales = Map.of(
                new TypePair(CandidateEventType.NATURAL_DISASTER, CandidateEventType.INFRASTRUCTURE_FAILURE),
                "a disaster can disable facilities that share its location",
                new TypePair(CandidateEventType.INFRASTRUCTURE_FAILURE, CandidateEventType.MARKET_MOVEMENT),
                "a facility outage can move the price of what it supplies",
                new TypePair(CandidateEventType.MARKET_MOVEMENT, CandidateEventType.MARKET_MOVEMENT),
                "a price move can propagate to a dependent asset",
                new TypePair(CandidateEventType.PRODUCTION_CHANGE, CandidateEventType.MARKET_MOVEMENT),
                "a supply decision moves the price of the commodity and its benchmarks");
        if (families.size() != CandidateEventType.values().length) {
            throw new IllegalStateException("every CandidateEventType must have a family");
        }
        if (!familyRationales.keySet().equals(familyScores.keySet())
                || !overrideRationales.keySet().equals(overrides.keySet())) {
            throw new IllegalStateException("every allow rule must have a rationale");
        }
        for (var pair : REFERENCE_PAIRS) {
            if (score(pair.source(), pair.target()) <= 0) {
                throw new IllegalStateException("type policy must allow reference pair " + pair);
            }
        }
    }

    public EventFamily family(CandidateEventType type) {
        Objects.requireNonNull(type);
        var family = families.get(type);
        if (family == null) throw new IllegalArgumentException("unknown event type: " + type);
        return family;
    }

    public Decision decision(CandidateEventType source, CandidateEventType target) {
        Objects.requireNonNull(source);
        Objects.requireNonNull(target);
        var pair = new TypePair(source, target);
        if (overrides.containsKey(pair)) {
            return new Decision(overrides.get(pair), overrideRationales.get(pair));
        }
        var familyPair = new FamilyPair(family(source), family(target));
        if (familyScores.containsKey(familyPair)) {
            return new Decision(familyScores.get(familyPair), familyRationales.get(familyPair));
        }
        return new Decision(0.0, DEFAULT_DENY);
    }

    public double score(CandidateEventType source, CandidateEventType target) {
        return decision(source, target).score();
    }

    /** Score-only serialization. Rationale is documentation and must not change the digest. */
    public String canonicalContent() {
        var result = new StringBuilder(VERSION);
        families.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(
                        it -> result.append('|').append(it.getKey()).append('=').append(it.getValue()));
        familyScores.entrySet().stream()
                .sorted((a, b) -> a.getKey().toString().compareTo(b.getKey().toString()))
                .forEach(
                        it -> result.append('|').append(it.getKey()).append('=').append(it.getValue()));
        overrides.entrySet().stream()
                .sorted((a, b) -> a.getKey().toString().compareTo(b.getKey().toString()))
                .forEach(
                        it -> result.append('|').append(it.getKey()).append('=').append(it.getValue()));
        return result.toString();
    }

    private static Map<CandidateEventType, EventFamily> defaultFamilies() {
        var result = new EnumMap<CandidateEventType, EventFamily>(CandidateEventType.class);
        put(
                result,
                EventFamily.FINANCE,
                CandidateEventType.FINANCIAL_RESULTS,
                CandidateEventType.SECURITIES_OFFERING,
                CandidateEventType.CAPITAL_DISTRIBUTION,
                CandidateEventType.CREDIT_RATING_CHANGE,
                CandidateEventType.MARKET_MOVEMENT,
                CandidateEventType.BANKRUPTCY,
                CandidateEventType.FUNDING,
                CandidateEventType.ANALYST_ACTION,
                CandidateEventType.FUND_FLOW,
                CandidateEventType.PRODUCTION_CHANGE);
        put(
                result,
                EventFamily.ORGANIZATION,
                CandidateEventType.ACQUISITION,
                CandidateEventType.MERGER,
                CandidateEventType.PARTNERSHIP,
                CandidateEventType.CONTRACT_AWARD,
                CandidateEventType.LEADERSHIP_CHANGE,
                CandidateEventType.WORKFORCE_RESTRUCTURING,
                CandidateEventType.FACILITY_OPENING,
                CandidateEventType.FACILITY_EXPANSION,
                CandidateEventType.FACILITY_CLOSURE,
                CandidateEventType.PUBLIC_STATEMENT);
        put(
                result,
                EventFamily.TECHNOLOGY,
                CandidateEventType.TECHNOLOGY_RELEASE,
                CandidateEventType.TECHNOLOGY_UPDATE,
                CandidateEventType.TECHNOLOGY_DEPRECATION,
                CandidateEventType.TECHNOLOGY_ADOPTION,
                CandidateEventType.TECHNOLOGY_INTEGRATION,
                CandidateEventType.RESEARCH_RESULT,
                CandidateEventType.SERVICE_OUTAGE,
                CandidateEventType.CYBER_ATTACK,
                CandidateEventType.DATA_BREACH,
                CandidateEventType.VULNERABILITY_DISCLOSURE,
                CandidateEventType.SECURITY_REMEDIATION);
        put(
                result,
                EventFamily.REGULATION,
                CandidateEventType.LAW_POLICY_CHANGE,
                CandidateEventType.REGULATORY_PROPOSAL,
                CandidateEventType.REGULATORY_DECISION,
                CandidateEventType.REGULATORY_INVESTIGATION,
                CandidateEventType.REGULATORY_ENFORCEMENT,
                CandidateEventType.LEGAL_PROCEEDING,
                CandidateEventType.ELECTION_RESULT);
        put(
                result,
                EventFamily.EMERGENCY,
                CandidateEventType.NATURAL_DISASTER,
                CandidateEventType.EXTREME_WEATHER,
                CandidateEventType.ACCIDENT,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                CandidateEventType.FIRE,
                CandidateEventType.EXPLOSION,
                CandidateEventType.HAZARDOUS_MATERIAL_RELEASE,
                CandidateEventType.EVACUATION,
                CandidateEventType.PUBLIC_HEALTH_EMERGENCY);
        return Map.copyOf(result);
    }

    private static void put(Map<CandidateEventType, EventFamily> map, EventFamily family, CandidateEventType... types) {
        for (var type : types)
            if (map.put(type, family) != null) throw new IllegalStateException("duplicate type family: " + type);
    }

    public enum EventFamily {
        FINANCE,
        ORGANIZATION,
        TECHNOLOGY,
        REGULATION,
        EMERGENCY
    }

    public record Decision(double score, String rationale) {
        public Decision {
            Objects.requireNonNull(rationale, "rationale must not be null");
            if (rationale.isBlank()) throw new IllegalArgumentException("rationale must not be blank");
            if (score < 0 || score > 1) throw new IllegalArgumentException("type score must be within [0,1]");
        }
    }

    record FamilyPair(EventFamily source, EventFamily target) {}

    record TypePair(CandidateEventType source, CandidateEventType target) {}
}
