package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.EvidenceItem;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class PairAnalysisKeyV2Test {
    @Test
    void discoveryOnlyFingerprintDoesNotInvalidateIdenticalModelMaterial() {
        var evidence = new EvidenceItem(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                "publisher",
                Instant.EPOCH,
                "en",
                "statement",
                "1".repeat(64));

        var first = key("a".repeat(64), List.of(evidence));
        var changedDiscovery = key("b".repeat(64), List.of(evidence));

        assertThat(changedDiscovery).isEqualTo(first);
    }

    @Test
    void changedGroupEvidenceInvalidatesReuse() {
        var first = new EvidenceItem(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                "publisher",
                Instant.EPOCH,
                "en",
                "first",
                "1".repeat(64));
        var second = new EvidenceItem(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                "publisher",
                Instant.EPOCH,
                "en",
                "alternative",
                "2".repeat(64));

        assertThat(key("a".repeat(64), List.of(first, second))).isNotEqualTo(key("a".repeat(64), List.of(first)));
    }

    private static String key(String discovery, List<EvidenceItem> evidence) {
        return PairAnalysisKeyV2.of(
                discovery,
                "3".repeat(64),
                "4".repeat(64),
                "BEFORE",
                evidence,
                "analysis-v1",
                "model-v1",
                "prompt-v1",
                "schema-v1",
                "policy-v1");
    }
}
