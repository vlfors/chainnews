package dev.vlfors.chainnews.ingestion.internal.adapter.scheduling;

import dev.vlfors.chainnews.ingestion.internal.application.FetchNews;
import dev.vlfors.chainnews.ingestion.internal.application.IngestionAlreadyRunningException;
import dev.vlfors.chainnews.ingestion.internal.application.NewsSourceDisabledException;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsIngestionScheduleCatalog;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsIngestionSchedule;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledFuture;

/**
 * Registers configured cron schedules and starts an isolated ingestion run for each query.
 */
@Component
class ScheduledNewsIngestion implements ApplicationRunner, DisposableBean {

    private static final Logger LOG = LoggerFactory.getLogger(ScheduledNewsIngestion.class);

    private final NewsIngestionScheduleCatalog scheduleCatalog;
    private final FetchNews fetchNews;
    private final TaskScheduler taskScheduler;
    private final List<ScheduledFuture<?>> scheduledTasks = new CopyOnWriteArrayList<>();

    ScheduledNewsIngestion(
            NewsIngestionScheduleCatalog scheduleCatalog,
            FetchNews fetchNews,
            @Qualifier("newsIngestionTaskScheduler") TaskScheduler taskScheduler) {
        this.scheduleCatalog = scheduleCatalog;
        this.fetchNews = fetchNews;
        this.taskScheduler = taskScheduler;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        var schedules = scheduleCatalog.enabledSchedules();
        if (schedules.isEmpty()) {
            LOG.info("No scheduled news ingestion is enabled");
        }
        for (var schedule : schedules) {
            register(schedule);
        }
    }

    private void register(NewsIngestionSchedule schedule) {
        var trigger = new CronTrigger(schedule.cron(), schedule.zone());
        var scheduledTask = taskScheduler.schedule(() -> execute(schedule), trigger);
        if (scheduledTask == null) {
            throw new IllegalStateException("Could not schedule news ingestion for " + schedule.sourceCode());
        }
        scheduledTasks.add(scheduledTask);
        LOG.info(
                "Scheduled news ingestion source={} cron={} zone={} queries={} language={} country={}",
                schedule.sourceCode(),
                schedule.cron(),
                schedule.zone(),
                schedule.queries().stream().map(query -> query.query()).toList(),
                schedule.queries().getFirst().language(),
                schedule.queries().getFirst().country());
    }

    private void execute(NewsIngestionSchedule schedule) {
        LOG.debug(
                "Scheduled news ingestion triggered source={} queryCount={}",
                schedule.sourceCode(),
                schedule.queries().size());
        for (var query : schedule.queries()) {
            executeQuery(schedule, query);
        }
    }

    private void executeQuery(NewsIngestionSchedule schedule, NewsQuery query) {
        try {
            var result = fetchNews.execute(schedule.sourceCode(), query);
            LOG.debug(
                    "Scheduled news ingestion completed source={} query=\"{}\" discovered={} stored={} duplicates={} failed={}",
                    schedule.sourceCode(),
                    query.query(),
                    result.discovered(),
                    result.stored(),
                    result.duplicates(),
                    result.failed());
        } catch (IngestionAlreadyRunningException exception) {
            LOG.info(
                    "Scheduled news ingestion skipped source={} query=\"{}\" reason=already_running",
                    schedule.sourceCode(),
                    query.query());
        } catch (NewsSourceDisabledException exception) {
            LOG.info(
                    "Scheduled news ingestion skipped source={} query=\"{}\" reason=disabled_in_database",
                    schedule.sourceCode(),
                    query.query());
        } catch (RuntimeException exception) {
            // FetchNews logs the stack trace of failures inside a started run.
            LOG.warn(
                    "Scheduled news ingestion failed source={} query=\"{}\" reason={}",
                    schedule.sourceCode(),
                    query.query(),
                    exception.toString());
        }
    }

    @Override
    public void destroy() {
        scheduledTasks.forEach(task -> task.cancel(false));
        scheduledTasks.clear();
    }
}
