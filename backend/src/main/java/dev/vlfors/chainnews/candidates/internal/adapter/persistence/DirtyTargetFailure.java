package dev.vlfors.chainnews.candidates.internal.adapter.persistence;

import dev.vlfors.chainnews.candidates.internal.application.generation.CandidateSelectionInvariantException;
import org.springframework.dao.NonTransientDataAccessException;

import java.sql.SQLException;

/** A search failure is either retried or recorded as terminal. A duplicate or invariant is never retried. */
final class DirtyTargetFailure {
    static final int MAX_ATTEMPTS = 3;

    private DirtyTargetFailure() {}

    record Classified(boolean permanent, String code) {}

    static Classified classify(Throwable failure) {
        var sqlState = sqlState(failure);
        var constraint = constraint(failure);
        if (failure instanceof CandidateSelectionInvariantException invariant) {
            return new Classified(true, fit("INVARIANT:" + invariant.reason()));
        }
        if (permanent(failure) || "23505".equals(sqlState) || "23514".equals(sqlState)) {
            var name = constraint == null ? "data-integrity" : constraint;
            var state = sqlState == null ? "23505" : sqlState;
            return new Classified(true, fit(state + ":" + name));
        }
        return new Classified(false, fit(failure.getClass().getSimpleName()));
    }

    static boolean exhausted(int attemptCount, Classified classified) {
        return classified.permanent() || attemptCount + 1 >= MAX_ATTEMPTS;
    }

    private static boolean permanent(Throwable failure) {
        for (var current = failure; current != null; current = current.getCause()) {
            if (current instanceof CandidateSelectionInvariantException) return true;
            if (current instanceof NonTransientDataAccessException) return true;
        }
        return false;
    }

    private static String sqlState(Throwable failure) {
        for (var current = failure; current != null; current = current.getCause()) {
            if (current instanceof SQLException sql && sql.getSQLState() != null) return sql.getSQLState();
        }
        return null;
    }

    private static String constraint(Throwable failure) {
        for (var current = failure; current != null; current = current.getCause()) {
            if (!(current instanceof SQLException sql) || sql.getMessage() == null) continue;
            var marker = "constraint \"";
            var start = sql.getMessage().indexOf(marker);
            if (start < 0) continue;
            var from = start + marker.length();
            var end = sql.getMessage().indexOf('"', from);
            if (end > from) return sql.getMessage().substring(from, end);
        }
        return null;
    }

    private static String fit(String code) {
        if (code == null || code.isBlank()) return "UNCLASSIFIED";
        return code.length() <= 64 ? code : code.substring(0, 64);
    }
}
