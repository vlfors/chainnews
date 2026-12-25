package dev.vlfors.chainnews.llmbudget.internal.adapter.persistence;

import dev.vlfors.chainnews.llmbudget.admission.PaidCallRequest;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallStage;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallUsage;
import dev.vlfors.chainnews.llmbudget.admission.PaidRunSnapshot;
import dev.vlfors.chainnews.llmbudget.internal.application.BudgetManifest;
import dev.vlfors.chainnews.llmbudget.internal.application.BudgetRepository;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public final class JdbcPaidBudgetRepository implements BudgetRepository {
    private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000);
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final BudgetManifest manifest;
    private final ZoneId periodZone;

    public JdbcPaidBudgetRepository(
            JdbcClient jdbc, TransactionTemplate transactions, BudgetManifest manifest, ZoneId periodZone) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.transactions = Objects.requireNonNull(transactions);
        this.manifest = Objects.requireNonNull(manifest);
        this.periodZone = Objects.requireNonNull(periodZone);
    }

    @Override
    public PaidRunSnapshot start(UUID runId, String label, String actor, Instant now, BudgetManifest requested) {
        return transactions.execute(status -> {
            lockControl();
            var current = currentRunId();
            if (current != null) {
                var currentStatus = jdbc.sql("SELECT status FROM paid_budget_runs WHERE run_id=:id")
                        .param("id", current)
                        .query(String.class)
                        .single();
                if ("ACTIVE".equals(currentStatus)) throw new IllegalStateException("a paid run is already active");
            }
            var costStatus = requested.prices().isEmpty() ? "COST_UNVERIFIED" : "ESTIMATED_PROVIDER_UNAVAILABLE";
            jdbc.sql("""
                    INSERT INTO paid_budget_runs(
                        run_id,label,status,started_at,deadline_at,max_articles,max_calls,max_input_tokens,
                        max_output_tokens,max_concurrency,max_usd,usd_safety_reserve,allow_unverified_cost,
                        global_daily_enabled,cost_status)
                    VALUES (:id,:label,'ACTIVE',:started,:deadline,:articles,:calls,:input,:output,:concurrency,
                        :maxUsd,:reserve,:allowUnverified,:globalDaily,:costStatus)
                    """)
                    .param("id", runId)
                    .param("label", label)
                    .param("started", utc(now))
                    .param("deadline", utc(now.plus(requested.duration())))
                    .param("articles", requested.maxArticles())
                    .param("calls", requested.total().maxCalls())
                    .param("input", requested.total().maxInputTokens())
                    .param("output", requested.total().maxOutputTokens())
                    .param("concurrency", requested.total().maxConcurrency())
                    .param("maxUsd", requested.maxUsd(), Types.NUMERIC)
                    .param("reserve", requested.usdSafetyReserve())
                    .param("allowUnverified", requested.allowUnverifiedCost())
                    .param("globalDaily", requested.globalDailyEnabled())
                    .param("costStatus", costStatus)
                    .update();
            for (var entry : requested.stages().entrySet()) insertStage(runId, entry.getKey(), entry.getValue());
            for (var entry : requested.prices().entrySet()) insertPrice(runId, entry.getKey(), entry.getValue(), now);
            if (requested.globalDailyEnabled()) {
                lockDaily(now.atZone(periodZone).toLocalDate());
            }
            jdbc.sql("UPDATE paid_budget_control SET current_run_id=:id WHERE singleton")
                    .param("id", runId)
                    .update();
            action(runId, "START", label, actor, now);
            return snapshot(runId);
        });
    }

    @Override
    public Optional<PaidRunSnapshot> current() {
        var id = currentRunId();
        return id == null ? Optional.empty() : Optional.of(snapshot(id));
    }

    @Override
    public Optional<PaidRunSnapshot> find(UUID runId) {
        var exists = jdbc.sql("SELECT EXISTS(SELECT 1 FROM paid_budget_runs WHERE run_id=:id)")
                .param("id", runId)
                .query(Boolean.class)
                .single();
        return Boolean.TRUE.equals(exists) ? Optional.of(snapshot(runId)) : Optional.empty();
    }

    @Override
    public Optional<PaidRunSnapshot> findByLabel(String label) {
        return jdbc.sql("""
                SELECT run_id FROM paid_budget_runs WHERE label=:label ORDER BY started_at DESC LIMIT 1
                """).param("label", label).query(UUID.class).optional().map(this::snapshot);
    }

    @Override
    public PaidRunSnapshot stop(UUID runId, String reason, String actor, Instant now) {
        return transactions.execute(status -> {
            lockRun(runId);
            jdbc.sql("""
                    UPDATE paid_budget_runs SET status='STOPPED',stop_reason=COALESCE(stop_reason,:reason),
                        stopped_by=COALESCE(stopped_by,:actor),stopped_at=COALESCE(stopped_at,:at)
                    WHERE run_id=:id AND status <> 'CLOSED'
                    """)
                    .param("id", runId)
                    .param("reason", reason)
                    .param("actor", actor)
                    .param("at", utc(now))
                    .update();
            action(runId, "STOP", reason, actor, now);
            return snapshot(runId);
        });
    }

    @Override
    public PaidRunSnapshot resume(UUID runId, String actor, Instant now) {
        return transactions.execute(status -> {
            lockControl();
            var run = lockRun(runId);
            if (!"STOPPED".equals(run.status())) throw new IllegalStateException("only a stopped run can resume");
            if (!manifest.usdOnlyMode() && !now.isBefore(run.deadlineAt())) {
                throw new IllegalStateException("run deadline has passed");
            }
            var current = currentRunId();
            if (current != null && !current.equals(runId)) {
                var active = jdbc.sql("SELECT status FROM paid_budget_runs WHERE run_id=:id")
                        .param("id", current)
                        .query(String.class)
                        .single();
                if ("ACTIVE".equals(active)) throw new IllegalStateException("another paid run is active");
            }
            jdbc.sql("""
                    UPDATE paid_budget_runs SET status='ACTIVE',stop_reason=NULL,stopped_by=NULL,stopped_at=NULL
                    WHERE run_id=:id
                    """).param("id", runId).update();
            jdbc.sql("UPDATE paid_budget_control SET current_run_id=:id WHERE singleton")
                    .param("id", runId)
                    .update();
            action(runId, "RESUME", null, actor, now);
            return snapshot(runId);
        });
    }

    @Override
    public PaidRunSnapshot close(UUID runId, String actor, Instant now) {
        return transactions.execute(status -> {
            lockControl();
            lockRun(runId);
            jdbc.sql("UPDATE paid_budget_runs SET status='CLOSED',finished_at=:at WHERE run_id=:id")
                    .param("id", runId)
                    .param("at", utc(now))
                    .update();
            jdbc.sql("UPDATE paid_budget_control SET current_run_id=NULL WHERE singleton AND current_run_id=:id")
                    .param("id", runId)
                    .update();
            action(runId, "CLOSE", null, actor, now);
            return snapshot(runId);
        });
    }

    @Override
    public PaidRunSnapshot reconcile(
            UUID runId,
            BigDecimal providerUsd,
            String actor,
            Instant now,
            BigDecimal absoluteTolerance,
            BigDecimal relativeTolerance) {
        return transactions.execute(status -> {
            var run = lockRun(runId);
            var next = "COST_UNVERIFIED";
            if (!"COST_UNVERIFIED".equals(run.costStatus())) {
                var delta = run.settledUsd().subtract(providerUsd).abs();
                var allowed = absoluteTolerance.max(providerUsd.multiply(relativeTolerance));
                next = delta.compareTo(allowed) <= 0 ? "VERIFIED" : "PROVIDER_MISMATCH";
            }
            var difference = run.settledUsd().subtract(providerUsd).abs();
            BigDecimal differencePercent = providerUsd.signum() == 0
                    ? difference.signum() == 0 ? BigDecimal.ZERO : null
                    : difference.divide(providerUsd, 8, RoundingMode.HALF_UP).multiply(BigDecimal.valueOf(100));
            jdbc.sql("""
                    UPDATE paid_budget_runs SET cost_status=:cost,provider_usd=:providerUsd,
                        reconciliation_difference_usd=:difference,
                        reconciliation_difference_percent=:differencePercent,reconciled_at=:at
                    WHERE run_id=:id
                    """)
                    .param("id", runId)
                    .param("cost", next)
                    .param("providerUsd", providerUsd)
                    .param("difference", difference)
                    .param("differencePercent", differencePercent, Types.NUMERIC)
                    .param("at", utc(now))
                    .update();
            if ("PROVIDER_MISMATCH".equals(next) && "ACTIVE".equals(run.status())) {
                stopLocked(runId, "PROVIDER_MISMATCH", "RECONCILIATION", now);
            }
            action(runId, "RECONCILE", "providerUsd=" + providerUsd.toPlainString(), actor, now);
            return snapshot(runId);
        });
    }

    @Override
    public Decision registerArticle(String articleWorkId, Instant now) {
        return transactions.execute(status -> {
            var run = currentLocked();
            if (run == null) return Decision.block("NO_ACTIVE_PAID_RUN");
            var active = active(run, now);
            if (!active.allowed()) return active;
            var inserted = jdbc.sql("""
                    INSERT INTO paid_budget_articles(run_id,work_id,admitted_at) VALUES (:run,:work,:at)
                    ON CONFLICT (run_id,work_id) DO NOTHING
                    """)
                    .param("run", run.runId())
                    .param("work", articleWorkId)
                    .param("at", utc(now))
                    .update();
            if (inserted == 0) return Decision.allow();
            if (!manifest.usdOnlyMode() && run.articleCount() >= run.maxArticles()) {
                jdbc.sql("DELETE FROM paid_budget_articles WHERE run_id=:run AND work_id=:work")
                        .param("run", run.runId())
                        .param("work", articleWorkId)
                        .update();
                stopLocked(run.runId(), "ARTICLE_LIMIT", "AUTOMATIC", now);
                return Decision.block("ARTICLE_LIMIT");
            }
            jdbc.sql("UPDATE paid_budget_runs SET article_count=article_count+1 WHERE run_id=:run")
                    .param("run", run.runId())
                    .update();
            return Decision.allow();
        });
    }

    @Override
    public Reservation reserve(PaidCallRequest request, Instant now, LocalDate globalPeriod) {
        return transactions.execute(status -> {
            var run = currentLocked();
            if (run == null) return Reservation.block("NO_ACTIVE_PAID_RUN");
            var active = active(run, now);
            if (!active.allowed()) return Reservation.block(active.reason());
            var existing = findAttempt(run.runId(), request);
            if (existing != null && !"RESERVED".equals(existing.state())) {
                return Reservation.block("ATTEMPT_" + existing.state());
            }
            var stage = lockStage(run.runId(), request.stage());
            var maximumOutputTokens = stage.maxOutputTokensPerCall();
            if (existing != null) {
                return Reservation.allow(existing.attemptId(), maximumOutputTokens);
            }
            var inputReserve = manifest.tokenReservationsEnabled() ? request.reservedInputTokens() : 0L;
            var outputReserve = manifest.tokenReservationsEnabled() ? maximumOutputTokens : 0L;
            var price = price(run.runId(), request.provider(), request.model());
            BigDecimal reservedUsd = null;
            if (price == null) {
                jdbc.sql("UPDATE paid_budget_runs SET cost_status='COST_UNVERIFIED' WHERE run_id=:run")
                        .param("run", run.runId())
                        .update();
                if (run.maxUsd() != null && !run.allowUnverifiedCost()) {
                    stopLocked(run.runId(), "COST_UNVERIFIED", "AUTOMATIC", now);
                    return Reservation.block("COST_UNVERIFIED");
                }
            } else {
                // Keep the monetary fence conservative even when alpha tests disable token pre-reservations.
                reservedUsd = reservedEstimate(request.reservedInputTokens(), maximumOutputTokens, price);
            }
            if (!manifest.usdOnlyMode()) {
                var totalDecision = capacity(
                        "RUN",
                        run.admittedCalls(),
                        run.maxCalls(),
                        run.settledInputTokens() + run.reservedInputTokens(),
                        inputReserve,
                        run.maxInputTokens(),
                        run.settledOutputTokens() + run.reservedOutputTokens(),
                        outputReserve,
                        run.maxOutputTokens());
                if (!totalDecision.allowed()) {
                    stopLocked(run.runId(), totalDecision.reason(), "AUTOMATIC", now);
                    return Reservation.block(totalDecision.reason());
                }
                var stageDecision = capacity(
                        "STAGE_" + request.stage().name(),
                        stage.admittedCalls(),
                        stage.maxCalls(),
                        stage.settledInputTokens() + stage.reservedInputTokens(),
                        inputReserve,
                        stage.maxInputTokens(),
                        stage.settledOutputTokens() + stage.reservedOutputTokens(),
                        outputReserve,
                        stage.maxOutputTokens());
                if (!stageDecision.allowed()) return Reservation.block(stageDecision.reason());
            }
            if (run.maxUsd() != null && reservedUsd != null) {
                var stopAt = run.maxUsd().subtract(run.usdSafetyReserve());
                if (run.settledUsd().add(run.reservedUsd()).add(reservedUsd).compareTo(stopAt) > 0) {
                    stopLocked(run.runId(), "USD_LIMIT", "AUTOMATIC", now);
                    return Reservation.block("USD_LIMIT");
                }
            }
            DailyRow daily = null;
            if (!manifest.usdOnlyMode() && run.globalDailyEnabled()) {
                daily = lockDaily(globalPeriod);
                var dailyDecision = capacity(
                        "GLOBAL_DAILY",
                        daily.admittedCalls(),
                        daily.maxCalls(),
                        daily.settledInputTokens() + daily.reservedInputTokens(),
                        inputReserve,
                        daily.maxInputTokens(),
                        daily.settledOutputTokens() + daily.reservedOutputTokens(),
                        outputReserve,
                        daily.maxOutputTokens());
                if (!dailyDecision.allowed()) {
                    stopLocked(run.runId(), dailyDecision.reason(), "AUTOMATIC", now);
                    return Reservation.block(dailyDecision.reason());
                }
            }
            var attemptId = UUID.randomUUID();
            jdbc.sql("""
                    INSERT INTO paid_budget_attempts(
                        attempt_id,run_id,stage,work_id,semantic_attempt,provider_attempt,kind,provider,
                        provider_model,state,reserved_input_tokens,reserved_output_tokens,reserved_usd,
                        global_period_date,reserved_at,reservation_expires_at)
                    VALUES (:id,:run,:stage,:work,:semantic,:providerAttempt,:kind,:provider,:model,'RESERVED',
                        :input,:output,:usd,:period,:at,:expires)
                    """)
                    .param("id", attemptId)
                    .param("run", run.runId())
                    .param("stage", request.stage().name())
                    .param("work", request.workId())
                    .param("semantic", request.semanticAttempt())
                    .param("providerAttempt", request.providerAttempt())
                    .param("kind", request.kind())
                    .param("provider", request.provider())
                    .param("model", request.model())
                    .param("input", inputReserve)
                    .param("output", outputReserve)
                    .param("usd", reservedUsd, Types.NUMERIC)
                    .param("period", run.globalDailyEnabled() ? globalPeriod : null, Types.DATE)
                    .param("at", utc(now))
                    .param("expires", utc(now.plus(manifest.reservationLease())))
                    .update();
            addReservation("paid_budget_runs", "run_id", run.runId(), inputReserve, outputReserve, reservedUsd);
            addReservation(
                    "paid_budget_stage_usage",
                    "run_id",
                    run.runId(),
                    request.stage().name(),
                    inputReserve,
                    outputReserve,
                    reservedUsd);
            if (daily != null) addDailyReservation(globalPeriod, inputReserve, outputReserve);
            return Reservation.allow(attemptId, maximumOutputTokens);
        });
    }

    @Override
    public Decision dispatch(UUID attemptId, Instant now) {
        return transactions.execute(status -> {
            var attempt = lockAttempt(attemptId);
            if (!"RESERVED".equals(attempt.state())) return Decision.block("ATTEMPT_" + attempt.state());
            var run = lockRun(attempt.runId());
            var active = active(run, now);
            if (!active.allowed()) return active;
            var stage = lockStage(run.runId(), PaidCallStage.valueOf(attempt.stage()));
            if (!manifest.usdOnlyMode() && run.inflightCalls() >= run.maxConcurrency()) {
                return Decision.block("RUN_CONCURRENCY_LIMIT");
            }
            if (!manifest.usdOnlyMode() && stage.inflightCalls() >= stage.maxConcurrency()) {
                return Decision.block("STAGE_" + attempt.stage() + "_CONCURRENCY_LIMIT");
            }
            DailyRow daily = null;
            if (!manifest.usdOnlyMode() && attempt.globalPeriodDate() != null) {
                daily = lockDaily(attempt.globalPeriodDate());
                if (daily.inflightCalls() >= daily.maxConcurrency()) {
                    return Decision.block("GLOBAL_DAILY_CONCURRENCY_LIMIT");
                }
            }
            jdbc.sql("""
                    UPDATE paid_budget_attempts SET state='DISPATCHED',dispatched_at=:at,
                        reservation_expires_at=:expires WHERE attempt_id=:id
                    """)
                    .param("id", attemptId)
                    .param("at", utc(now))
                    .param("expires", utc(now.plus(manifest.reservationLease())))
                    .update();
            changeInflight(run.runId(), attempt.stage(), attempt.globalPeriodDate(), 1);
            return Decision.allow();
        });
    }

    @Override
    public void settle(UUID attemptId, PaidCallUsage usage, Instant now) {
        transactions.executeWithoutResult(status -> {
            var attempt = lockAttempt(attemptId);
            if ("SETTLED".equals(attempt.state())) return;
            if (!"DISPATCHED".equals(attempt.state())) {
                throw new IllegalStateException("only a dispatched attempt can settle");
            }
            var run = lockRun(attempt.runId());
            var stage = lockStage(run.runId(), PaidCallStage.valueOf(attempt.stage()));
            if (attempt.globalPeriodDate() != null) lockDaily(attempt.globalPeriodDate());
            var complete = usage != null && usage.complete();
            BigDecimal estimatedUsd = null;
            if (complete) {
                var price = price(run.runId(), attempt.provider(), attempt.model());
                if (price != null)
                    estimatedUsd =
                            estimate(usage.inputTokens(), usage.outputTokens(), usage.cachedInputTokens(), price);
            }
            jdbc.sql("""
                    UPDATE paid_budget_attempts SET state='SETTLED',actual_input_tokens=:input,
                        actual_output_tokens=:output,cached_input_tokens=:cached,
                        provider_request_id=:providerRequestId,estimated_usd=:usd,
                        settled_at=:at WHERE attempt_id=:id
                    """)
                    .param("id", attemptId)
                    .param("input", complete ? usage.inputTokens() : null, Types.BIGINT)
                    .param("output", complete ? usage.outputTokens() : null, Types.BIGINT)
                    .param("cached", complete ? usage.cachedInputTokens() : null, Types.BIGINT)
                    .param("providerRequestId", usage == null ? null : usage.providerRequestId(), Types.VARCHAR)
                    .param("usd", estimatedUsd, Types.NUMERIC)
                    .param("at", utc(now))
                    .update();
            if (complete) {
                settleCounters(run.runId(), attempt, usage, estimatedUsd);
                var inputExposure = run.settledInputTokens()
                        + run.reservedInputTokens()
                        - attempt.reservedInputTokens()
                        + usage.inputTokens();
                var outputExposure = run.settledOutputTokens()
                        + run.reservedOutputTokens()
                        - attempt.reservedOutputTokens()
                        + usage.outputTokens();
                if (!manifest.usdOnlyMode()
                        && manifest.tokenReservationsEnabled()
                        && (usage.inputTokens() > attempt.reservedInputTokens()
                                || usage.outputTokens() > attempt.reservedOutputTokens())) {
                    stopLocked(run.runId(), "PROVIDER_USAGE_RESERVATION_OVERRUN", "AUTOMATIC", now);
                } else if (!manifest.usdOnlyMode()
                        && (inputExposure > run.maxInputTokens() || outputExposure > run.maxOutputTokens())) {
                    stopLocked(run.runId(), "TOKEN_LIMIT_OVERRUN", "AUTOMATIC", now);
                } else if (run.maxUsd() != null
                        && estimatedUsd != null
                        && run.settledUsd()
                                        .add(run.reservedUsd())
                                        .subtract(zero(attempt.reservedUsd()))
                                        .add(estimatedUsd)
                                        .compareTo(run.maxUsd().subtract(run.usdSafetyReserve()))
                                > 0) {
                    stopLocked(run.runId(), "USD_LIMIT_OVERRUN", "AUTOMATIC", now);
                } else if (!manifest.usdOnlyMode()
                        && (stage.settledInputTokens()
                                                + stage.reservedInputTokens()
                                                - attempt.reservedInputTokens()
                                                + usage.inputTokens()
                                        > stage.maxInputTokens()
                                || stage.settledOutputTokens()
                                                + stage.reservedOutputTokens()
                                                - attempt.reservedOutputTokens()
                                                + usage.outputTokens()
                                        > stage.maxOutputTokens())) {
                    stopLocked(run.runId(), "STAGE_" + attempt.stage() + "_TOKEN_LIMIT_OVERRUN", "AUTOMATIC", now);
                } else if (attempt.globalPeriodDate() != null) {
                    var daily = lockDaily(attempt.globalPeriodDate());
                    if (daily.settledInputTokens()
                                            + daily.reservedInputTokens()
                                            - attempt.reservedInputTokens()
                                            + usage.inputTokens()
                                    > daily.maxInputTokens()
                            || daily.settledOutputTokens()
                                            + daily.reservedOutputTokens()
                                            - attempt.reservedOutputTokens()
                                            + usage.outputTokens()
                                    > daily.maxOutputTokens()) {
                        stopLocked(run.runId(), "GLOBAL_DAILY_TOKEN_LIMIT_OVERRUN", "AUTOMATIC", now);
                    }
                }
            } else {
                settleUnknownUsage(run.runId(), attempt);
                jdbc.sql("UPDATE paid_budget_runs SET cost_status='COST_UNVERIFIED' WHERE run_id=:run")
                        .param("run", run.runId())
                        .update();
                stopLocked(run.runId(), "PROVIDER_TOKEN_USAGE_UNAVAILABLE", "AUTOMATIC", now);
            }
        });
    }

    @Override
    public void outcomeUnknown(UUID attemptId, String failureCode, Instant now) {
        transactions.executeWithoutResult(status -> {
            var attempt = lockAttempt(attemptId);
            if ("OUTCOME_UNKNOWN".equals(attempt.state())) return;
            if (!"DISPATCHED".equals(attempt.state())) return;
            lockRun(attempt.runId());
            lockStage(attempt.runId(), PaidCallStage.valueOf(attempt.stage()));
            if (attempt.globalPeriodDate() != null) lockDaily(attempt.globalPeriodDate());
            jdbc.sql("""
                    UPDATE paid_budget_attempts SET state='OUTCOME_UNKNOWN',failure_code=:failure,settled_at=:at
                    WHERE attempt_id=:id
                    """)
                    .param("id", attemptId)
                    .param("failure", failureCode)
                    .param("at", utc(now))
                    .update();
            jdbc.sql("UPDATE paid_budget_runs SET cost_status='COST_UNVERIFIED' WHERE run_id=:run")
                    .param("run", attempt.runId())
                    .update();
            changeInflight(attempt.runId(), attempt.stage(), attempt.globalPeriodDate(), -1);
        });
    }

    @Override
    public int recoverExpired(Instant now, int limit) {
        var ids = jdbc.sql("""
                SELECT attempt_id FROM paid_budget_attempts
                WHERE state IN ('RESERVED','DISPATCHED') AND reservation_expires_at < :now
                ORDER BY reservation_expires_at LIMIT :limit
                """)
                .param("now", utc(now))
                .param("limit", limit)
                .query(UUID.class)
                .list();
        var recovered = 0;
        for (var id : ids) {
            var changed = transactions.execute(status -> recoverOne(id, now));
            if (Boolean.TRUE.equals(changed)) recovered++;
        }
        return recovered;
    }

    private boolean recoverOne(UUID id, Instant now) {
        var attempt = lockAttempt(id);
        if (!attempt.reservationExpiresAt().isBefore(now)) return false;
        lockRun(attempt.runId());
        lockStage(attempt.runId(), PaidCallStage.valueOf(attempt.stage()));
        if (attempt.globalPeriodDate() != null) lockDaily(attempt.globalPeriodDate());
        if ("RESERVED".equals(attempt.state())) {
            jdbc.sql("""
                    UPDATE paid_budget_attempts SET state='CANCELLED_BEFORE_DISPATCH',failure_code='RESERVATION_EXPIRED',
                        settled_at=:at WHERE attempt_id=:id
                    """).param("id", id).param("at", utc(now)).update();
            releaseReservation(attempt);
            return true;
        }
        if ("DISPATCHED".equals(attempt.state())) {
            jdbc.sql("""
                    UPDATE paid_budget_attempts SET state='OUTCOME_UNKNOWN',failure_code='DISPATCH_LEASE_EXPIRED',
                        settled_at=:at WHERE attempt_id=:id
                    """).param("id", id).param("at", utc(now)).update();
            jdbc.sql("UPDATE paid_budget_runs SET cost_status='COST_UNVERIFIED' WHERE run_id=:run")
                    .param("run", attempt.runId())
                    .update();
            changeInflight(attempt.runId(), attempt.stage(), attempt.globalPeriodDate(), -1);
            return true;
        }
        return false;
    }

    private Decision active(RunRow run, Instant now) {
        if (!"ACTIVE".equals(run.status())) {
            return Decision.block(run.stopReason() == null ? "RUN_" + run.status() : run.stopReason());
        }
        if (!manifest.usdOnlyMode() && !now.isBefore(run.deadlineAt())) {
            stopLocked(run.runId(), "DEADLINE", "AUTOMATIC", now);
            return Decision.block("DEADLINE");
        }
        return Decision.allow();
    }

    private Decision capacity(
            String prefix,
            long calls,
            long maxCalls,
            long input,
            long addInput,
            long maxInput,
            long output,
            long addOutput,
            long maxOutput) {
        if (wouldExceed(calls, 1, maxCalls)) return Decision.block(prefix + "_CALL_LIMIT");
        if (wouldExceed(input, addInput, maxInput)) return Decision.block(prefix + "_INPUT_TOKEN_LIMIT");
        if (wouldExceed(output, addOutput, maxOutput)) return Decision.block(prefix + "_OUTPUT_TOKEN_LIMIT");
        return Decision.allow();
    }

    private static boolean wouldExceed(long current, long addition, long maximum) {
        return addition > maximum || current > maximum - addition;
    }

    private void addReservation(String table, String key, UUID runId, long input, long output, BigDecimal usd) {
        if (!"paid_budget_runs".equals(table)) throw new IllegalArgumentException("unsupported table");
        jdbc.sql("""
                UPDATE paid_budget_runs SET admitted_calls=admitted_calls+1,
                    reserved_input_tokens=reserved_input_tokens+:input,
                    reserved_output_tokens=reserved_output_tokens+:output,
                    reserved_usd=reserved_usd+:usd WHERE run_id=:run
                """)
                .param("run", runId)
                .param("input", input)
                .param("output", output)
                .param("usd", usd == null ? BigDecimal.ZERO : usd)
                .update();
    }

    private void addReservation(
            String table, String key, UUID runId, String stage, long input, long output, BigDecimal usd) {
        if (!"paid_budget_stage_usage".equals(table)) throw new IllegalArgumentException("unsupported table");
        jdbc.sql("""
                UPDATE paid_budget_stage_usage SET admitted_calls=admitted_calls+1,
                    reserved_input_tokens=reserved_input_tokens+:input,
                    reserved_output_tokens=reserved_output_tokens+:output,
                    reserved_usd=reserved_usd+:usd
                WHERE run_id=:run AND stage=:stage
                """)
                .param("run", runId)
                .param("stage", stage)
                .param("input", input)
                .param("output", output)
                .param("usd", zero(usd))
                .update();
    }

    private void addDailyReservation(LocalDate period, long input, long output) {
        jdbc.sql("""
                UPDATE paid_budget_daily_usage SET admitted_calls=admitted_calls+1,
                    reserved_input_tokens=reserved_input_tokens+:input,
                    reserved_output_tokens=reserved_output_tokens+:output WHERE period_date=:period
                """)
                .param("period", period)
                .param("input", input)
                .param("output", output)
                .update();
    }

    private void settleCounters(UUID runId, AttemptRow attempt, PaidCallUsage usage, BigDecimal estimatedUsd) {
        jdbc.sql("""
                UPDATE paid_budget_runs SET settled_calls=settled_calls+1,inflight_calls=inflight_calls-1,
                    reserved_input_tokens=reserved_input_tokens-:reservedInput,
                    reserved_output_tokens=reserved_output_tokens-:reservedOutput,
                    settled_input_tokens=settled_input_tokens+:input,
                    settled_output_tokens=settled_output_tokens+:output,
                    reserved_usd=reserved_usd-:reservedUsd,settled_usd=settled_usd+:settledUsd
                WHERE run_id=:run
                """)
                .param("run", runId)
                .param("reservedInput", attempt.reservedInputTokens())
                .param("reservedOutput", attempt.reservedOutputTokens())
                .param("input", usage.inputTokens())
                .param("output", usage.outputTokens())
                .param("reservedUsd", zero(attempt.reservedUsd()))
                .param("settledUsd", zero(estimatedUsd))
                .update();
        jdbc.sql("""
                UPDATE paid_budget_stage_usage SET settled_calls=settled_calls+1,inflight_calls=inflight_calls-1,
                    reserved_input_tokens=reserved_input_tokens-:reservedInput,
                    reserved_output_tokens=reserved_output_tokens-:reservedOutput,
                    settled_input_tokens=settled_input_tokens+:input,
                    settled_output_tokens=settled_output_tokens+:output,
                    reserved_usd=reserved_usd-:reservedUsd,settled_usd=settled_usd+:settledUsd
                WHERE run_id=:run AND stage=:stage
                """)
                .param("run", runId)
                .param("stage", attempt.stage())
                .param("reservedInput", attempt.reservedInputTokens())
                .param("reservedOutput", attempt.reservedOutputTokens())
                .param("input", usage.inputTokens())
                .param("output", usage.outputTokens())
                .param("reservedUsd", zero(attempt.reservedUsd()))
                .param("settledUsd", zero(estimatedUsd))
                .update();
        if (attempt.globalPeriodDate() != null) {
            jdbc.sql("""
                    UPDATE paid_budget_daily_usage SET settled_calls=settled_calls+1,inflight_calls=inflight_calls-1,
                        reserved_input_tokens=reserved_input_tokens-:reservedInput,
                        reserved_output_tokens=reserved_output_tokens-:reservedOutput,
                        settled_input_tokens=settled_input_tokens+:input,
                        settled_output_tokens=settled_output_tokens+:output WHERE period_date=:period
                    """)
                    .param("period", attempt.globalPeriodDate())
                    .param("reservedInput", attempt.reservedInputTokens())
                    .param("reservedOutput", attempt.reservedOutputTokens())
                    .param("input", usage.inputTokens())
                    .param("output", usage.outputTokens())
                    .update();
        }
    }

    private void settleUnknownUsage(UUID runId, AttemptRow attempt) {
        jdbc.sql(
                        "UPDATE paid_budget_runs SET settled_calls=settled_calls+1,inflight_calls=inflight_calls-1 WHERE run_id=:run")
                .param("run", runId)
                .update();
        jdbc.sql("""
                UPDATE paid_budget_stage_usage SET settled_calls=settled_calls+1,inflight_calls=inflight_calls-1
                WHERE run_id=:run AND stage=:stage
                """).param("run", runId).param("stage", attempt.stage()).update();
        if (attempt.globalPeriodDate() != null) {
            jdbc.sql("""
                    UPDATE paid_budget_daily_usage SET settled_calls=settled_calls+1,inflight_calls=inflight_calls-1
                    WHERE period_date=:period
                    """).param("period", attempt.globalPeriodDate()).update();
        }
    }

    private void releaseReservation(AttemptRow attempt) {
        jdbc.sql("""
                UPDATE paid_budget_runs SET admitted_calls=admitted_calls-1,
                    reserved_input_tokens=reserved_input_tokens-:input,
                    reserved_output_tokens=reserved_output_tokens-:output,
                    reserved_usd=reserved_usd-:usd WHERE run_id=:run
                """)
                .param("run", attempt.runId())
                .param("input", attempt.reservedInputTokens())
                .param("output", attempt.reservedOutputTokens())
                .param("usd", zero(attempt.reservedUsd()))
                .update();
        jdbc.sql("""
                UPDATE paid_budget_stage_usage SET admitted_calls=admitted_calls-1,
                    reserved_input_tokens=reserved_input_tokens-:input,
                    reserved_output_tokens=reserved_output_tokens-:output,
                    reserved_usd=reserved_usd-:usd WHERE run_id=:run AND stage=:stage
                """)
                .param("run", attempt.runId())
                .param("stage", attempt.stage())
                .param("input", attempt.reservedInputTokens())
                .param("output", attempt.reservedOutputTokens())
                .param("usd", zero(attempt.reservedUsd()))
                .update();
        if (attempt.globalPeriodDate() != null) {
            jdbc.sql("""
                    UPDATE paid_budget_daily_usage SET admitted_calls=admitted_calls-1,
                        reserved_input_tokens=reserved_input_tokens-:input,
                        reserved_output_tokens=reserved_output_tokens-:output WHERE period_date=:period
                    """)
                    .param("period", attempt.globalPeriodDate())
                    .param("input", attempt.reservedInputTokens())
                    .param("output", attempt.reservedOutputTokens())
                    .update();
        }
    }

    private void changeInflight(UUID runId, String stage, LocalDate period, int delta) {
        jdbc.sql("UPDATE paid_budget_runs SET inflight_calls=inflight_calls+:delta WHERE run_id=:run")
                .param("run", runId)
                .param("delta", delta)
                .update();
        jdbc.sql("""
                UPDATE paid_budget_stage_usage SET inflight_calls=inflight_calls+:delta
                WHERE run_id=:run AND stage=:stage
                """)
                .param("run", runId)
                .param("stage", stage)
                .param("delta", delta)
                .update();
        if (period != null)
            jdbc.sql("""
                UPDATE paid_budget_daily_usage SET inflight_calls=inflight_calls+:delta WHERE period_date=:period
                """).param("period", period).param("delta", delta).update();
    }

    private DailyRow lockDaily(LocalDate period) {
        var limits = manifest.globalDaily();
        jdbc.sql("""
                INSERT INTO paid_budget_daily_usage(period_date,zone_id,max_calls,max_input_tokens,
                    max_output_tokens,max_concurrency) VALUES (:period,:zone,:calls,:input,:output,:concurrency)
                ON CONFLICT (period_date) DO NOTHING
                """)
                .param("period", period)
                .param("zone", periodZone.getId())
                .param("calls", limits.maxCalls())
                .param("input", limits.maxInputTokens())
                .param("output", limits.maxOutputTokens())
                .param("concurrency", limits.maxConcurrency())
                .update();
        return jdbc.sql("""
                SELECT * FROM paid_budget_daily_usage WHERE period_date=:period FOR UPDATE
                """)
                .param("period", period)
                .query((row, n) -> new DailyRow(
                        row.getLong("max_calls"),
                        row.getLong("max_input_tokens"),
                        row.getLong("max_output_tokens"),
                        row.getLong("max_concurrency"),
                        row.getLong("admitted_calls"),
                        row.getLong("settled_input_tokens"),
                        row.getLong("reserved_input_tokens"),
                        row.getLong("settled_output_tokens"),
                        row.getLong("reserved_output_tokens"),
                        row.getLong("inflight_calls")))
                .single();
    }

    private PriceRow price(UUID runId, String provider, String model) {
        return jdbc.sql("""
                SELECT input_per_million,output_per_million,cached_input_per_million FROM paid_budget_prices
                WHERE run_id=:run AND provider=:provider AND model=:model
                """)
                .param("run", runId)
                .param("provider", provider)
                .param("model", model)
                .query((row, n) -> new PriceRow(
                        row.getBigDecimal("input_per_million"),
                        row.getBigDecimal("output_per_million"),
                        row.getBigDecimal("cached_input_per_million")))
                .optional()
                .orElse(null);
    }

    private static BigDecimal estimate(long input, long output, long cached, PriceRow price) {
        var cachedTokens = Math.min(input, cached);
        var uncached = input - cachedTokens;
        return tokenCost(uncached, price.input())
                .add(tokenCost(cachedTokens, price.cached()))
                .add(tokenCost(output, price.output()))
                .setScale(8, RoundingMode.CEILING);
    }

    private static BigDecimal reservedEstimate(long input, long output, PriceRow price) {
        var conservativeInputRate = price.input().max(price.cached());
        return tokenCost(input, conservativeInputRate)
                .add(tokenCost(output, price.output()))
                .setScale(8, RoundingMode.CEILING);
    }

    private static BigDecimal tokenCost(long tokens, BigDecimal rate) {
        return BigDecimal.valueOf(tokens).multiply(rate).divide(MILLION, 12, RoundingMode.CEILING);
    }

    private void insertStage(UUID runId, PaidCallStage stage, BudgetManifest.Limits limits) {
        jdbc.sql("""
                INSERT INTO paid_budget_stage_usage(run_id,stage,max_calls,max_input_tokens,max_output_tokens,
                    max_concurrency,max_output_tokens_per_call)
                VALUES (:run,:stage,:calls,:input,:output,:concurrency,:perCall)
                """)
                .param("run", runId)
                .param("stage", stage.name())
                .param("calls", limits.maxCalls())
                .param("input", limits.maxInputTokens())
                .param("output", limits.maxOutputTokens())
                .param("concurrency", limits.maxConcurrency())
                .param("perCall", limits.maxOutputTokensPerCall())
                .update();
    }

    private void insertPrice(UUID runId, BudgetManifest.PriceKey key, BudgetManifest.Price price, Instant observedAt) {
        jdbc.sql("""
                INSERT INTO paid_budget_prices(run_id,provider,model,currency,source,observed_at,
                    input_per_million,output_per_million,cached_input_per_million)
                VALUES (:run,:provider,:model,'USD','CONFIGURATION',:observedAt,:input,:output,:cached)
                """)
                .param("run", runId)
                .param("provider", key.provider())
                .param("model", key.model())
                .param("observedAt", utc(observedAt))
                .param("input", price.inputPerMillion())
                .param("output", price.outputPerMillion())
                .param("cached", price.cachedInputPerMillion())
                .update();
    }

    private RunRow currentLocked() {
        lockControl();
        var id = currentRunId();
        return id == null ? null : lockRun(id);
    }

    private UUID currentRunId() {
        return jdbc.sql("SELECT current_run_id FROM paid_budget_control WHERE singleton")
                .query(UUID.class)
                .optional()
                .orElse(null);
    }

    private void lockControl() {
        jdbc.sql("SELECT singleton FROM paid_budget_control WHERE singleton FOR UPDATE")
                .query(Boolean.class)
                .single();
    }

    private RunRow lockRun(UUID runId) {
        return jdbc.sql("SELECT * FROM paid_budget_runs WHERE run_id=:id FOR UPDATE")
                .param("id", runId)
                .query((row, n) -> runRow(row))
                .single();
    }

    private StageRow lockStage(UUID runId, PaidCallStage stage) {
        return jdbc.sql("""
                SELECT * FROM paid_budget_stage_usage WHERE run_id=:run AND stage=:stage FOR UPDATE
                """)
                .param("run", runId)
                .param("stage", stage.name())
                .query((row, n) -> new StageRow(
                        row.getLong("max_calls"),
                        row.getLong("max_input_tokens"),
                        row.getLong("max_output_tokens"),
                        row.getLong("max_concurrency"),
                        row.getInt("max_output_tokens_per_call"),
                        row.getLong("admitted_calls"),
                        row.getLong("settled_input_tokens"),
                        row.getLong("reserved_input_tokens"),
                        row.getLong("settled_output_tokens"),
                        row.getLong("reserved_output_tokens"),
                        row.getLong("inflight_calls")))
                .single();
    }

    private AttemptRow lockAttempt(UUID attemptId) {
        return jdbc.sql("SELECT * FROM paid_budget_attempts WHERE attempt_id=:id FOR UPDATE")
                .param("id", attemptId)
                .query((row, n) -> attemptRow(row))
                .single();
    }

    private AttemptRow findAttempt(UUID runId, PaidCallRequest request) {
        return jdbc.sql("""
                SELECT * FROM paid_budget_attempts WHERE run_id=:run AND stage=:stage AND work_id=:work
                    AND semantic_attempt=:semantic AND provider_attempt=:providerAttempt AND kind=:kind
                """)
                .param("run", runId)
                .param("stage", request.stage().name())
                .param("work", request.workId())
                .param("semantic", request.semanticAttempt())
                .param("providerAttempt", request.providerAttempt())
                .param("kind", request.kind())
                .query((row, n) -> attemptRow(row))
                .optional()
                .orElse(null);
    }

    private PaidRunSnapshot snapshot(UUID runId) {
        var run = jdbc.sql("SELECT * FROM paid_budget_runs WHERE run_id=:id")
                .param("id", runId)
                .query((row, n) -> runRow(row))
                .single();
        var stages = new LinkedHashMap<String, PaidRunSnapshot.StageUsage>();
        jdbc.sql("SELECT * FROM paid_budget_stage_usage WHERE run_id=:id ORDER BY stage")
                .param("id", runId)
                .query((row, n) -> Map.entry(
                        row.getString("stage"),
                        new PaidRunSnapshot.StageUsage(
                                row.getLong("max_calls"),
                                row.getLong("max_input_tokens"),
                                row.getLong("max_output_tokens"),
                                row.getLong("max_concurrency"),
                                row.getInt("max_output_tokens_per_call"),
                                row.getLong("admitted_calls"),
                                row.getLong("settled_calls"),
                                row.getLong("reserved_input_tokens"),
                                row.getLong("reserved_output_tokens"),
                                row.getLong("settled_input_tokens"),
                                row.getLong("settled_output_tokens"),
                                row.getLong("inflight_calls"),
                                row.getBigDecimal("reserved_usd"),
                                row.getBigDecimal("settled_usd"))))
                .list()
                .forEach(entry -> stages.put(entry.getKey(), entry.getValue()));
        var prices = new LinkedHashMap<String, PaidRunSnapshot.PriceSnapshot>();
        jdbc.sql("SELECT * FROM paid_budget_prices WHERE run_id=:id ORDER BY provider,model")
                .param("id", runId)
                .query((row, n) -> Map.entry(
                        row.getString("provider") + "/" + row.getString("model"),
                        new PaidRunSnapshot.PriceSnapshot(
                                row.getString("currency"),
                                row.getString("source"),
                                row.getObject("observed_at", OffsetDateTime.class)
                                        .toInstant(),
                                row.getBigDecimal("input_per_million"),
                                row.getBigDecimal("output_per_million"),
                                row.getBigDecimal("cached_input_per_million"))))
                .list()
                .forEach(entry -> prices.put(entry.getKey(), entry.getValue()));
        return new PaidRunSnapshot(
                run.runId(),
                run.label(),
                run.status(),
                run.startedAt(),
                run.deadlineAt(),
                run.stoppedAt(),
                run.stoppedBy(),
                run.maxArticles(),
                run.articleCount(),
                run.maxCalls(),
                run.admittedCalls(),
                run.settledCalls(),
                run.maxInputTokens(),
                run.maxOutputTokens(),
                run.maxConcurrency(),
                run.reservedInputTokens(),
                run.reservedOutputTokens(),
                run.settledInputTokens(),
                run.settledOutputTokens(),
                run.inflightCalls(),
                run.maxUsd(),
                run.usdSafetyReserve(),
                run.reservedUsd(),
                run.settledUsd(),
                run.providerUsd(),
                run.reconciliationDifferenceUsd(),
                run.reconciliationDifferencePercent(),
                run.costStatus(),
                run.stopReason(),
                run.globalDailyEnabled(),
                stages,
                prices);
    }

    private void stopLocked(UUID runId, String reason, String actor, Instant now) {
        jdbc.sql("""
                UPDATE paid_budget_runs SET status='STOPPED',stop_reason=COALESCE(stop_reason,:reason),
                    stopped_by=COALESCE(stopped_by,:actor),stopped_at=COALESCE(stopped_at,:at)
                WHERE run_id=:run AND status='ACTIVE'
                """)
                .param("run", runId)
                .param("reason", reason)
                .param("actor", actor)
                .param("at", utc(now))
                .update();
    }

    private void action(UUID runId, String action, String reason, String actor, Instant now) {
        jdbc.sql("""
                INSERT INTO paid_budget_actions(action_id,run_id,action,reason,actor,occurred_at)
                VALUES (:id,:run,:action,:reason,:actor,:at)
                """)
                .param("id", UUID.randomUUID())
                .param("run", runId)
                .param("action", action)
                .param("reason", reason, Types.VARCHAR)
                .param("actor", actor)
                .param("at", utc(now))
                .update();
    }

    private static OffsetDateTime utc(Instant value) {
        return value.atOffset(ZoneOffset.UTC);
    }

    private static BigDecimal zero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static RunRow runRow(ResultSet row) throws SQLException {
        return new RunRow(
                row.getObject("run_id", UUID.class),
                row.getString("label"),
                row.getString("status"),
                row.getObject("started_at", OffsetDateTime.class).toInstant(),
                row.getObject("deadline_at", OffsetDateTime.class).toInstant(),
                row.getLong("max_articles"),
                row.getLong("article_count"),
                row.getLong("max_calls"),
                row.getLong("max_input_tokens"),
                row.getLong("max_output_tokens"),
                row.getLong("max_concurrency"),
                row.getBigDecimal("max_usd"),
                row.getBigDecimal("usd_safety_reserve"),
                row.getBoolean("allow_unverified_cost"),
                row.getBoolean("global_daily_enabled"),
                row.getLong("admitted_calls"),
                row.getLong("settled_calls"),
                row.getLong("reserved_input_tokens"),
                row.getLong("reserved_output_tokens"),
                row.getLong("settled_input_tokens"),
                row.getLong("settled_output_tokens"),
                row.getLong("inflight_calls"),
                row.getBigDecimal("reserved_usd"),
                row.getBigDecimal("settled_usd"),
                row.getBigDecimal("provider_usd"),
                row.getBigDecimal("reconciliation_difference_usd"),
                row.getBigDecimal("reconciliation_difference_percent"),
                row.getString("cost_status"),
                row.getString("stop_reason"),
                instant(row, "stopped_at"),
                row.getString("stopped_by"));
    }

    private static AttemptRow attemptRow(ResultSet row) throws SQLException {
        var expires = row.getObject("reservation_expires_at", OffsetDateTime.class);
        return new AttemptRow(
                row.getObject("attempt_id", UUID.class),
                row.getObject("run_id", UUID.class),
                row.getString("stage"),
                row.getString("state"),
                row.getString("provider"),
                row.getString("provider_model"),
                row.getLong("reserved_input_tokens"),
                row.getLong("reserved_output_tokens"),
                row.getBigDecimal("reserved_usd"),
                row.getObject("global_period_date", LocalDate.class),
                expires.toInstant());
    }

    private record RunRow(
            UUID runId,
            String label,
            String status,
            Instant startedAt,
            Instant deadlineAt,
            long maxArticles,
            long articleCount,
            long maxCalls,
            long maxInputTokens,
            long maxOutputTokens,
            long maxConcurrency,
            BigDecimal maxUsd,
            BigDecimal usdSafetyReserve,
            boolean allowUnverifiedCost,
            boolean globalDailyEnabled,
            long admittedCalls,
            long settledCalls,
            long reservedInputTokens,
            long reservedOutputTokens,
            long settledInputTokens,
            long settledOutputTokens,
            long inflightCalls,
            BigDecimal reservedUsd,
            BigDecimal settledUsd,
            BigDecimal providerUsd,
            BigDecimal reconciliationDifferenceUsd,
            BigDecimal reconciliationDifferencePercent,
            String costStatus,
            String stopReason,
            Instant stoppedAt,
            String stoppedBy) {}

    private record StageRow(
            long maxCalls,
            long maxInputTokens,
            long maxOutputTokens,
            long maxConcurrency,
            int maxOutputTokensPerCall,
            long admittedCalls,
            long settledInputTokens,
            long reservedInputTokens,
            long settledOutputTokens,
            long reservedOutputTokens,
            long inflightCalls) {}

    private record DailyRow(
            long maxCalls,
            long maxInputTokens,
            long maxOutputTokens,
            long maxConcurrency,
            long admittedCalls,
            long settledInputTokens,
            long reservedInputTokens,
            long settledOutputTokens,
            long reservedOutputTokens,
            long inflightCalls) {}

    private record AttemptRow(
            UUID attemptId,
            UUID runId,
            String stage,
            String state,
            String provider,
            String model,
            long reservedInputTokens,
            long reservedOutputTokens,
            BigDecimal reservedUsd,
            LocalDate globalPeriodDate,
            Instant reservationExpiresAt) {}

    private record PriceRow(BigDecimal input, BigDecimal output, BigDecimal cached) {}

    private static Instant instant(ResultSet row, String column) throws SQLException {
        var value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
