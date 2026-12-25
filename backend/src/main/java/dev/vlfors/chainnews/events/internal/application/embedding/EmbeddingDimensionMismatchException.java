package dev.vlfors.chainnews.events.internal.application.embedding;

public final class EmbeddingDimensionMismatchException extends RuntimeException {

    public EmbeddingDimensionMismatchException(int expected, int actual) {
        super("Embedding dimensions mismatch: expected " + expected + ", got " + actual);
    }
}
