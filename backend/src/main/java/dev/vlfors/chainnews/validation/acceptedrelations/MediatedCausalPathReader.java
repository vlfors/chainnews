package dev.vlfors.chainnews.validation.acceptedrelations;

import java.util.Optional;
import java.util.List;
import java.util.UUID;

/** Additive read contract; paths never imply an accepted compressed relation. */
public interface MediatedCausalPathReader {
    MediatedCausalPathReader NONE = new MediatedCausalPathReader() {
        @Override
        public Optional<MediatedCausalPath> find(UUID pathId) {
            return Optional.empty();
        }

        @Override
        public Optional<MediatedCausalPath> findVersion(UUID pathId, long pathVersion) {
            return Optional.empty();
        }

        @Override
        public List<MediatedCausalPath> findActiveBetween(UUID sourceEventId, UUID targetEventId) {
            return List.of();
        }

        @Override
        public Optional<MediatedCausalPath> findForRelation(UUID relationId, long relationVersion) {
            return Optional.empty();
        }
    };

    Optional<MediatedCausalPath> find(UUID pathId);

    Optional<MediatedCausalPath> findVersion(UUID pathId, long pathVersion);

    List<MediatedCausalPath> findActiveBetween(UUID sourceEventId, UUID targetEventId);

    Optional<MediatedCausalPath> findForRelation(UUID relationId, long relationVersion);
}
