package dev.vlfors.chainnews.candidates.internal.application.generation;

import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventType;
import dev.vlfors.chainnews.candidates.internal.domain.CausalSignature;
import dev.vlfors.chainnews.candidates.internal.domain.Fingerprint;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateTypePolicy;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * REL-79: versioned mechanism classes. A law can expose a market, and a price move can expose a
 * policy, without those events sharing an entity. A sector anchor raises the specific pair above
 * an unrelated market. The event type name is only the fallback when no mechanism applies.
 */
public final class ImpactOntology {
    public static final String VERSION = "impact-ontology-v3";
    private static final CandidateTypePolicy TYPES = new CandidateTypePolicy();

    private ImpactOntology() {}

    /** Stored on the signature so a new ontology is visible without reading the class list. */
    public static String generatorVersion() {
        return CausalSignature.GENERATOR_VERSION + "+" + VERSION;
    }

    /** Job identity. Unchanged event facts with a new ontology version are generated again. */
    public static String jobFingerprint(String factsFingerprint) {
        return Fingerprint.sha256(factsFingerprint + "|" + VERSION).value();
    }

    public static List<String> classes(CandidateEventFacts facts, CausalSignature.Role role) {
        Objects.requireNonNull(facts, "facts must not be null");
        Objects.requireNonNull(role, "role must not be null");
        var classes = new LinkedHashSet<String>();
        var type = facts.eventType();
        if (type == null) {
            classes.add("open-type:" + normalizedOpenType(facts.rawTypeLabel()));
            addSectorClasses(facts, classes);
            return List.copyOf(classes);
        }
        // Reuse the versioned directed type policy instead of maintaining a second set of
        // pair-specific rules. An impact advertises every target type/family it may affect;
        // an exposure advertises its own type/family. The overlap is retrieval only.
        if (role == CausalSignature.Role.IMPACT) {
            for (var target : CandidateEventType.values()) {
                if (TYPES.score(type, target) <= 0) continue;
                classes.add("target-family:" + TYPES.family(target).name().toLowerCase(Locale.ROOT));
                classes.add("target-type:" + target.name().toLowerCase(Locale.ROOT));
            }
        } else {
            classes.add("target-family:" + TYPES.family(type).name().toLowerCase(Locale.ROOT));
            classes.add("target-type:" + type.name().toLowerCase(Locale.ROOT));
        }
        if (role == CausalSignature.Role.IMPACT && type == CandidateEventType.LAW_POLICY_CHANGE)
            classes.add("trade-policy");
        if (role == CausalSignature.Role.EXPOSURE && type == CandidateEventType.MARKET_MOVEMENT)
            classes.add("trade-policy");
        if (role == CausalSignature.Role.IMPACT && type == CandidateEventType.MARKET_MOVEMENT)
            classes.add("input-cost");
        if (role == CausalSignature.Role.EXPOSURE && type == CandidateEventType.LAW_POLICY_CHANGE)
            classes.add("input-cost");
        if (role == CausalSignature.Role.IMPACT
                && (type == CandidateEventType.PRODUCTION_CHANGE
                        || type == CandidateEventType.FACILITY_CLOSURE
                        || type == CandidateEventType.FACILITY_OPENING)) {
            classes.add("physical-supply");
        }
        if (role == CausalSignature.Role.EXPOSURE && type == CandidateEventType.MARKET_MOVEMENT)
            classes.add("physical-supply");
        addSectorClasses(facts, classes);
        if (classes.isEmpty()) classes.add("type:" + type.name().toLowerCase(Locale.ROOT));
        return List.copyOf(classes);
    }

    private static void addSectorClasses(CandidateEventFacts facts, LinkedHashSet<String> classes) {
        facts.entities().stream()
                .map(CandidateEventFacts.EntityFact::anchorGroupKey)
                .filter(Objects::nonNull)
                .map(key -> "sector:" + key.toLowerCase(Locale.ROOT))
                .forEach(classes::add);
    }

    private static String normalizedOpenType(String rawTypeLabel) {
        var normalized = rawTypeLabel.strip().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
        return normalized.replaceAll("^-+|-+$", "");
    }
}
