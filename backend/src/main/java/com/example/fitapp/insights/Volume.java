package com.example.fitapp.insights;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.List;
import java.util.TreeMap;

/** 只采样日志卷，避免定时遍历日志和图片目录。每天保留北京时间首次采样。 */
@Component
class Volume {
    private final Path history;
    private LocalDate recorded;
    private volatile boolean low;

    Volume() { this(Path.of("/data/log-health/volume")); }
    Volume(Path history) { this.history = history; }

    record Sample(LocalDate day, long used) {}

    boolean low() { return low; }

    @Scheduled(fixedDelay = 60000)
    void sample() {
        try {
            var disk = Files.getFileStore(Path.of("/data/logs"));
            update(TrafficMonitor.now().toLocalDate(), disk.getTotalSpace(), disk.getUsableSpace());
        } catch (IOException | SecurityException unavailable) {
            // 未挂载时不影响业务。写入失败也不解除已检测到的低空间保护。
        }
    }

    void update(LocalDate today, long total, long free) throws IOException {
        low = free < (1L << 30);
        if (today.equals(recorded)) return;
        var days = read(today);
        if (!days.containsKey(today)) {
            days.put(today, Math.max(0L, total - free));
            var tmp = Files.createTempFile(history.getParent(), "volume-", ".tmp");
            try {
                Files.write(tmp, days.entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).toList());
                Files.move(tmp, history, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(tmp);
            }
        }
        recorded = today;
    }

    List<Sample> history() {
        return read(TrafficMonitor.now().toLocalDate()).entrySet().stream()
                .map(e -> new Sample(e.getKey(), e.getValue())).toList();
    }

    private TreeMap<LocalDate, Long> read(LocalDate today) {
        var days = new TreeMap<LocalDate, Long>();
        try {
            if (!Files.isRegularFile(history, LinkOption.NOFOLLOW_LINKS) || Files.size(history) > 4096) return days;
            for (String row : Files.readAllLines(history)) {
                var fields = row.split(" ");
                if (fields.length != 2) continue;
                LocalDate day = LocalDate.parse(fields[0]);
                long used = Long.parseLong(fields[1]);
                if (used >= 0 && day.isAfter(today.minusDays(30)) && !day.isAfter(today)) days.put(day, used);
            }
        } catch (IOException | SecurityException | java.time.DateTimeException | NumberFormatException invalid) {
            days.clear();
        }
        return days;
    }
}
