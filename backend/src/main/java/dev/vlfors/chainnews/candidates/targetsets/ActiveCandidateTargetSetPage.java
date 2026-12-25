package dev.vlfors.chainnews.candidates.targetsets;

import java.util.List;

public record ActiveCandidateTargetSetPage(List<CandidateTargetSet> items, String nextCursor) {
    public ActiveCandidateTargetSetPage {
        items = List.copyOf(items);
    }
}
