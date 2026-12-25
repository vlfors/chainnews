package dev.vlfors.chainnews;

final class CausalBenchmarkPreparationGate {
    private CausalBenchmarkPreparationGate() {}

    static boolean resolutionReady(MentionReadiness mentions, long pendingReconciliations) {
        return mentions.mentions() > 0
                && mentions.currentEmbeddings() == mentions.mentions()
                && mentions.terminalMentions() == mentions.mentions()
                && mentions.technicalBlockedMentions() == 0
                && pendingReconciliations == 0;
    }

    static boolean terminalAccountingInvalid(MentionReadiness mentions) {
        return mentions.terminalMentions() > mentions.mentions();
    }

    static boolean propositionBindingsStalled(
            long propositions,
            long currentBindings,
            long pendingOpenHydrations,
            long preparatoryRunnable,
            long preparatoryLeased) {
        return currentBindings != propositions
                && pendingOpenHydrations == 0
                && preparatoryRunnable == 0
                && preparatoryLeased == 0;
    }

    record MentionReadiness(
            long mentions,
            long currentClassifications,
            long currentEmbeddings,
            long assignedMentions,
            long unassignedMentions,
            long retainedMentions,
            long technicalBlockedMentions) {
        MentionReadiness {
            if (mentions < 0
                    || currentClassifications < 0
                    || currentEmbeddings < 0
                    || assignedMentions < 0
                    || unassignedMentions < 0
                    || retainedMentions < 0
                    || technicalBlockedMentions < 0) {
                throw new IllegalArgumentException("preparation counts must not be negative");
            }
        }

        long terminalMentions() {
            return assignedMentions + unassignedMentions + retainedMentions;
        }
    }
}
