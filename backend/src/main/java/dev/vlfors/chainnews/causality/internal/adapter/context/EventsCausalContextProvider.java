package dev.vlfors.chainnews.causality.internal.adapter.context;

import dev.vlfors.chainnews.causality.internal.application.analysis.EventContext;
import dev.vlfors.chainnews.causality.internal.application.analysis.EventVersionKey;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisContextProvider;
import dev.vlfors.chainnews.causality.internal.domain.EventFacts;
import dev.vlfors.chainnews.causality.internal.domain.EventTime;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceItem;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceSet;
import dev.vlfors.chainnews.events.causalcontext.CausalAnalysisContextReader;
import dev.vlfors.chainnews.events.causalcontext.EventContextRequest;
import dev.vlfors.chainnews.events.causalcontext.EventContextResult;
import dev.vlfors.chainnews.events.causalcontext.EventPairRequest;
import dev.vlfors.chainnews.events.causalcontext.ReviewerDossierRequest;
import dev.vlfors.chainnews.events.causalcontext.ReviewerDossierSnapshot;
import dev.vlfors.chainnews.events.causalcontext.ReviewerDossierVersion;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Calls only the public {@code events::causal-analysis-context} interface; no SQL to Event tables. */
@Component
class EventsCausalContextProvider implements CausalAnalysisContextProvider {
    private final CausalAnalysisContextReader reader;

    EventsCausalContextProvider(CausalAnalysisContextReader reader) {
        this.reader = reader;
    }

    @Override
    public boolean historyReady() {
        return reader.historyReady();
    }

    @Override
    public Map<EventVersionKey, EventContext> load(Collection<EventVersionKey> keys) {
        var requests = keys.stream()
                .distinct()
                .map(key -> new EventContextRequest(key.eventId(), key.factsVersion(), key.membershipVersion()))
                .toList();
        var result = new LinkedHashMap<EventVersionKey, EventContext>();
        for (var response : reader.read(requests)) {
            var request = response.request();
            result.put(
                    new EventVersionKey(request.eventId(), request.eventFactsVersion(), request.membershipVersion()),
                    map(response));
        }
        return result;
    }

    @Override
    public Map<Pair, List<EvidenceItem>> loadClaims(Collection<Pair> pairs) {
        var requests = pairs.stream()
                .distinct()
                .filter(pair -> !pair.sourceEventId().equals(pair.targetEventId()))
                .map(pair -> new EventPairRequest(pair.sourceEventId(), pair.targetEventId()))
                .toList();
        var result = new LinkedHashMap<Pair, List<EvidenceItem>>();
        if (requests.isEmpty()) return result;
        for (var set : reader.findRelationClaims(requests)) {
            var source = set.pair().firstEventId();
            result.put(
                    new Pair(source, set.pair().secondEventId()),
                    set.claims().stream()
                            .map(claim -> new EvidenceItem(
                                    source,
                                    claim.causeMentionId(),
                                    claim.articleId(),
                                    claim.publisherKey(),
                                    claim.publishedAt(),
                                    claim.language(),
                                    claim.quote(),
                                    claim.provenanceFingerprint(),
                                    new EvidenceItem.Claim(
                                            claim.claimId(),
                                            claim.causeEventId(),
                                            claim.effectEventId(),
                                            claim.kind(),
                                            claim.cue(),
                                            claim.attribution(),
                                            claim.attributedTo(),
                                            claim.hedged(),
                                            claim.mechanism(),
                                            claim.contractVersion(),
                                            claim.authorPresentsAsExplanation(),
                                            claim.polarity())))
                            .toList());
        }
        return result;
    }

    @Override
    public DossierBatch loadDossiers(Collection<DossierRequest> requests) {
        var eventRequests = requests.stream()
                .distinct()
                .map(request ->
                        new ReviewerDossierRequest(eventRequest(request.source()), eventRequest(request.target())))
                .toList();
        var contexts = new LinkedHashMap<EventVersionKey, EventContext>();
        var claims = new LinkedHashMap<Pair, List<EvidenceItem>>();
        var versions = new LinkedHashMap<Pair, DossierVersion>();
        for (var snapshot : reader.readDossiers(eventRequests)) {
            var request = new DossierRequest(
                    key(snapshot.request().source()), key(snapshot.request().target()));
            contexts.put(request.source(), map(snapshot.source()));
            contexts.put(request.target(), map(snapshot.target()));
            var pair = new Pair(request.source().eventId(), request.target().eventId());
            claims.put(pair, mapClaims(snapshot));
            versions.put(
                    pair,
                    new DossierVersion(
                            request,
                            snapshot.dependencyFingerprint(),
                            snapshot.dossierFingerprint(),
                            snapshot.evidenceAllowList()));
        }
        return new DossierBatch(contexts, claims, versions);
    }

