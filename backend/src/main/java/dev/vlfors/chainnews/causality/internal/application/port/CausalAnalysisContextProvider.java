package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.causality.internal.application.analysis.EventContext;
import dev.vlfors.chainnews.causality.internal.application.analysis.EventVersionKey;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceItem;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

/** Bulk exact-version Event facts and evidence; never substitutes the latest state. */
public interface CausalAnalysisContextProvider {
    boolean historyReady();

    Map<EventVersionKey, EventContext> load(Collection<EventVersionKey> keys);

    /**
     * Current article relation claims between the two Events of each pair, in either direction, as
     * {@code RELATION_CLAIM} evidence items owned by the pair's source. Pairs without claims may be absent.
     */
    default Map<Pair, List<EvidenceItem>> loadClaims(Collection<Pair> pairs) {
        return Map.of();
    }

    /** Atomic reviewer input. Production adapters must override this method. */
    default DossierBatch loadDossiers(Collection<DossierRequest> requests) {
        var keys = requests.stream()
                .flatMap(request -> Stream.of(request.source(), request.target()))
                .distinct()
                .toList();
        var pairs = requests.stream()
                .map(request ->
                        new Pair(request.source().eventId(), request.target().eventId()))
                .distinct()
                .toList();
        return new DossierBatch(load(keys), loadClaims(pairs), Map.of());
    }

    /** Called after the provider returns and before any result is committed. */
    default boolean dossiersCurrent(Collection<DossierVersion> dossiers) {
        return true;
    }

    /** Called inside the same short transaction that commits the result. */
    default boolean lockDossiersCurrent(Collection<DossierVersion> dossiers) {
        return dossiersCurrent(dossiers);
    }

    record Pair(UUID sourceEventId, UUID targetEventId) {
        public Pair {
            Objects.requireNonNull(sourceEventId, "sourceEventId must not be null");
            Objects.requireNonNull(targetEventId, "targetEventId must not be null");
        }
    }

    record DossierRequest(EventVersionKey source, EventVersionKey target) {
        public DossierRequest {
            Objects.requireNonNull(source);
            Objects.requireNonNull(target);
        }
    }

    record DossierVersion(
            DossierRequest request,
            String dependencyFingerprint,
            String dossierFingerprint,
            List<String> evidenceAllowList) {
        public DossierVersion {
            evidenceAllowList = List.copyOf(evidenceAllowList);
        }
    }

    record DossierBatch(
            Map<EventVersionKey, EventContext> contexts,
            Map<Pair, List<EvidenceItem>> claims,
            Map<Pair, DossierVersion> versions) {
        public DossierBatch {
            contexts = Map.copyOf(contexts);
            claims = Map.copyOf(claims);
            versions = Map.copyOf(versions);
        }
    }
}
