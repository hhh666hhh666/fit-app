package com.example.fitapp.diagnostics;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.Configuration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sql.DataSource;
import java.nio.file.*;
import java.sql.*;
import java.time.Instant;
import java.util.concurrent.*;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class MigrationCheckTest {
    @TempDir Path root;
    private final DataSource source = mock(DataSource.class);
    private final Connection connection = mock(Connection.class);
    private final Statement statement = mock(Statement.class);
    private final ResultSet variables = mock(ResultSet.class);
    private final ResultSet tables = mock(ResultSet.class);
    private LogStatus status;

    @BeforeEach
    void setup() throws Exception {
        status = new LogStatus(root);
        long now = Instant.now().getEpochSecond();
        Files.writeString(root.resolve("file"), "file " + (now - now%3600) + " " + now + " " + now + " OK 0");
        Files.writeString(root.resolve("db"), "db " + (now - (now-300)%3600) + " " + now + " 0 DISABLED 0");
        when(source.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(MigrationCheck.ACCESS)).thenReturn(variables);
        when(variables.next()).thenReturn(true);
        when(variables.getBoolean(1)).thenReturn(true);
        when(statement.executeQuery(contains("information_schema.tables"))).thenReturn(tables);
        when(tables.next()).thenReturn(true);
    }

    @Test
    void missingChecksAndPauseDuringInspectionDoNotStartFlyway() throws Exception {
        Files.createFile(root.resolve("index-paused"));
        assertThat(status.migrate(source)).isFalse();
        verifyNoInteractions(source);
        Files.delete(root.resolve("index-paused"));
        when(tables.getInt(1)).thenReturn(1, 2, 3);
        for (int i = 0; i < 3; i++) assertThat(status.migrate(source)).isFalse();
        when(tables.getInt(1)).thenAnswer(call -> {
            Files.createFile(root.resolve("index-paused"));
            return 0;
        });
        assertThat(status.migrate(source)).isFalse();
        verify(source, times(4)).getConnection();
    }

    @Test
    void excessivePermissionsStopMigrationBeforeTableChecks() throws Exception {
        when(variables.getBoolean(1)).thenReturn(false);
        assertThat(status.migrate(source)).isFalse();
        verifyNoInteractions(tables);
    }

    @Test
    void deniesSqlErrorsAfterBusinessMigrationWithoutPropagatingDetails() throws Exception {
        var business = mock(Flyway.class);
        var config = mock(Configuration.class);
        when(business.getConfiguration()).thenReturn(config);
        when(config.getDataSource()).thenReturn(source);
        when(statement.executeQuery(MigrationCheck.ACCESS)).thenThrow(new SQLException("private-canary"));
        status.logMigration().migrate(business);
        var order = inOrder(business, source);
        order.verify(business).migrate();
        order.verify(source).getConnection();
        verify(connection).close();
        verify(source).getConnection();
        when(business.migrate()).thenThrow(new IllegalStateException("business"));
        assertThatThrownBy(() -> status.logMigration().migrate(business)).hasMessage("business");
        verifyNoMoreInteractions(source);
    }

    @Test
    void connectionAcquisitionAndStatementShareOneDeadlineEvenWhenDriverIgnoresCancellation() throws Exception {
        var release = new CountDownLatch(1);
        var late = mock(DataSource.class);
        var unused = mock(Connection.class);
        when(late.getConnection()).thenAnswer(call -> {
            waitForRelease(release);
            return unused;
        });
        when(unused.createStatement()).thenReturn(mock(Statement.class));
        when(statement.executeQuery(MigrationCheck.ACCESS)).thenAnswer(call -> {
            waitForRelease(release);
            return variables;
        });
        try (var executor = Executors.newFixedThreadPool(2)) {
            var blockedPool = executor.submit(() -> status.migrate(late));
            var blockedSql = executor.submit(() -> status.migrate(source));
            try {
                assertThat(blockedPool.get(4, SECONDS)).isFalse();
                assertThat(blockedSql.get(1, SECONDS)).isFalse();
                verify(statement, timeout(1000)).cancel();
                verify(statement).setQueryTimeout(intThat(n -> n > 0 && n <= 3));
            } finally {
                release.countDown();
            }
            verify(unused, timeout(1000)).close();
            verify(connection, timeout(1000)).close();
            verify(late).getConnection();
            verify(source).getConnection();
            verify(statement, never()).executeQuery(contains("information_schema.tables"));
        }
    }

    private static void waitForRelease(CountDownLatch release) {
        while (true) {
            try { release.await(10, SECONDS); return; }
            catch (InterruptedException ignored) { /* 模拟不响应中断的驱动 */ }
        }
    }
}