    @Override
    public boolean dossiersCurrent(Collection<DossierVersion> dossiers) {
        var expected = dossiers.stream()
                .collect(Collectors.toMap(DossierVersion::request, DossierVersion::dossierFingerprint));
        var requests = expected.keySet().stream()
                .map(request ->
                        new ReviewerDossierRequest(eventRequest(request.source()), eventRequest(request.target())))
                .toList();
        var current = reader.readDossiers(requests).stream()
                .collect(Collectors.toMap(
                        snapshot -> new DossierRequest(
                                key(snapshot.request().source()),
                                key(snapshot.request().target())),
                        ReviewerDossierSnapshot::dossierFingerprint));
        return expected.equals(current);
    }

    @Override
    public boolean lockDossiersCurrent(Collection<DossierVersion> dossiers) {
        return reader.lockDossiersCurrent(dossiers.stream()
                .map(version -> new ReviewerDossierVersion(
                        new ReviewerDossierRequest(
                                eventRequest(version.request().source()),
                                eventRequest(version.request().target())),
                        version.dossierFingerprint()))
                .toList());
    }

    private static EventContextRequest eventRequest(EventVersionKey key) {
        return new EventContextRequest(key.eventId(), key.factsVersion(), key.membershipVersion());
    }

    private static EventVersionKey key(EventContextRequest request) {
        return new EventVersionKey(request.eventId(), request.eventFactsVersion(), request.membershipVersion());
    }

    private static List<EvidenceItem> mapClaims(ReviewerDossierSnapshot snapshot) {
        var source = snapshot.request().source().eventId();
        return snapshot.relationClaims().claims().stream()
                .map(claim -> new EvidenceItem(
                        source,
                        claim.causeMentionId(),
                        claim.articleId(),
                        claim.publisherKey(),
                        claim.publishedAt(),
                        claim.language(),
                        claim.quote(),
                        claim.provenanceFingerprint(),
                        new EvidenceItem.Claim(
                                claim.claimId(),
                                claim.causeEventId(),
                                claim.effectEventId(),
                                claim.kind(),
                                claim.cue(),
                                claim.attribution(),
                                claim.attributedTo(),
                                claim.hedged(),
                                claim.mechanism(),
                                claim.contractVersion(),
                                claim.authorPresentsAsExplanation(),
                                claim.polarity(),
                                claim.bindingState(),
                                claim.canonical()),
                        new EvidenceItem.Provenance(
                                claim.contentHash(), claim.startOffset(), claim.endOffset(), claim.quoteHash())))
                .toList();
    }

    private static EventContext map(EventContextResult response) {
        return switch (response.status()) {
            case STALE -> EventContext.of(EventContext.Status.STALE);
            case HISTORY_MISSING -> EventContext.of(EventContext.Status.HISTORY_MISSING);
            case FOUND -> {
                var facts = response.facts();
                var evidence = response.evidence();
                yield new EventContext(
                        EventContext.Status.FOUND,
                        new EventFacts(
                                facts.eventId(),
                                facts.eventFactsVersion(),
                                facts.factsFingerprint(),
                                facts.eventType(),
                                new EventTime(
                                        facts.timeStart(),
                                        facts.timeEndExclusive(),
                                        EventTime.Granularity.valueOf(facts.timeGranularity()),
                                        EventTime.Lifecycle.valueOf(facts.lifecycleStatus()),
                                        facts.temporalKind(),
                                        facts.observationTime(),
                                        facts.relativeOrder()),
                                facts.entities().stream()
                                        .filter(entity -> !entity.provisional())
                                        .map(entity -> new EventFacts.Entity(entity.entityPolicyKey(), entity.role()))
                                        .toList()),
                        new EvidenceSet(
                                evidence.requestedMembershipVersion(),
                                evidence.membershipVersion(),
                                evidence.evidenceSetFingerprint(),
                                evidence.baseline(),
                                evidence.items().stream()
                                        .map(item -> new EvidenceItem(
                                                facts.eventId(),
                                                item.mentionId(),
                                                item.articleId(),
                                                item.publisher(),
                                                item.publishedAt(),
                                                item.language(),
                                                item.statement(),
                                                item.provenanceFingerprint(),
                                                null,
                                                new EvidenceItem.Provenance(
                                                        item.contentHash(),
                                                        item.startOffset(),
                                                        item.endOffset(),
                                                        item.quoteHash())))
                                        .toList()));
            }
        };
    }
}
