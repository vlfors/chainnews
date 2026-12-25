package dev.vlfors.chainnews.events.internal.application.entity;

public enum EntityResolutionReason {
    EXACT_CANONICAL_NAME,
    EXACT_CONFIRMED_ALIAS,
    MULTIPLE_EXACT_MATCHES,
    EXACT_NAME_ROLE_PREFERENCE,
    EXACT_IDENTIFIER,
    FUZZY_CANONICAL_NAME,
    FUZZY_CONFIRMED_ALIAS,
    FUZZY_MATCH_REQUIRES_REVIEW,
    NO_CANDIDATES_PROVISIONAL,
    /** REL-42: reused an existing provisional organization that differs only by legal form. */
    PROVISIONAL_NAME_VARIANT,
    /** REL-44: the value describes something («the stock», «a branch») instead of naming it; no entity. */
    GENERIC_DESCRIPTION
}
