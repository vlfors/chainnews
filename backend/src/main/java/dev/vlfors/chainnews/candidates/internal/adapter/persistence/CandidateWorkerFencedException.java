package dev.vlfors.chainnews.candidates.internal.adapter.persistence;

public final class CandidateWorkerFencedException extends RuntimeException {
    CandidateWorkerFencedException(String message) {
        super(message);
    }
}
