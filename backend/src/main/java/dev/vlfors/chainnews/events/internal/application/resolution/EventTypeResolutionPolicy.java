package dev.vlfors.chainnews.events.internal.application.resolution;

import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTypeRolePolicy;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.ConfirmedIdentityFacts;

import java.util.Collection;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.*;
import static java.util.Map.entry;

/**
 * Versioned minimum identity-role policy for automatic event resolution.
 */
public final class EventTypeResolutionPolicy {

    public static final String VERSION = "event-type-resolution-policy-v5";

    private static final Map<EventType, IdentityRoleRequirement> REQUIREMENTS = Map.ofEntries(
            entry(EventType.ACQUISITION, allOf(BUYER, TARGET)),
            entry(EventType.MERGER, minimumDistinct(ORGANIZATION, 2)),
            entry(EventType.FUNDING, allOf(RECIPIENT)),
            entry(EventType.PARTNERSHIP, minimumDistinct(ORGANIZATION, 2)),
            entry(EventType.CONTRACT_AWARD, allOfAndAnyOf(AWARDER, CONTRACTOR, RECIPIENT)),
            entry(EventType.FINANCIAL_RESULTS, allOf(COMPANY)),
            entry(EventType.SECURITIES_OFFERING, allOf(ISSUER)),
            entry(EventType.CAPITAL_DISTRIBUTION, allOf(COMPANY)),
            entry(EventType.CREDIT_RATING_CHANGE, allOfAndAnyOf(RATING_AGENCY, RATED_ENTITY, ISSUER)),
            entry(EventType.MARKET_MOVEMENT, allOf(ASSET)),
            entry(EventType.BANKRUPTCY, allOf(COMPANY)),
            entry(EventType.LEADERSHIP_CHANGE, allOf(ORGANIZATION, EXECUTIVE)),
            entry(EventType.WORKFORCE_RESTRUCTURING, allOf(ORGANIZATION)),
            entry(EventType.FACILITY_OPENING, allOf(FACILITY)),
            entry(EventType.FACILITY_EXPANSION, allOf(FACILITY)),
            entry(EventType.FACILITY_CLOSURE, allOf(FACILITY)),
            entry(EventType.TECHNOLOGY_RELEASE, allOf(DEVELOPER, PRODUCT)),
            entry(EventType.TECHNOLOGY_UPDATE, allOf(PRODUCT)),
            entry(EventType.TECHNOLOGY_DEPRECATION, anyOf(PRODUCT, SERVICE)),
            entry(EventType.TECHNOLOGY_ADOPTION, allOfAndAnyOf(ADOPTER, PRODUCT, SERVICE)),
            entry(EventType.TECHNOLOGY_INTEGRATION, allOfAndAnyOf(ORGANIZATION, PRODUCT, SERVICE)),
            entry(EventType.RESEARCH_RESULT, allOf(RESEARCHER, SUBJECT)),
            entry(EventType.SERVICE_OUTAGE, allOf(SERVICE)),
            entry(EventType.CYBER_ATTACK, allOf(TARGET)),
            entry(EventType.DATA_BREACH, anyOf(TARGET, OPERATOR)),
            entry(EventType.VULNERABILITY_DISCLOSURE, anyOf(PRODUCT, SERVICE)),
            entry(EventType.SECURITY_REMEDIATION, anyOf(PRODUCT, SERVICE)),
            entry(EventType.LAW_POLICY_CHANGE, allOf(AUTHORITY, SUBJECT)),
            entry(EventType.REGULATORY_PROPOSAL, allOf(AUTHORITY, SUBJECT)),
            entry(EventType.REGULATORY_DECISION, allOf(AUTHORITY, SUBJECT)),
            entry(EventType.REGULATORY_INVESTIGATION, allOf(AUTHORITY, SUBJECT)),
            entry(EventType.REGULATORY_ENFORCEMENT, allOf(AUTHORITY, SUBJECT)),
            // v4: a ruling often names only the court and one side ("ruled in favor of XRP issuers").
            entry(EventType.LEGAL_PROCEEDING, anyOf(PLAINTIFF, DEFENDANT, AUTHORITY, SUBJECT, AFFECTED_PARTY)),
            entry(EventType.NATURAL_DISASTER, allOf(LOCATION)),
            entry(EventType.EXTREME_WEATHER, allOf(LOCATION)),
            entry(EventType.ACCIDENT, anyOf(VEHICLE, FACILITY)),
            entry(EventType.INFRASTRUCTURE_FAILURE, allOf(FACILITY)),
            entry(EventType.FIRE, allOf(FACILITY)),
            entry(EventType.EXPLOSION, allOf(FACILITY)),
            entry(EventType.HAZARDOUS_MATERIAL_RELEASE, anyOf(FACILITY, LOCATION)),
            entry(EventType.EVACUATION, allOf(LOCATION)),
            entry(EventType.PUBLIC_HEALTH_EMERGENCY, allOf(LOCATION)),
            // Ontology v3
            entry(EventType.PUBLIC_STATEMENT, anyOf(ORGANIZATION, EXECUTIVE, AUTHORITY)),
            entry(EventType.ANALYST_ACTION, allOfAndAnyOf(ORGANIZATION, ASSET, COMPANY)),
            entry(EventType.ELECTION_RESULT, anyOf(ORGANIZATION, EXECUTIVE)),
            entry(EventType.FUND_FLOW, allOf(ASSET)),
            // REL-64: the commodity identifies the decision; the decider may be a country or a cartel.
            entry(EventType.PRODUCTION_CHANGE, allOf(ASSET)));

