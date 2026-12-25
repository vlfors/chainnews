package dev.vlfors.chainnews.ingestion.internal.adapter.scheduling;

import dev.vlfors.chainnews.ingestion.internal.application.FetchNews;
import dev.vlfors.chainnews.ingestion.internal.application.FetchNewsResult;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsIngestionScheduleCatalog;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsIngestionSchedule;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.Trigger;

import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.ScheduledFuture;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ScheduledNewsIngestionTest {

    @Test
    void executesQueriesSequentiallyAndContinuesAfterOneQueryFails() throws Exception {
        var artificialIntelligence = NewsQuery.us("artificial intelligence");
        var bitcoin = NewsQuery.us("bitcoin");
        var cybersecurity = NewsQuery.us("cybersecurity");
        var schedule = new NewsIngestionSchedule(
                "google-news",
                "0 */15 * * * *",
                ZoneId.of("Europe/Moscow"),
                List.of(artificialIntelligence, bitcoin, cybersecurity));
        var scheduleCatalog = mock(NewsIngestionScheduleCatalog.class);
        var fetchNews = mock(FetchNews.class);
        var taskScheduler = mock(TaskScheduler.class);
        @SuppressWarnings("unchecked")
        var scheduledFuture = (ScheduledFuture<Object>) mock(ScheduledFuture.class);
        var scheduledTask = new Runnable[1];

        when(scheduleCatalog.enabledSchedules()).thenReturn(List.of(schedule));
        when(taskScheduler.schedule(any(Runnable.class), any(Trigger.class))).thenAnswer(invocation -> {
            scheduledTask[0] = invocation.getArgument(0);
            return scheduledFuture;
        });
        when(fetchNews.execute("google-news", artificialIntelligence)).thenReturn(new FetchNewsResult(1, 1, 0, 0));
        when(fetchNews.execute("google-news", bitcoin)).thenThrow(new IllegalStateException("provider unavailable"));
        when(fetchNews.execute("google-news", cybersecurity)).thenReturn(new FetchNewsResult(1, 0, 1, 0));

        var ingestion = new ScheduledNewsIngestion(scheduleCatalog, fetchNews, taskScheduler);
        ingestion.run(null);

        scheduledTask[0].run();

        var order = inOrder(fetchNews);
        order.verify(fetchNews).execute("google-news", artificialIntelligence);
        order.verify(fetchNews).execute("google-news", bitcoin);
        order.verify(fetchNews).execute("google-news", cybersecurity);
        verify(taskScheduler).schedule(any(Runnable.class), any(Trigger.class));
    }
}
