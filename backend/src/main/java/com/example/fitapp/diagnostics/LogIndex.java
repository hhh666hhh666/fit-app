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
    private final ExecutorService probe = new ThreadPoolExecutor(0, 1, 30, SECONDS, new SynchronousQueue<>(),
            Thread.ofPlatform().daemon().name("log-index-check").factory());
    private final ThreadPoolExecutor writer = new ThreadPoolExecutor(1, 1, 0, SECONDS,
            new ArrayBlockingQueue<>(256), Thread.ofPlatform().daemon().name("log-index-writer").factory());
    private volatile long checked, failed;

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
        long previousFailure = failed;
        Future<?> check;
        try {
            check = probe.submit(this::verify);
        } catch (RejectedExecutionException busy) {
            suspend();
            return;
        }
        try {
            check.get(3, SECONDS);
            if (failed != previousFailure || System.nanoTime() - start >= SECONDS.toNanos(3) || !clock.check(false))
                throw new IllegalStateException();
            checked = start;
        } catch (Exception invalid) {
            check.cancel(true);
            suspend();
        }
    }

    private void verify() {
        if (!clock.check(true) || !status.ready(Instant.now().getEpochSecond(), failed))
            throw new IllegalStateException();
        index.inspect(System.currentTimeMillis());
    }

    private void suspend() {
        checked = 0;
        failed = Instant.now().getEpochSecond();
    }

    boolean ready() {
        long last = checked;
        if (!enabled || last == 0) return false;
        if (System.nanoTime() - last >= MINUTES.toNanos(5) || !clock.check(false)
                || !status.ready(Instant.now().getEpochSecond(), failed)) {
            suspend();
            return false;
        }
        return true;
    }

    void requireReady() {
        if (!ready()) throw new IllegalStateException();
    }

    void offer(LogEvent event) {
        if (event == null || checked == 0) {
            dropped.increment();
            return;
        }
        try {
            writer.execute(() -> {
                try {
                    requireReady();
                    switch (index.append(event, this)) {
                        case FULL -> dropped.increment();
                        case EVICTED -> evicted.increment();
                        default -> { }
                    }
                } catch (RuntimeException failure) {
                    dropped.increment();
                    suspend();
                }
            });
        } catch (RejectedExecutionException full) {
            dropped.increment();
        }
    }

    @PreDestroy
    void close() {
        timer.shutdownNow();
        probe.shutdownNow();
        writer.shutdownNow();
    }
}
