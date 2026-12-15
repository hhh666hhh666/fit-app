package com.example.fitapp.diagnostics;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.concurrent.*;
import java.util.concurrent.atomic.LongAdder;

import static java.util.concurrent.TimeUnit.*;

/** 检查和写入都不在业务请求线程上等待连接。巡检失败后须有新的留期复核。 */
@Component
class LogIndex {
    private final LogStatus status;
    private final ErrorIndex index;
    final boolean enabled;
    final LongAdder dropped = new LongAdder(), evicted = new LongAdder();
    private final ClockGuard clock = new ClockGuard(System::currentTimeMillis, System::nanoTime);
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("log-index-watch").factory());
    private final ExecutorService probe = new ThreadPoolExecutor(1, 1, 0, SECONDS, new ArrayBlockingQueue<>(1),
            Thread.ofPlatform().daemon().name("log-index-check").factory());
    private final ThreadPoolExecutor writer = new ThreadPoolExecutor(1, 1, 0, SECONDS,
            new ArrayBlockingQueue<>(256), Thread.ofPlatform().daemon().name("log-index-writer").factory());
    // 每次换证产生新对象，即使换回相同内容也不能复用旧代的查询、写入或巡检。
    private Lease candidate;
    private volatile Lease active;
    private long checked, failed, configurationFailure;

    final class Lease {
        private final RetentionProof proof;
        private Lease(RetentionProof proof) { this.proof = proof; }

        void requireExtra() {
            check();
            if (!status.extraReady()) throw new Unavailable();
        }

        void check() {
            if (requireReady() != this) throw new Unavailable();
        }
    }

    private static final class Unavailable extends IllegalStateException {}

    LogIndex(LogStatus status, ErrorIndex index, @Value("${fitapp.logs.index:false}") boolean enabled) {
        this.status = status;
        this.index = index;
        this.enabled = enabled;
    }

    @PostConstruct
    void start() {
        if (enabled) timer.scheduleWithFixedDelay(this::inspect, 0, 270, SECONDS);
    }

    void inspect() {
        long start = System.nanoTime();
        var current = refresh(true);
        if (current == null) return;
        Future<?> check = null;
        try {
            check = probe.submit(() -> index.inspect(System.currentTimeMillis(), current.proof));
            check.get(SECONDS.toNanos(3) - (System.nanoTime() - start), NANOSECONDS);
        } catch (Exception invalid) {
            if (check != null) check.cancel(true);
            if (invalid instanceof InterruptedException) Thread.currentThread().interrupt();
            synchronized (this) {
                if (current == candidate && current.proof.automatic()
                        && invalid.getCause() instanceof ErrorIndex.ConfigurationChanged) {
                    configurationFailure = Instant.now().getEpochSecond();
                }
                suspend(current);
            }
            return;
        }
        synchronized (this) {
            if (current != candidate || current != refresh(false)) return;
            if (System.nanoTime() - start >= SECONDS.toNanos(3)) {
                suspend(current);
                return;
            }
            checked = start;
            active = current;
        }
    }

    private synchronized Lease refresh(boolean inspection) {
        if (!enabled) return null;
        var proof = status.ready(Instant.now().getEpochSecond(), failed);
        if (proof != null && configurationFailure != 0 && proof.automatic()
                && proof.approved() <= configurationFailure) proof = null;
        if (!clock.check(inspection) || proof == null
                || (active != null && System.nanoTime() - checked >= MINUTES.toNanos(5))) {
            suspend(candidate);
            return null;
        }
        if (candidate == null || !candidate.proof.equals(proof)) {
            active = null;
            checked = 0;
            candidate = new Lease(proof);
        }
        return candidate;
    }

    private synchronized void suspend(Lease current) {
        if (candidate != current || (candidate == null && failed != 0)) return;
        active = candidate = null;
        checked = 0;
        failed = Math.max(failed, Instant.now().getEpochSecond());
    }

    synchronized LogStatus.RenewalStatus renewal(long now) {
        var summary = status.renewal(now);
        if (configurationFailure != 0) {
            var proof = status.proof(now, 0);
            if (proof != null && proof.automatic() && proof.approved() <= configurationFailure)
                return new LogStatus.RenewalStatus("COPIES", summary.checked(), summary.expires());
        }
        if (summary.code().equals("OK") || summary.code().equals("RETRY") || summary.code().equals("STALE")) {
            if (status.ready(now, 0) == null)
                return new LogStatus.RenewalStatus("CLEANUP", summary.checked(), summary.expires());
            if (summary.checked() <= failed)
                return new LogStatus.RenewalStatus("WAITING", summary.checked(), summary.expires());
        }
        return summary;
    }

    synchronized boolean ready() {
        return refresh(false) != null && active != null;
    }

    synchronized Lease requireReady() {
        if (!ready()) throw new Unavailable();
        return active;
    }

    void offer(LogEvent event) {
        enqueue(event, active);
    }

    boolean receive(LogEvent event) {
        var lease = requireReady();
        lease.requireExtra();
        return enqueue(event, lease);
    }

    private boolean enqueue(LogEvent event, Lease lease) {
        if (event == null || lease == null) {
            dropped.increment();
            return false;
        }
        try {
            writer.execute(() -> {
                try {
                    lease.check();
                    switch (index.append(event, lease)) {
                        case FULL -> dropped.increment();
                        case EVICTED -> evicted.increment();
                        default -> { }
                    }
                } catch (Unavailable stale) {
                    dropped.increment();
                } catch (RuntimeException failure) {
                    dropped.increment();
                    suspend(lease);
                }
            });
            return true;
        } catch (RejectedExecutionException full) {
            dropped.increment();
            return false;
        }
    }

    @PreDestroy
    void close() {
        timer.shutdownNow();
        probe.shutdownNow();
        writer.shutdownNow();
    }
}
