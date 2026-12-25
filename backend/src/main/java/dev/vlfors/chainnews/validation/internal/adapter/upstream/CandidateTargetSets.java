package dev.vlfors.chainnews.validation.internal.adapter.upstream;

import dev.vlfors.chainnews.candidates.targetsets.ActiveCandidateTargetSetReader;
import dev.vlfors.chainnews.candidates.targetsets.CandidateTargetSet;
import dev.vlfors.chainnews.validation.internal.application.port.ActiveCandidateTargetSetBootstrapReader;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTargetSet;
import org.springframework.stereotype.Component;

/**
 * Maps the public {@code candidates :: active-target-sets} manifest to validation's view and pages
 * the active export for the bootstrap; never the Candidate Search tables.
 */
@Component
public class CandidateTargetSets implements ActiveCandidateTargetSetBootstrapReader {
    private final ActiveCandidateTargetSetReader reader;

    CandidateTargetSets(ActiveCandidateTargetSetReader reader) {
        this.reader = reader;
    }

    @Override
    public Page readAfter(String cursor, int pageSize) {
        var page = reader.readAfter(cursor, pageSize);
        return new Page(page.items().stream().map(CandidateTargetSets::map).toList(), page.nextCursor());
    }

    public static ValidationTargetSet map(CandidateTargetSet manifest) {
        return new ValidationTargetSet(
                manifest.messageId(),
                manifest.runId(),
                manifest.targetGeneration(),
                manifest.targetEventId(),
                manifest.pairs().stream()
                        .map(pair -> new ValidationTargetSet.Pair(
                                pair.candidateId(),
                                pair.sourceEventId(),
                                pair.lifecycleVersion(),
                                pair.evaluationFingerprint(),
                                pair.origin(),
                                pair.channels().stream()
                                        .map(channel -> new ValidationTargetSet.Channel(
                                                channel.channel(),
                                                channel.channelVersion(),
                                                channel.rank(),
                                                new ValidationTargetSet.Score(
                                                        channel.scoreComponents()
                                                                .score(),
                                                        channel.scoreComponents()
                                                                .temporalProximityScore(),
                                                        channel.scoreComponents()
                                                                .entityOverlapScore(),
                                                        channel.scoreComponents()
                                                                .typeCompatibilityScore(),
                                                        channel.scoreComponents()
                                                                .sharedEntityCount(),
                                                        channel.scoreComponents()
                                                                .timeDistanceSeconds()),
                                                channel.quotaDecision(),
                                                channel.reasonCodes(),
                                                channel.materialFingerprint()))
                                        .toList(),
                                manifest.materialFingerprint(pair)))
                        .toList(),
                manifest.correlationId(),
                manifest.causationId());
    }
}
