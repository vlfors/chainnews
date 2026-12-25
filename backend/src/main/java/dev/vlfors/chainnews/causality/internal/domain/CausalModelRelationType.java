package dev.vlfors.chainnews.causality.internal.domain;

/** Relation type selected by an LLM adjudicator only when it accepts the hypothesis. */
public enum CausalModelRelationType {
    CAUSES,
    CONTRIBUTES_TO
}
