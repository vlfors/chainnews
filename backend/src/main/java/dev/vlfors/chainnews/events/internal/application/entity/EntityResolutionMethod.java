package dev.vlfors.chainnews.events.internal.application.entity;

import java.util.List;

/**
 * How a mention → entity decision was reached, kept apart from its status (REL-35, RFC ENTITY ENT-04).
 * RFC statuses map onto the existing ones: VERIFIED = {@code RESOLVED}, UNCERTAIN = {@code AMBIGUOUS},
 * a new entity = {@code PROVISIONAL}; rejected alternatives stay in the candidate list.
 * {@code LLM_ASSISTED} and {@code MANUAL} are reserved for verifiers that do not exist yet.
 */
public enum EntityResolutionMethod {
    CATALOG_EXACT,
    CATALOG_ROLE_PREFERENCE,
    FUZZY_CANDIDATES,
    AMBIGUOUS_EXACT,
    PROVISIONAL_NEW,
    /** REL-42: an existing provisional entity reused for a legal-form name variant. */
    PROVISIONAL_VARIANT,
    /** REL-44: a description, not a name; no entity is selected. */
    GENERIC_DESCRIPTION,
    LLM_ASSISTED,
    MANUAL;

    /** Derived from the deterministic reason codes of one resolution. */
    public static EntityResolutionMethod of(List<EntityResolutionReason> reasons) {
        if (reasons.contains(EntityResolutionReason.EXACT_NAME_ROLE_PREFERENCE)) return CATALOG_ROLE_PREFERENCE;
        if (reasons.contains(EntityResolutionReason.MULTIPLE_EXACT_MATCHES)) return AMBIGUOUS_EXACT;
        if (reasons.contains(EntityResolutionReason.EXACT_CANONICAL_NAME)
                || reasons.contains(EntityResolutionReason.EXACT_CONFIRMED_ALIAS)
                || reasons.contains(EntityResolutionReason.EXACT_IDENTIFIER)) return CATALOG_EXACT;
        if (reasons.contains(EntityResolutionReason.GENERIC_DESCRIPTION)) return GENERIC_DESCRIPTION;
        if (reasons.contains(EntityResolutionReason.PROVISIONAL_NAME_VARIANT)) return PROVISIONAL_VARIANT;
        if (reasons.contains(EntityResolutionReason.NO_CANDIDATES_PROVISIONAL)) return PROVISIONAL_NEW;
        return FUZZY_CANDIDATES;
    }
}
