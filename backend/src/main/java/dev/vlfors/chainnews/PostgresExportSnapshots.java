package dev.vlfors.chainnews;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * One logical PostgreSQL snapshot per export. {@link #open} keeps a REPEATABLE READ transaction open
 * and exports its snapshot; every {@link #read} imports it, so all pages of one export see exactly
 * the same committed data. The holding transaction ends on {@link #close}, after {@code idleTtl}
 * without reads, or when this process dies. The watermark is the snapshot's transaction horizon
 * ({@code pg_current_snapshot()}): every change committed inside it is in the export, every later
 * change arrives through the outbox.
 */
public final class PostgresExportSnapshots implements AutoCloseable {
    private static final Pattern PG_SNAPSHOT_ID = Pattern.compile("[0-9A-F]+-[0-9A-F]+(-[0-9]+)?");

    private final DataSource dataSource;
    private final JdbcClient jdbc;
    private final TransactionTemplate snapshotReads;
    private final Duration idleTtl;
    private final int maxOpen;
    private final Clock clock;
    private final Map<String, Held> open = new ConcurrentHashMap<>();
    private final ScheduledExecutorService sweeper;

    public PostgresExportSnapshots(
            DataSource dataSource,
            JdbcClient jdbc,
            PlatformTransactionManager transactions,
            Duration idleTtl,
            int maxOpen,
            Clock clock) {
        this.dataSource = dataSource;
        this.jdbc = jdbc;
        this.idleTtl = idleTtl;
        this.maxOpen = maxOpen;
        this.clock = clock;
        this.snapshotReads = new TransactionTemplate(transactions);
        snapshotReads.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        snapshotReads.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        snapshotReads.setReadOnly(true);
        this.sweeper = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().daemon().name("export-snapshot-sweeper").factory());
        long period = Math.max(1, Math.min(30, idleTtl.toSeconds() / 2));
        sweeper.scheduleAtFixedRate(this::closeExpired, period, period, TimeUnit.SECONDS);
    }

    public Opened open() {
        closeExpired();
        if (open.size() >= maxOpen) throw new IllegalStateException("too many open exports: " + open.size());
        Connection connection = null;
        try {
            connection = dataSource.getConnection();
            connection.setAutoCommit(false);
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            connection.setReadOnly(true);
            String pgSnapshot;
            String watermark;
            try (var statement = connection.createStatement();
                    var row = statement.executeQuery("SELECT pg_export_snapshot(), pg_current_snapshot()::text")) {
                row.next();
                pgSnapshot = row.getString(1);
                watermark = row.getString(2);
            }
            if (!PG_SNAPSHOT_ID.matcher(pgSnapshot).matches()) {
                throw new IllegalStateException("unexpected PostgreSQL snapshot id");
            }
            var exportId = UUID.randomUUID().toString();
            var now = clock.instant();
            var held = new Held(connection, pgSnapshot, watermark, now, now.plus(idleTtl));
            open.put(exportId, held);
            return new Opened(exportId, watermark, now, held.expiresAt());
        } catch (SQLException | RuntimeException failure) {
            release(connection);
            throw failure instanceof RuntimeException runtime
                    ? runtime
                    : new IllegalStateException("cannot open export snapshot", failure);
        }
    }

    /** Runs {@code query} in a new read-only transaction that sees exactly the export's snapshot. */
    public <T> T read(String exportId, Supplier<T> query) {
        var held = open.computeIfPresent(
                exportId,
                (id, current) -> current.expiresAt().isAfter(clock.instant())
                        ? current.touched(clock.instant().plus(idleTtl))
                        : current);
        if (held == null || !held.expiresAt().isAfter(clock.instant())) {
            throw new IllegalStateException("export is closed or expired: " + exportId);
        }
        return snapshotReads.execute(status -> {
            // Must be the first statement of the transaction; the id is validated, SET takes no bind parameters.
            jdbc.sql("SET TRANSACTION SNAPSHOT '" + held.pgSnapshot() + "'").update();
            return query.get();
        });
    }

    public Opened describe(String exportId) {
        var held = open.get(exportId);
        if (held == null) throw new IllegalStateException("export is closed or expired: " + exportId);
        return new Opened(exportId, held.watermark(), held.openedAt(), held.expiresAt());
    }

    public void close(String exportId) {
        var held = open.remove(exportId);
        if (held != null) release(held.connection());
    }

    @Override
    public void close() {
        sweeper.shutdownNow();
        open.keySet().forEach(this::close);
    }

    private void closeExpired() {
        var now = clock.instant();
        open.forEach((id, held) -> {
            if (!held.expiresAt().isAfter(now)) close(id);
        });
    }

    private static void release(Connection connection) {
        if (connection == null) return;
        try (connection) {
            connection.rollback();
            connection.setReadOnly(false);
            connection.setAutoCommit(true);
        } catch (SQLException ignored) {
            // Closing the handle lets the pool handle a failed reset.
        }
    }

    public record Opened(String exportId, String watermark, Instant openedAt, Instant expiresAt) {}

    private record Held(
            Connection connection, String pgSnapshot, String watermark, Instant openedAt, Instant expiresAt) {
        Held touched(Instant until) {
            return new Held(connection, pgSnapshot, watermark, openedAt, until);
        }
    }
}
