package com.example.fitapp.diagnostics;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.encoder.EncoderBase;
import ch.qos.logback.core.rolling.RollingFileAppender;
import ch.qos.logback.core.rolling.SizeAndTimeBasedRollingPolicy;
import ch.qos.logback.core.status.Status;
import ch.qos.logback.core.util.FileSize;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.EnumMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.function.Function;

/** 只由写线程使用。独立上下文防止 appender 故障回流到业务日志。 */
final class DailyFiles implements AutoCloseable {
    enum Channel {
        running(100), access(200), error(100);
        final int mib;
        Channel(int mib) { this.mib = mib; }
    }

    private static final Pattern NAME = Pattern.compile(
            "(?:access|running|error|perf)-([0-9]{4}-[0-9]{2}-[0-9]{2})[.][0-9]+[.]log(?:[.]gz|[.][0-9]+[.]tmp)?");
    private static final Pattern PROBE = Pattern.compile("probe-[0-9]+[.]tmp");
    final Path root;
    record Disk(long used, long free, long sampled) {}
    volatile Disk disk;
    private final EnumMap<Channel, Logger> outputs = new EnumMap<>(Channel.class);
    private final AtomicBoolean broken = new AtomicBoolean();
    private LocalDate day;
    private LoggerContext context;

    DailyFiles(Path root) { this.root = root; }

    static boolean current(String name, LocalDate today) {
        var matcher = NAME.matcher(name);
        if (!matcher.matches()) return false;
        var date = LocalDate.parse(matcher.group(1));
        return !date.isAfter(today) && date.isAfter(today.minusDays(13));
    }

    boolean inspect(LocalDate today) throws IOException {
        disk = null;
        try (var mounts = Files.lines(Path.of("/proc/mounts"))) {
            if (mounts.noneMatch(line -> line.contains(" " + root + " "))) return false;
        }
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || !Files.isWritable(root)) return false;
        return checkDirectory(today);
    }

    boolean checkDirectory(LocalDate today) throws IOException {
        long free = Files.getFileStore(root).getUsableSpace(), used = 0;
        try (var files = Files.newDirectoryStream(root)) {
            for (Path file : files) {
                String name = file.getFileName().toString();
                boolean probe = PROBE.matcher(name).matches();
                if (!probe && !current(name, today)) return false;
                try {
                    var attrs = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class,
                            LinkOption.NOFOLLOW_LINKS);
                    if (!attrs.isRegularFile() || probe && attrs.size() != 0) return false;
                    used += attrs.size();
                } catch (NoSuchFileException removed) {
                    // 清理或压缩轮转已移除此条目。
                }
            }
        }
        disk = new Disk(used, free, System.currentTimeMillis());
        if (free < 100L * 1024 * 1024) return false;
        Path probe = Files.createTempFile(root, "probe-", ".tmp");
        Files.delete(probe);
        return true;
    }

    void idle(LocalDate today) {
        if (!today.equals(day) || broken.get()) close();
    }

    /** false 仅丢弃当前条目。日期切换关闭旧输出并用新日重试一次。 */
    boolean write(Channel channel, LocalDate today, Function<Instant, String> record) throws IOException {
        for (int attempt = 0; attempt < 2; attempt++) {
            Logger logger = output(channel, today);
            Instant written = Instant.now();
            LocalDate actual = LocalDate.ofInstant(written, ZoneOffset.UTC);
            if (!today.equals(actual)) {
                close();
                today = actual;
                continue;
            }
            String json = record.apply(written);
            if (json == null) return false;
            LocalDate finalDay = LocalDate.now(ZoneOffset.UTC);
            if (!today.equals(finalDay)) {
                close();
                today = finalDay;
                continue;
            }
            logger.info(json);
            if (broken.get()) throw new IOException();
            return true;
        }
        return false;
    }

    private Logger output(Channel channel, LocalDate today) throws IOException {
        idle(today);
        if (context == null) {
            day = today;
            broken.set(false);
            context = new LoggerContext();
            context.setMDCAdapter(new ch.qos.logback.classic.util.LogbackMDCAdapter());
            context.getStatusManager().add(status -> {
                if (status.getLevel() >= Status.ERROR) broken.set(true);
            });
            context.start();
        }
        Logger logger = outputs.computeIfAbsent(channel, this::open);
        if (broken.get()) throw new IOException();
        return logger;
    }

    private Logger open(Channel channel) {
        var appender = new RollingFileAppender<ILoggingEvent>();
        appender.setContext(context);
        appender.setName(channel.name());
        var policy = new SizeAndTimeBasedRollingPolicy<ILoggingEvent>();
        policy.setContext(context);
        policy.setParent(appender);
        policy.setFileNamePattern(root + "/" + channel + "-%d{yyyy-MM-dd,UTC}.%i.log.gz");
        policy.setMaxFileSize(FileSize.valueOf("10MB"));
        policy.setTotalSizeCap(FileSize.valueOf(channel.mib + "MB"));
        policy.setMaxHistory(13);
        policy.start();
        appender.setRollingPolicy(policy);
        var encoder = new EncoderBase<ILoggingEvent>() {
            public byte[] headerBytes() { return null; }
            public byte[] footerBytes() { return null; }
            public byte[] encode(ILoggingEvent event) {
                return (event.getMessage() + "\n").getBytes(StandardCharsets.UTF_8);
            }
        };
        encoder.setContext(context);
        encoder.start();
        appender.setEncoder(encoder);
        appender.start();
        if (!appender.isStarted()) broken.set(true);
        Logger logger = context.getLogger("diagnostics." + channel);
        logger.setAdditive(false);
        logger.addAppender(appender);
        return logger;
    }

    @Override public void close() {
        outputs.clear();
        if (context != null) context.stop();
        context = null;
    }
}
