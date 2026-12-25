package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static java.util.Map.entry;

/**
 * Defines which source participant roles may be used with each event type.
 * Roles remain optional because extraction must not invent missing participants.
 */
public final class EventTypeRolePolicy {

    private static final Map<EventType, Set<EventArgumentRole>> ALLOWED_ROLES = Map.ofEntries(
            entry(
                    EventType.ACQUISITION,
                    roles(EventArgumentRole.BUYER, EventArgumentRole.SELLER, EventArgumentRole.TARGET)),
            entry(EventType.MERGER, roles(EventArgumentRole.ORGANIZATION)),
            entry(EventType.FUNDING, roles(EventArgumentRole.INVESTOR, EventArgumentRole.RECIPIENT)),
            entry(EventType.PARTNERSHIP, roles(EventArgumentRole.ORGANIZATION)),
            entry(
                    EventType.CONTRACT_AWARD,
                    roles(EventArgumentRole.AWARDER, EventArgumentRole.CONTRACTOR, EventArgumentRole.RECIPIENT)),
            entry(EventType.FINANCIAL_RESULTS, roles(EventArgumentRole.COMPANY)),
            entry(EventType.SECURITIES_OFFERING, roles(EventArgumentRole.ISSUER, EventArgumentRole.INVESTOR)),
            entry(EventType.CAPITAL_DISTRIBUTION, roles(EventArgumentRole.COMPANY, EventArgumentRole.INVESTOR)),
            entry(
                    EventType.CREDIT_RATING_CHANGE,
                    roles(EventArgumentRole.RATING_AGENCY, EventArgumentRole.RATED_ENTITY, EventArgumentRole.ISSUER)),
            entry(EventType.MARKET_MOVEMENT, roles(EventArgumentRole.ASSET)),
            entry(EventType.BANKRUPTCY, roles(EventArgumentRole.COMPANY, EventArgumentRole.AUTHORITY)),
            entry(EventType.LEADERSHIP_CHANGE, roles(EventArgumentRole.ORGANIZATION, EventArgumentRole.EXECUTIVE)),
            entry(
                    EventType.WORKFORCE_RESTRUCTURING,
                    roles(EventArgumentRole.ORGANIZATION, EventArgumentRole.WORKFORCE)),
            entry(
                    EventType.FACILITY_OPENING,
                    roles(EventArgumentRole.OPERATOR, EventArgumentRole.FACILITY, EventArgumentRole.LOCATION)),
            entry(
                    EventType.FACILITY_EXPANSION,
                    roles(EventArgumentRole.OPERATOR, EventArgumentRole.FACILITY, EventArgumentRole.LOCATION)),
            entry(
                    EventType.FACILITY_CLOSURE,
                    roles(EventArgumentRole.OPERATOR, EventArgumentRole.FACILITY, EventArgumentRole.LOCATION)),
            entry(EventType.TECHNOLOGY_RELEASE, roles(EventArgumentRole.DEVELOPER, EventArgumentRole.PRODUCT)),
            entry(EventType.TECHNOLOGY_UPDATE, roles(EventArgumentRole.DEVELOPER, EventArgumentRole.PRODUCT)),
            entry(
                    EventType.TECHNOLOGY_DEPRECATION,
                    roles(
                            EventArgumentRole.DEVELOPER,
                            EventArgumentRole.PRODUCT,
                            EventArgumentRole.SERVICE,
                            EventArgumentRole.AFFECTED_PARTY)),
            entry(
                    EventType.TECHNOLOGY_ADOPTION,
                    roles(
                            EventArgumentRole.ADOPTER,
                            EventArgumentRole.DEVELOPER,
                            EventArgumentRole.PRODUCT,
                            EventArgumentRole.SERVICE)),
            entry(
                    EventType.TECHNOLOGY_INTEGRATION,
                    roles(
                            EventArgumentRole.ORGANIZATION,
                            EventArgumentRole.DEVELOPER,
                            EventArgumentRole.PRODUCT,
                            EventArgumentRole.SERVICE)),
            entry(
                    EventType.RESEARCH_RESULT,
                    roles(EventArgumentRole.RESEARCHER, EventArgumentRole.SUBJECT, EventArgumentRole.PRODUCT)),
            entry(
                    EventType.SERVICE_OUTAGE,
                    roles(EventArgumentRole.OPERATOR, EventArgumentRole.SERVICE, EventArgumentRole.AFFECTED_PARTY)),
            entry(
                    EventType.CYBER_ATTACK,
                    roles(EventArgumentRole.ATTACKER, EventArgumentRole.TARGET, EventArgumentRole.AFFECTED_PARTY)),
            entry(
                    EventType.DATA_BREACH,
                    roles(EventArgumentRole.OPERATOR, EventArgumentRole.TARGET, EventArgumentRole.AFFECTED_PARTY)),
            entry(
                    EventType.VULNERABILITY_DISCLOSURE,
                    roles(
                            EventArgumentRole.RESEARCHER,
                            EventArgumentRole.DEVELOPER,
                            EventArgumentRole.PRODUCT,
                            EventArgumentRole.SERVICE,
                            EventArgumentRole.AFFECTED_PARTY)),
            entry(
                    EventType.SECURITY_REMEDIATION,
                    roles(
                            EventArgumentRole.DEVELOPER,
                            EventArgumentRole.OPERATOR,
                            EventArgumentRole.PRODUCT,
                            EventArgumentRole.SERVICE,
                            EventArgumentRole.AFFECTED_PARTY)),
            entry(
                    EventType.LAW_POLICY_CHANGE,
                    roles(EventArgumentRole.AUTHORITY, EventArgumentRole.SUBJECT, EventArgumentRole.AFFECTED_PARTY)),
            entry(
                    EventType.REGULATORY_PROPOSAL,
                    roles(EventArgumentRole.AUTHORITY, EventArgumentRole.SUBJECT, EventArgumentRole.AFFECTED_PARTY)),
            entry(
                    EventType.REGULATORY_DECISION,
                    roles(EventArgumentRole.AUTHORITY, EventArgumentRole.SUBJECT, EventArgumentRole.AFFECTED_PARTY)),
            entry(
                    EventType.REGULATORY_INVESTIGATION,
                    roles(EventArgumentRole.AUTHORITY, EventArgumentRole.SUBJECT, EventArgumentRole.AFFECTED_PARTY)),
            entry(
                    EventType.REGULATORY_ENFORCEMENT,
                    roles(EventArgumentRole.AUTHORITY, EventArgumentRole.SUBJECT, EventArgumentRole.AFFECTED_PARTY)),
            entry(
                    EventType.LEGAL_PROCEEDING,
                    roles(
                            EventArgumentRole.AUTHORITY,
                            EventArgumentRole.PLAINTIFF,
                            EventArgumentRole.DEFENDANT,
                            EventArgumentRole.SUBJECT,
                            EventArgumentRole.AFFECTED_PARTY)),
            entry(EventType.NATURAL_DISASTER, roles(EventArgumentRole.LOCATION, EventArgumentRole.AFFECTED_PARTY)),
            entry(EventType.EXTREME_WEATHER, roles(EventArgumentRole.LOCATION, EventArgumentRole.AFFECTED_PARTY)),
            entry(
                    EventType.ACCIDENT,
                    roles(
                            EventArgumentRole.OPERATOR,
                            EventArgumentRole.VEHICLE,
                            EventArgumentRole.FACILITY,
                            EventArgumentRole.LOCATION,
                            EventArgumentRole.AFFECTED_PARTY)),
            entry(
                    EventType.INFRASTRUCTURE_FAILURE,
                    roles(
                            EventArgumentRole.OPERATOR,
                            EventArgumentRole.FACILITY,
                            EventArgumentRole.LOCATION,
                            EventArgumentRole.AFFECTED_PARTY)),
            entry(
                    EventType.FIRE,
                    roles(
                            EventArgumentRole.OPERATOR,
                            EventArgumentRole.FACILITY,
                            EventArgumentRole.LOCATION,
                            EventArgumentRole.AFFECTED_PARTY)),
            entry(
                    EventType.EXPLOSION,
                    roles(
                            EventArgumentRole.OPERATOR,
                            EventArgumentRole.FACILITY,
                            EventArgumentRole.LOCATION,
                            EventArgumentRole.AFFECTED_PARTY)),
            entry(
                    EventType.HAZARDOUS_MATERIAL_RELEASE,
                    roles(
                            EventArgumentRole.OPERATOR,
                            EventArgumentRole.FACILITY,
                            EventArgumentRole.LOCATION,
                            EventArgumentRole.AFFECTED_PARTY)),
            entry(
                    EventType.EVACUATION,
                    roles(EventArgumentRole.AUTHORITY, EventArgumentRole.LOCATION, EventArgumentRole.AFFECTED_PARTY)),
            entry(
                    EventType.PUBLIC_HEALTH_EMERGENCY,
                    roles(EventArgumentRole.AUTHORITY, EventArgumentRole.LOCATION, EventArgumentRole.AFFECTED_PARTY)),
            entry(
                    EventType.PUBLIC_STATEMENT,
                    roles(
                            EventArgumentRole.ORGANIZATION,
                            EventArgumentRole.EXECUTIVE,
                            EventArgumentRole.AUTHORITY,
                            EventArgumentRole.SUBJECT)),
            entry(
                    EventType.ANALYST_ACTION,
                    roles(EventArgumentRole.ORGANIZATION, EventArgumentRole.ASSET, EventArgumentRole.COMPANY)),
            entry(
                    EventType.ELECTION_RESULT,
                    roles(EventArgumentRole.ORGANIZATION, EventArgumentRole.EXECUTIVE, EventArgumentRole.LOCATION)),
            entry(EventType.FUND_FLOW, roles(EventArgumentRole.ASSET, EventArgumentRole.ORGANIZATION)),
            // REL-64: who decides (company, cartel, government) and which commodity, where.
            entry(
                    EventType.PRODUCTION_CHANGE,
                    roles(
                            EventArgumentRole.ASSET,
                            EventArgumentRole.ORGANIZATION,
                            EventArgumentRole.AUTHORITY,
                            EventArgumentRole.LOCATION)));

    static {
        var supportedTypes = EnumSet.copyOf(ALLOWED_ROLES.keySet());
        if (!supportedTypes.equals(EnumSet.allOf(EventType.class))) {
            throw new IllegalStateException("Every event type must have an allowed-role definition");
        }
    }

    public boolean allows(EventType type, EventArgumentRole role) {
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(role, "role must not be null");
        return allowedRoles(type).contains(role);
    }

    public Set<EventArgumentRole> allowedRoles(EventType type) {
        Objects.requireNonNull(type, "type must not be null");
        return ALLOWED_ROLES.get(type);
    }

    private static Set<EventArgumentRole> roles(EventArgumentRole... roles) {
        return Set.of(roles);
    }
}
