package com.example.fitapp.diagnostics;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.util.concurrent.*;

import static java.util.concurrent.TimeUnit.*;

/** 仅执行迁移前的只读检查。连接池或驱动迟到时，工作线程无权启动 Flyway。 */
final class MigrationCheck {
    private final long deadline = System.nanoTime() + SECONDS.toNanos(3);
    private volatile Statement active;

    // true 为已有两表，false 为首次安装，null 为拒绝。
    static Boolean run(DataSource source, RetentionProof proof) {
        var check = new MigrationCheck();
        var task = new FutureTask<>(() -> check.inspect(source, proof));
        Thread.ofPlatform().daemon().name("log-migration-check").start(task);
        try {
            var result = task.get(check.deadline - System.nanoTime(), NANOSECONDS);
            return System.nanoTime() < check.deadline ? result : null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException blocked) {
            // 不输出 JDBC 异常中的连接或环境信息。
        }
        task.cancel(true);
        var statement = check.active;
        if (statement != null) Thread.startVirtualThread(() -> {
            try { statement.cancel(); } catch (SQLException ignored) { }
            try { statement.close(); } catch (SQLException ignored) { }
        });
        return null;
    }

    private Boolean inspect(DataSource source, RetentionProof proof) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            active = statement;
            timeout(statement);
            try (var row = statement.executeQuery(RetentionProof.VARIABLES)) {
                if (!row.next() || !proof.matches(row)) return null;
            }
            timeout(statement);
            try (var row = statement.executeQuery("""
                    SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()
                    AND table_name IN ('log_error_group','log_error_event','flyway_log_history')""")) {
                if (!row.next()) return null;
                return switch (row.getInt(1)) {
                    case 0 -> false;
                    case 3 -> true;
                    default -> null;
                };
            }
        } finally {
            active = null;
        }
    }

    private void timeout(Statement statement) throws SQLException {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0 || Thread.currentThread().isInterrupted()) throw new SQLTimeoutException();
        statement.setQueryTimeout((int) NANOSECONDS.toSeconds(remaining - 1) + 1);
    }
}
