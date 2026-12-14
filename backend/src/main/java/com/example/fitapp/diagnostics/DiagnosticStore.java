package com.example.fitapp.diagnostics;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PreDestroy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.*;
import java.util.EnumMap;
import java.util.concurrent.*;
import java.util.concurrent.atomic.LongAdder;

import static com.example.fitapp.diagnostics.DailyFiles.Channel;
import static java.util.concurrent.TimeUnit.*;

/** 业务线程仅构造白名单快照并尝试入队。磁盘检查和写入各自独立。 */
final class DiagnosticStore {
    record Entry(Channel channel, Instant start, String json, int size, long generation) {}
    private static final ObjectMapper JSON = new ObjectMapper();
    private final DailyFiles files = new DailyFiles(Path.of("/data/logs"));
    private final BlockingQueue<Entry> queue = new ArrayBlockingQueue<>(512);
    private final EnumMap<Channel, LongAdder> dropped = new EnumMap<>(Channel.class);
    private final LongAdder agentFailures = new LongAdder(), agentBreaks = new LongAdder();
    private final ScheduledExecutorService guard = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("diagnostic-guard").factory());
    private final Thread writer = Thread.ofPlatform().daemon().name("diagnostic-writer").unstarted(this::drain);
    private final String version;
    final boolean identity;
    final long started = System.currentTimeMillis();
    final Overview overview = new Overview(started);
    private final LogIndex index;
    private final boolean query;
    private final LongAdder totalDropped = new LongAdder();
    private final ClockGuard clock = new ClockGuard(System::currentTimeMillis, System::nanoTime);
    private volatile long checked;
    private volatile boolean stopping;
    private int bytes;
    private volatile long generation;

    DiagnosticStore(boolean identity, String version) {
        this(identity, version, null, false);
    }

    DiagnosticStore(boolean identity, String version, LogIndex index, boolean query) {
        this.index = index;
        this.query = query;
        this.identity = identity;
        this.version = Trace.version(version);
        for (Channel channel : Channel.values()) dropped.put(channel, new LongAdder());
        SafeLog.store = this;
        guard.scheduleWithFixedDelay(this::inspect, 0, 60, SECONDS);
        writer.start();
    }

    void finish(Trace trace, int status) {
        if (!trace.done.compareAndSet(false, true)) return;
        try {
            Trace.Outcome outcome = trace.outcome(status);
            if (trace.external) {
                if (outcome == Trace.Outcome.SYSTEM) agentFailures.increment();
                if (outcome == Trace.Outcome.CANCELLED || outcome == Trace.Outcome.INTERRUPTED) agentBreaks.increment();
                return;
            }
            long duration = NANOSECONDS.toMillis(System.nanoTime() - trace.nanos);
            long limit = switch (trace.route) {
                case "image" -> 3000;
                case "food-recognition" -> 8000;
                default -> 500;
            };
            long terminal = System.currentTimeMillis();
            if (query) overview.record(terminal, outcome, duration >= limit);
            if (outcome == Trace.Outcome.SYSTEM && index != null && index.enabled)
                index.offer(LogEvent.capture(trace, terminal, version, status, duration));
            ObjectNode data = base(Channel.access, "INFO").put("requestStartedAt", trace.start.toString())
                    .put("traceId", trace.traceId).put("clientType", trace.clientType)
                    .put("clientVersion", trace.clientVersion).put("method", trace.method)
                    .put("route", trace.route).put("httpStatus", status).put("bizCode", trace.code)
                    .put("durationMs", duration).put("slow", duration >= limit)
                    .put("retries", trace.retries.get()).put("outcome", outcome.name());
            if (trace.operationId != null) data.put("operationId", trace.operationId);
            Long user = trace.identity(identity);
            if (user != null) data.put("userId", user);
            if (outcome == Trace.Outcome.SYSTEM) {
                ObjectNode error = base(Channel.error, "ERROR").put("traceId", trace.traceId)
                        .put("reason", trace.reason);
                if (trace.reason.startsWith("DB_")) SafeLog.summary(trace.reason, 0);
                if (trace.errorId != null) {
                    data.put("errorId", trace.errorId);
                    error.put("errorId", trace.errorId);
                }
                if (!trace.route.equals("private") && trace.frames != null && !trace.frames.isEmpty())
                    error.put("frames", trace.frames);
                offer(Channel.error, trace.start, error);
            }
            offer(Channel.access, trace.start, data);
        } catch (RuntimeException ignored) {
            dropped.get(Channel.access).increment();
        }
    }

    private ObjectNode base(Channel channel, String level) {
        return JSON.createObjectNode().put("schemaVersion", 1).put("type", channel.name())
                .put("level", level).put("serverVersion", version);
    }

    void running(String component, String reason, String level, long count, String jobId) {
        var data = base(Channel.running, level).put("component", component).put("reason", reason).put("count", count);
        if (jobId != null && jobId.matches("[0-9a-f]{32}")) data.put("jobRunId", jobId);
        offer(Channel.running, Instant.now(), data);
    }

    private void offer(Channel channel, Instant start, ObjectNode node) {
        String json = node.toString();
        int size = json.getBytes(StandardCharsets.UTF_8).length + 48;
        if (!healthy() || !enqueue(new Entry(channel, start, json, size, generation))) dropped.get(channel).increment();
    }

    // 保留 32 个异常位置及最后 1 MiB，容量包含写入时补入的 time 字段。
    private synchronized boolean enqueue(Entry entry) {
        boolean error = entry.channel == Channel.error;
        if (stopping || !healthy() || entry.generation != generation || entry.size > (error ? 32768 : 2048) || (!error && queue.remainingCapacity() <= 32)
                || bytes + entry.size > (error ? 4 : 3) * 1024 * 1024 || !queue.offer(entry)) return false;
        bytes += entry.size;
        return true;
    }

    private synchronized void release(Entry entry) { bytes -= entry.size; }

    static boolean withinWindow(Instant start, Instant now) {
        return !now.isBefore(start) && !now.isAfter(start.plusSeconds(3600));
    }

    record Health(boolean identity, boolean healthy, long since, long dropped, DailyFiles.Disk disk) {}

    Health health() {
        long n = totalDropped.sum();
        for (var count : dropped.values()) n += count.sum();
        return new Health(identity, healthy(), started, n, files.disk);
    }

    boolean healthy() {
        long last = checked;
        return last != 0 && System.nanoTime() - last < MINUTES.toNanos(5);
    }

    private synchronized void suspend() {
        checked = 0;
        generation++;
        Entry stale;
        while ((stale = queue.poll()) != null) {
            bytes -= stale.size;
            dropped.get(stale.channel).increment();
        }
    }

    private void inspect() {
        long start = System.nanoTime();
        try {
            if (clock.check(true) && files.inspect(LocalDate.now(ZoneOffset.UTC))
                    && clock.check(false)) checked = start;
            else suspend();
        } catch (Exception failure) {
            suspend();
        }
        if (!healthy()) SafeLog.summary("STORAGE_UNAVAILABLE", 0);
        dropped.forEach((channel, counter) -> {
            long n = counter.sumThenReset();
            totalDropped.add(n);
            if (n > 0) {
                SafeLog.summary("DROPPED_" + channel, n);
                if (healthy()) running("APP", "DROPPED_" + channel, "WARN", n, null);
            }
        });
        if (healthy()) {
            long failures = agentFailures.sumThenReset(), breaks = agentBreaks.sumThenReset();
            if (failures > 0) running("APP", "AGENT_FAILURES", "WARN", failures, null);
            if (breaks > 0) running("APP", "AGENT_BREAKS", "WARN", breaks, null);
        }
    }

    private void drain() {
        try (files) {
            while (!stopping || !queue.isEmpty()) {
                Entry entry = null;
                try {
                    entry = queue.poll(1, SECONDS);
                    Instant now = Instant.now();
                    LocalDate today = LocalDate.ofInstant(now, ZoneOffset.UTC);
                    if (!healthy() || !clock.check(false)) {
                        files.close();
                        if (entry != null) dropped.get(entry.channel).increment();
                        if (checked != 0) {
                            suspend();
                            guard.execute(this::inspect);
                        }
                        continue;
                    }
                    files.idle(today);
                    if (entry == null) continue;
                    if (entry.generation != generation || !withinWindow(entry.start, now)) {
                        dropped.get(entry.channel).increment();
                        continue;
                    }
                    Entry current = entry;
                    boolean saved = files.write(entry.channel, today, written -> {
                        if (!healthy() || current.generation != generation || !clock.check(false)
                                || !withinWindow(current.start, written)) return null;
                        return "{\"time\":\"" + written + "\"," + current.json.substring(1);
                    });
                    if (!saved) dropped.get(entry.channel).increment();
                } catch (InterruptedException done) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception failure) {
                    suspend();
                    if (entry != null) dropped.get(entry.channel).increment();
                    files.close();
                    SafeLog.summary("WRITE_FAILED", 0);
                } finally {
                    if (entry != null) release(entry);
                }
            }
        }
    }

    @PreDestroy
    void shutdown() throws InterruptedException {
        SafeLog.store = null;
        stopping = true;
        guard.shutdownNow();
        writer.join(2000);
    }
}
