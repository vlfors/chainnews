package dev.vlfors.chainnews.llmbudget.admission;

/** Logical paid stage. Provider routes remain separate fields on each attempt. */
public enum PaidCallStage {
    EXTRACTION,
    EMBEDDING,
    LUNA,
    TERRA,
    SOL
}
