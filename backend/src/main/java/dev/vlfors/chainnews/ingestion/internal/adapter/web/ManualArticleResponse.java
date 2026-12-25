package dev.vlfors.chainnews.ingestion.internal.adapter.web;

import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleSaveOutcome;

import java.util.UUID;

record ManualArticleResponse(ArticleSaveOutcome outcome, UUID correlationId) {}
