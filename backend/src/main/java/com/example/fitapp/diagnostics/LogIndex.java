package com.example.fitapp.diagnostics;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.*;
import java.util.concurrent.atomic.LongAdder;

import static java.util.concurrent.TimeUnit.*;

/** 检查和写入都不在业务请求线程上等待连接。故障恢复后，下一轮成功巡检自动恢复读写。 */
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
    // 每次中断都废弃旧代，延迟完成的巡检和队列任务不能跨代生效。
    private Lease candidate;
    private volatile Lease active;
    private long checked;

    final class Lease {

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
            check = probe.submit(index::inspect);
            check.get(SECONDS.toNanos(3) - (System.nanoTime() - start), NANOSECONDS);
        } catch (Exception invalid) {
            if (check != null) check.cancel(true);
            if (invalid instanceof InterruptedException) Thread.currentThread().interrupt();
            suspend(current);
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
        if (!clock.check(inspection) || !status.enabled(java.time.Instant.now().getEpochSecond())
                || (active != null && System.nanoTime() - checked >= MINUTES.toNanos(5))) {
            suspend(candidate);
            return null;
        }
        if (candidate == null) candidate = new Lease();
        return candidate;
    }

    private synchronized void suspend(Lease current) {
        if (candidate != current) return;
        active = candidate = null;
        checked = 0;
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
                    index.append(event, lease);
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
