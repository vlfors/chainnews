package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.knowledgehypotheses.KnowledgeHypothesis;

/** Explicit catalog/retrieval boundary. Implementations must not treat model rationale as evidence. */
public interface KnowledgeVerifier {
    Result verify(KnowledgeHypothesis queuedHypothesis);

    record Result(KnowledgeHypothesis.Status outcome, KnowledgeHypothesis.Verification provenance) {
        public Result {
            if (outcome == null || !outcome.terminal()) {
                throw new IllegalArgumentException("verifier outcome must be terminal");
            }
            if (provenance == null) throw new IllegalArgumentException("verification provenance is required");
        }
    }

    final class RetryableFailure extends RuntimeException {
        private final String code;

        public RetryableFailure(String code, Throwable cause) {
            super(code, cause);
            if (code == null || code.isBlank()) throw new IllegalArgumentException("code must not be blank");
            this.code = code.strip();
        }

        public String code() {
            return code;
        }
    }
}
