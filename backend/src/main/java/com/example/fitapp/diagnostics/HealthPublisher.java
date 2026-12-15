package com.example.fitapp.diagnostics;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.file.*;
import java.sql.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static java.util.concurrent.TimeUnit.*;

/** 后端只写汇总，不读取宿主告警状态。探测线程不使用业务连接池。 */
@Component
@ConditionalOnProperty(name = {"fitapp.logs.probe","fitapp.logs.query","fitapp.diagnostics.enabled"}, havingValue = "true")
final class HealthPublisher {
    private static final Path ROOT = Path.of("/data/log-health");
    private final DiagnosticStore store;
    private final String version, password;
    private final ScheduledExecutorService clock = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("log-heartbeat").factory());
    private final ExecutorService worker = new ThreadPoolExecutor(1, 1, 0, SECONDS, new SynchronousQueue<>(),
            Thread.ofPlatform().daemon().name("log-probe").factory());

    HealthPublisher(DiagnosticStore store, @Value("${fitapp.version:dev}") String version,
                    @Value("${fitapp.logs.probe.password:}") String password) {
        this.store = store;
        this.version = Trace.version(version);
        this.password = password;
    }

    @PostConstruct void start() {
        clock.schedule(this::sample, Math.floorMod(2000 - System.currentTimeMillis(), 60000), MILLISECONDS);
    }

    // 以墙钟重新对齐下一分钟的第 2 秒，避开整分边界，给宿主第 10 秒采样留出探活时间。
    static long nextDelay(long now) {
        return 62000 - now % 60000;
    }

    private void sample() {
        publish();
        if (!clock.isShutdown())
            clock.schedule(this::sample, nextDelay(System.currentTimeMillis()), MILLISECONDS);
    }

    private boolean probe() {
        if (password.isBlank()) return false;
        long deadline = System.nanoTime() + SECONDS.toNanos(3);
        var active = new AtomicReference<Connection>();
        var task = new FutureTask<>(() -> {
            try (var connection = DriverManager.getConnection(
                    "jdbc:mysql://quizzy-mysql:3306/?connectTimeout=2500&socketTimeout=2500&allowPublicKeyRetrieval=true",
                    "fit_probe", password)) {
                active.set(connection);
                if (System.nanoTime() >= deadline || Thread.currentThread().isInterrupted()) return false;
                try (var statement = connection.createStatement(); var result = statement.executeQuery("SELECT 1")) {
                    return result.next() && result.getInt(1) == 1;
                }
            } finally {
                active.set(null);
            }
        });
        try {
            worker.execute(task);
            return task.get(deadline - System.nanoTime(), NANOSECONDS) && System.nanoTime() < deadline;
        } catch (Exception unavailable) {
            task.cancel(true);
            var connection = active.get();
            if (connection != null) Thread.startVirtualThread(() -> {
                try { connection.abort(Runnable::run); } catch (SQLException ignored) { }
            });
            return false;
        }
    }

    void publish() {
        try {
            long now = System.currentTimeMillis();
            Long failures = store.overview.failures(now);
            String value = String.join(" ", Long.toString(now / 1000), Long.toString(store.started),
                    version, failures == null ? "-" : failures.toString(), probe() ? "OK" : "FAILED");
            Path tmp = Files.createTempFile(ROOT, "sample-", ".tmp");
            try {
                Files.writeString(tmp, value);
                Files.move(tmp, ROOT.resolve("sample"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (Exception ignored) {
            // 宿主按心跳过期单独通知，不泄露驱动和文件错误。
        }
    }

    @PreDestroy void close() {
        clock.shutdownNow();
        worker.shutdownNow();
    }
}
