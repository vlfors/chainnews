package dev.vlfors.chainnews.ingestion.internal.application.port;

import dev.vlfors.chainnews.ingestion.internal.application.source.NewsIngestionSchedule;

import java.util.List;

/**
 * Provides automatic ingestion schedules without exposing their configuration technology.
 */
public interface NewsIngestionScheduleCatalog {

    List<NewsIngestionSchedule> enabledSchedules();
}
