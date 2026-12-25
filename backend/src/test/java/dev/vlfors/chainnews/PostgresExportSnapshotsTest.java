package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PostgresExportSnapshotsTest {

    @Test
    void closesConnectionWhenResettingReadOnlyFails() throws SQLException {
        var dataSource = mock(DataSource.class);
        var connection = mock(Connection.class);
        var statement = mock(Statement.class);
        var row = mock(ResultSet.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenReturn(row);
        when(row.next()).thenReturn(true);
        when(row.getString(1)).thenReturn("00000100-00000001-1");
        when(row.getString(2)).thenReturn("100:100:");
        doThrow(new SQLException("failed to reset read-only flag"))
                .when(connection)
                .setReadOnly(false);

        try (var exports = new PostgresExportSnapshots(
                dataSource,
                mock(JdbcClient.class),
                mock(PlatformTransactionManager.class),
                Duration.ofMinutes(10),
                1,
                Clock.systemUTC())) {
            exports.open();
        }

        verify(connection).rollback();
        verify(connection).close();
    }
}
