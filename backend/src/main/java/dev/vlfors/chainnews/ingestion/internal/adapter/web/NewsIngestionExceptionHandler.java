package dev.vlfors.chainnews.ingestion.internal.adapter.web;

import dev.vlfors.chainnews.ingestion.internal.application.IngestionAlreadyRunningException;
import dev.vlfors.chainnews.ingestion.internal.application.NewsSourceDisabledException;
import dev.vlfors.chainnews.ingestion.internal.application.NewsSourceUnavailableException;
import dev.vlfors.chainnews.ingestion.internal.application.UnknownNewsSourceException;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSourceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = {NewsIngestionController.class, ArticleIngestionController.class})
class NewsIngestionExceptionHandler {

    private static final Logger LOG = LoggerFactory.getLogger(NewsIngestionExceptionHandler.class);

    @ExceptionHandler(UnknownNewsSourceException.class)
    ProblemDetail unknownSource(UnknownNewsSourceException exception) {
        return problem(HttpStatus.NOT_FOUND, "Unknown news source", exception);
    }

    @ExceptionHandler(NewsSourceDisabledException.class)
    ProblemDetail disabledSource(NewsSourceDisabledException exception) {
        return problem(HttpStatus.CONFLICT, "News source disabled", exception);
    }

    @ExceptionHandler(NewsSourceUnavailableException.class)
    ProblemDetail unavailableSource(NewsSourceUnavailableException exception) {
        return problem(HttpStatus.CONFLICT, "News source unavailable", exception);
    }

    @ExceptionHandler(IngestionAlreadyRunningException.class)
    ProblemDetail alreadyRunning(IngestionAlreadyRunningException exception) {
        return problem(HttpStatus.CONFLICT, "Ingestion already running", exception);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail invalidRequest(IllegalArgumentException exception) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid ingestion request", exception);
    }

    @ExceptionHandler(NewsSourceException.class)
    ProblemDetail providerFailure(NewsSourceException exception) {
        return problem(HttpStatus.BAD_GATEWAY, "News provider error", exception);
    }

    private ProblemDetail problem(HttpStatus status, String title, RuntimeException exception) {
        if (status.is5xxServerError()) {
            // FetchNews has already logged the stack trace if the run started.
            LOG.warn("News ingestion request failed status={} reason={}", status.value(), exception.toString());
        } else {
            LOG.debug("News ingestion request rejected status={} reason={}", status.value(), exception.getMessage());
        }
        var problem = ProblemDetail.forStatusAndDetail(status, exception.getMessage());
        problem.setTitle(title);
        return problem;
    }
}
