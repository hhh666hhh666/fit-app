package com.example.fitapp.diagnostics;

import org.flywaydb.core.Flyway;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.Set;

/** 只读宿主证明与清理结果。时间单位为 Unix 秒。 */
@Component
class LogStatus {
    private final Path root;

    LogStatus() { this(Path.of("/data/log-status")); }
    LogStatus(Path root) { this.root = root; }

    private String[] fields(String name, int size) throws IOException {
        Path path = root.resolve(name);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 256)
            throw new IOException();
        String[] fields = Files.readString(path).strip().split(" ");
        if (fields.length != size) throw new IOException();
        return fields;
    }

    // 由运维验证实际副本全生命周期，任一未知或超限均不得迁移和使用。
    boolean verified(long now, long afterFailure) {
        try {
            String[] f = fields("retention", 9);
            long checked = Long.parseLong(f[0]);
            if (checked <= afterFailure || checked > now || now >= Long.parseLong(f[1])) return false;
            for (int i = 2; i < f.length; i++)
                if (!f[i].matches("[0-9]{1,3}") || Integer.parseInt(f[i]) > 336) return false;
            return true;
        } catch (Exception invalid) {
            return false;
        }
    }

    record Cleanup(String code, Long scheduled, Long finished, Long success, Long count) {}

    Cleanup cleanup(String task, long now) {
        try {
            String[] f = fields(task, 6);
            long scheduled = Long.parseLong(f[1]), end = Long.parseLong(f[2]);
            long last = Long.parseLong(f[3]), count = Long.parseLong(f[5]);
            boolean db = task.equals("db");
            if (!task.equals(f[0]) || !Set.of("OK","DISABLED","FAILED","TIMEOUT").contains(f[4])
                    || scheduled <= 0 || scheduled % 3600 != (db ? 300 : 0)
                    || end < scheduled || end > now || last < 0 || last > end || count < 0
                    || (!db && f[4].equals("DISABLED"))
                    || (f[4].equals("OK") && last != end)
                    || now >= scheduled + 3600 + (db ? 3000 : 3300)) throw new IOException();
            return new Cleanup(f[4], scheduled, end, last == 0 ? null : last, count);
        } catch (Exception invalid) {
            return new Cleanup("UNKNOWN", null, null, null, null);
        }
    }

    boolean ready(long now, long failed) {
        return Files.isRegularFile(root.resolve("db-required"), LinkOption.NOFOLLOW_LINKS)
                && verified(now, failed) && cleanup("db", now).code.equals("OK");
    }

    @Bean
    @ConditionalOnProperty(name = "fitapp.logs.migrate", havingValue = "true")
    FlywayMigrationStrategy logMigration() {
        return business -> {
            business.migrate();
            if (!migrate(business.getConfiguration().getDataSource()))
                SafeLog.summary("LOG_MIGRATION_BLOCKED", 0);
        };
    }

    boolean migrate(DataSource source) {
        if (!verified(Instant.now().getEpochSecond(), 0)) return false;
        Flyway.configure().dataSource(source).locations("classpath:db/log-index")
                .table("flyway_log_history").baselineOnMigrate(true).baselineVersion("0").load().migrate();
        return true;
    }
}