    static {
        var supportedTypes = EnumSet.copyOf(REQUIREMENTS.keySet());
        if (!supportedTypes.equals(EnumSet.allOf(EventType.class))) {
            throw new IllegalStateException("Every event type must have an identity-role requirement");
        }
        var extractionRoles = new EventTypeRolePolicy();
        for (var entry : REQUIREMENTS.entrySet()) {
            var allowed = extractionRoles.allowedRoles(entry.getKey());
            var required = entry.getValue();
            if (!allowed.containsAll(required.allOf()) || !allowed.containsAll(required.anyOf())) {
                throw new IllegalStateException(
                        "Resolution identity roles must be allowed by extraction" + " for " + entry.getKey());
            }
        }
    }

    public Set<EventType> supportedTypes() {
        return REQUIREMENTS.keySet();
    }

    public boolean supports(EventType type) {
        return REQUIREMENTS.containsKey(Objects.requireNonNull(type, "type must not be null"));
    }

    public Optional<IdentityRoleRequirement> requirementFor(EventType type) {
        return Optional.ofNullable(REQUIREMENTS.get(Objects.requireNonNull(type, "type must not be null")));
    }

    public Optional<IdentityRoleEvaluation> evaluate(EventType type, Collection<EventArgumentRole> presentRoles) {
        return requirementFor(type).map(requirement -> requirement.evaluate(presentRoles));
    }

    /** Whether the identities are complete enough to treat an Event as confirmed rather than provisional. */
    public boolean hasRequiredIdentities(EventType type, ConfirmedIdentityFacts identities) {
        Objects.requireNonNull(identities, "identities must not be null");
        var presentRoles = EnumSet.noneOf(EventArgumentRole.class);
        presentRoles.addAll(identities.participantIdsByRole().keySet());
        if (!identities.locationIds().isEmpty()) presentRoles.add(LOCATION);
        var requirement = requirementFor(type).orElseThrow();
        if (requirement.evaluate(presentRoles).result() != ResolutionCheckResult.PASS) return false;
        return requirement.minimumDistinctIdsByRole().entrySet().stream()
                .allMatch(entry -> identities.participantIds(entry.getKey()).size() >= entry.getValue());
    }

    private static IdentityRoleRequirement allOf(EventArgumentRole... roles) {
        return new IdentityRoleRequirement(Set.of(roles), Set.of());
    }

    private static IdentityRoleRequirement anyOf(EventArgumentRole... roles) {
        return new IdentityRoleRequirement(Set.of(), Set.of(roles));
    }

    private static IdentityRoleRequirement allOfAndAnyOf(
            EventArgumentRole required, EventArgumentRole... alternatives) {
        return new IdentityRoleRequirement(Set.of(required), Set.of(alternatives));
    }

    private static IdentityRoleRequirement minimumDistinct(EventArgumentRole role, int minimum) {
        return new IdentityRoleRequirement(Set.of(role), Set.of(), Map.of(role, minimum));
    }
}
