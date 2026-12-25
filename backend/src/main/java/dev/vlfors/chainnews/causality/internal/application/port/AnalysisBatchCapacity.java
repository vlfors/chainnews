package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisBatchInput;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Selects whole deterministic analysis chunks that still fit the paid-dispatch capacity. */
@FunctionalInterface
public interface AnalysisBatchCapacity {
    Selection select(List<Chunk> chunks);

    static AnalysisBatchCapacity unlimited() {
        return chunks -> new Selection(
                chunks.stream().map(Chunk::key).collect(Collectors.toCollection(LinkedHashSet::new)), Map.of());
    }

    record Chunk(String key, Map<String, AnalysisBatchInput.DispatchChannel> pairWork) {
        public Chunk {
            if (key == null || key.isBlank()) throw new IllegalArgumentException("chunk key must not be blank");
            pairWork = Map.copyOf(pairWork);
        }
    }

    record Selection(Set<String> admittedChunkKeys, Map<String, String> deferredReasons) {
        public Selection {
            admittedChunkKeys = Set.copyOf(admittedChunkKeys);
            deferredReasons = Map.copyOf(deferredReasons);
        }
    }
}
