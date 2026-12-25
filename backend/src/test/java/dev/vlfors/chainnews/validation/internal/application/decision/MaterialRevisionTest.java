package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.validation.internal.domain.RevisionReason;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MaterialRevisionTest {
    @Test
    void identicalInputsKeepTheDecision() {
        var snapshot = snapshot("facts", "evidence", "temporal", 1, "", "alt", "rules");
        assertTrue(MaterialRevision.reasons(snapshot, snapshot).isEmpty());
        assertEquals(MaterialRevision.fingerprint(snapshot), MaterialRevision.fingerprint(snapshot));
    }

    @Test
    void aNewPropositionIsNewEvidence() {
        var before = snapshot("facts", "span-a", "temporal", 1, "", "alt", "rules");
        var now = snapshot("facts", "span-a,span-b", "temporal", 2, "", "alt", "rules");
        assertEquals(
                RevisionReason.NEW_EVIDENCE,
                MaterialRevision.reasons(before, now).getFirst());
    }

    @Test
    void theSameEvidenceFingerprintDoesNotRevise() {
        var before = snapshot("facts", "span-a", "temporal", 2, "counter", "alt", "rules");
        var restated = snapshot("facts", "span-a", "temporal", 2, "counter", "alt", "rules");
        assertTrue(MaterialRevision.reasons(before, restated).isEmpty());
    }

    @Test
    void changedCounterEvidenceRevises() {
        var before = snapshot("facts", "span-a", "temporal", 2, "", "alt", "rules");
        var now = snapshot("facts", "span-a", "temporal", 2, "counter-1", "alt", "rules");
        assertEquals(
                RevisionReason.NEW_EVIDENCE,
                MaterialRevision.reasons(before, now).getFirst());
    }

    @Test
    void aPolicyVersionChangeIsRulesChanged() {
        var before = snapshot("facts", "span-a", "temporal", 2, "", "alt", "policy-v1");
        var now = snapshot("facts", "span-a", "temporal", 2, "", "alt", "policy-v2");
        assertEquals(
                RevisionReason.RULES_CHANGED,
                MaterialRevision.reasons(before, now).getFirst());
    }

    private static MaterialRevision.Snapshot snapshot(
            String facts,
            String evidence,
            String temporal,
            int proposition,
            String counter,
            String alternatives,
            String rules) {
        return new MaterialRevision.Snapshot(facts, evidence, temporal, proposition, counter, alternatives, rules);
    }
}
