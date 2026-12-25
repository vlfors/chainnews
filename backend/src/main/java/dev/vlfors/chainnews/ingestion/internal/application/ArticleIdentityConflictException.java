package dev.vlfors.chainnews.ingestion.internal.application;

public class ArticleIdentityConflictException extends RuntimeException {

    public ArticleIdentityConflictException(String message) {
        super(message);
    }
}
