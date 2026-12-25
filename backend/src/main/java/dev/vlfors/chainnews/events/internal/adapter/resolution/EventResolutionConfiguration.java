package dev.vlfors.chainnews.events.internal.adapter.resolution;

import dev.vlfors.chainnews.events.internal.application.embedding.EmbedEventMention;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionProgressionPolicy;
import dev.vlfors.chainnews.events.internal.application.port.ActiveEventAssignmentReader;
import dev.vlfors.chainnews.events.internal.application.port.CanonicalEventSnapshotReader;
import dev.vlfors.chainnews.events.internal.application.port.EntityRelationReader;
import dev.vlfors.chainnews.events.internal.application.port.EventResolutionWriter;
import dev.vlfors.chainnews.events.internal.application.port.PersistedEventMentionReader;
import dev.vlfors.chainnews.events.internal.application.port.ProgressionDecisionStore;
import dev.vlfors.chainnews.events.internal.application.port.ResolutionRetrievalRetries;
import dev.vlfors.chainnews.events.internal.application.port.ResolutionRetrievalTelemetry;
import dev.vlfors.chainnews.events.internal.application.resolution.ResolveEventMention;
import dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionPolicy;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateEventGrouper;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.GroupCandidateEvents;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.RetrieveCandidateMentions;
import dev.vlfors.chainnews.events.internal.application.resolution.time.EventTimeNormalizer;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.CandidateEventVerifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the EventMention-to-Event application flow when embedding is enabled. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "chainnews.events.embedding", name = "enabled", havingValue = "true")
class EventResolutionConfiguration {

    @Bean
    EventMentionProgressionPolicy eventMentionProgressionPolicy() {
        return new EventMentionProgressionPolicy();
    }

    @Bean
    EventTimeNormalizer eventTimeNormalizer() {
        return new EventTimeNormalizer();
    }

    @Bean
    GroupCandidateEvents groupCandidateEvents(ActiveEventAssignmentReader assignmentReader) {
        return new GroupCandidateEvents(assignmentReader, new CandidateEventGrouper());
    }

    @Bean
    CandidateEventVerifier candidateEventVerifier(EntityRelationReader relations) {
        return new CandidateEventVerifier(relations);
    }

    @Bean
    ResolutionDecisionPolicy resolutionDecisionPolicy() {
        return new ResolutionDecisionPolicy();
    }

    @Bean
    ResolveEventMention resolveEventMention(
            PersistedEventMentionReader mentionReader,
            EventMentionProgressionPolicy progressionPolicy,
            ProgressionDecisionStore progressionDecisions,
            EventTimeNormalizer timeNormalizer,
            EmbedEventMention embedEventMention,
            RetrieveCandidateMentions retrieveCandidateMentions,
            GroupCandidateEvents groupCandidateEvents,
            CanonicalEventSnapshotReader canonicalSnapshotReader,
            CandidateEventVerifier candidateVerifier,
            ResolutionDecisionPolicy decisionPolicy,
            EventResolutionWriter resolutionWriter,
            ResolutionRetrievalRetries retrievalRetries,
            ResolutionRetrievalTelemetry retrievalTelemetry) {
        return new ResolveEventMention(
                mentionReader,
                progressionPolicy,
                progressionDecisions,
                timeNormalizer,
                embedEventMention,
                retrieveCandidateMentions,
                groupCandidateEvents,
                canonicalSnapshotReader,
                candidateVerifier,
                decisionPolicy,
                resolutionWriter,
                retrievalRetries,
                retrievalTelemetry);
    }
}
