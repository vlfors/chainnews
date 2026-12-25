package dev.vlfors.chainnews.ingestion.internal.application;

public record FetchNewsResult(int discovered, int stored, int duplicates, int failed) {}
