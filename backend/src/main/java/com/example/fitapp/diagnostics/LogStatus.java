package com.example.fitapp.diagnostics;

import org.flywaydb.core.Flyway;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.Set;

/** 只读宿主证明与清理结果。时间单位为 Unix 秒。 */
@Component
class LogStatus {
    private final Path root;

    LogStatus() { this(Path.of("/data/log-status")); }
    LogStatus(Path root) { this.root = root; }

    private String read(String name) throws IOException {
        Path path = root.resolve(name);
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException();
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(257);
            if (bytes.length > 256) throw new IOException();
            return new String(bytes, StandardCharsets.US_ASCII);
        }
    }

    RetentionProof proof(long now, long failed) {
        try {
            return RetentionProof.parse(read("retention"), now, failed);
        } catch (IOException | SecurityException invalid) {
            return null;
        }
    }

    record Cleanup(String code, Long scheduled, Long finished, Long success, Long count) {}

    Cleanup cleanup(String task, long now) {
        try {
            String[] f = read(task).strip().split(" ");
            if (f.length != 6) throw new IOException();
            long scheduled = Long.parseLong(f[1]), end = Long.parseLong(f[2]);
            long last = Long.parseLong(f[3]), count = Long.parseLong(f[5]);
            boolean db = task.equals("db");
            if (!task.equals(f[0]) || !Set.of("OK","DISABLED","FAILED","TIMEOUT").contains(f[4])
                    || scheduled <= 0 || scheduled % 3600 != (db ? 300 : 0)
                    || end < scheduled || end > now || last < 0 || last > end || count < 0
                    || (f[4].equals("DISABLED") && (!db || last != 0 || count != 0))
                    || (f[4].equals("OK") && last != end)
                    || now >= scheduled + 3600 + (db ? 3000 : 3300)) throw new IOException();
            return new Cleanup(f[4], scheduled, end, last == 0 ? null : last, count);
        } catch (Exception invalid) {
            return new Cleanup("UNKNOWN", null, null, null, null);
        }
    }

    RetentionProof ready(long now, long failed) {
        return Files.isRegularFile(root.resolve("db-required"), LinkOption.NOFOLLOW_LINKS)
                && cleanup("db", now).code.equals("OK") ? proof(now, failed) : null;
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
        long start = Instant.now().getEpochSecond();
        var proof = proof(start, 0);
        if (proof == null) return false;
        var tables = MigrationCheck.run(source, proof);
        long now = Instant.now().getEpochSecond();
        if (tables == null || now < start || !cleanup("file", now).code.equals("OK")) return false;
        if (tables) {
            if (!proof.equals(ready(now, 0))) return false;
        } else if (!Files.notExists(root.resolve("db-required"), LinkOption.NOFOLLOW_LINKS)
                || !cleanup("db", now).code.equals("DISABLED") || !proof.equals(proof(now, 0))) {
            return false;
        }
        Flyway.configure().dataSource(source).locations("classpath:db/log-index")
                .table("flyway_log_history").baselineOnMigrate(true).baselineVersion("0").load().migrate();
        return true;
    }
}
