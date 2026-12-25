package dev.vlfors.chainnews.events.internal.application.extraction;

/**
 * Supported event types for the current extraction contract.
 *
 * <p>The ontology intentionally describes what happened rather than the
 * article's search topic. It covers finance and organizational activity,
 * information technology, regulation and law, and emergencies. Existing v1
 * constants remain stable because their names are persisted with extracted
 * mentions.</p>
 */
public enum EventType {
    // Finance and organizational activity
    ACQUISITION,
    MERGER,
    FUNDING,
    PARTNERSHIP,
    CONTRACT_AWARD,
    FINANCIAL_RESULTS,
    SECURITIES_OFFERING,
    CAPITAL_DISTRIBUTION,
    CREDIT_RATING_CHANGE,
    MARKET_MOVEMENT,
    BANKRUPTCY,
    LEADERSHIP_CHANGE,
    WORKFORCE_RESTRUCTURING,
    FACILITY_OPENING,
    FACILITY_EXPANSION,
    FACILITY_CLOSURE,

    // Information technology, including AI and cybersecurity
    TECHNOLOGY_RELEASE,
    TECHNOLOGY_UPDATE,
    TECHNOLOGY_DEPRECATION,
    TECHNOLOGY_ADOPTION,
    TECHNOLOGY_INTEGRATION,
    RESEARCH_RESULT,
    SERVICE_OUTAGE,
    CYBER_ATTACK,
    DATA_BREACH,
    VULNERABILITY_DISCLOSURE,
    SECURITY_REMEDIATION,

    // Regulation and law
    LAW_POLICY_CHANGE,
    REGULATORY_PROPOSAL,
    REGULATORY_DECISION,
    REGULATORY_INVESTIGATION,
    REGULATORY_ENFORCEMENT,
    LEGAL_PROCEEDING,

    // Emergencies
    NATURAL_DISASTER,
    EXTREME_WEATHER,
    ACCIDENT,
    INFRASTRUCTURE_FAILURE,
    FIRE,
    EXPLOSION,
    HAZARDOUS_MATERIAL_RELEASE,
    EVACUATION,
    PUBLIC_HEALTH_EMERGENCY,

    // Ontology v3: causes that articles name for other events
    PUBLIC_STATEMENT,
    ANALYST_ACTION,
    ELECTION_RESULT,
    FUND_FLOW,
    /** REL-64: a decision to change production or supply of a commodity (output cut, quota, export halt). */
    PRODUCTION_CHANGE
}
