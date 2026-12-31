package com.example.fitapp.diagnostics;

import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/**
 * 只供独立控制端显式启动，不创建 Spring 应用、Web 端口或业务连接池。
 * 拆分授权、暂停、备份和落完成标记均由控制端核实，迁移本身绝不开放下载。
 */
public final class ControlledMigration {
    private ControlledMigration() {}

    public static void main(String[] args) {
        SafeLog.bootstrap();
        try {
            var env = System.getenv();
            if (args.length != 1) throw new IllegalArgumentException();
            var source = new DriverManagerDataSource(env.get("FIT_MIGRATION_URL"), "fit_migration", password(env));
            var logs = new LogStatus(Path.of(env.getOrDefault("FIT_LOG_STATUS_DIR", "/data/log-status")));
            String extra = env.getOrDefault("FITAPP_LOGS_EXTRA_MIGRATE", "false");
            if (!extra.equals("true") && !extra.equals("false")) throw new IllegalArgumentException();
            logs.extraMigration = Boolean.parseBoolean(extra);
            migrate(args[0], source, logs);
            SafeLog.summary("MIGRATION_COMPLETE", 0);
        } catch (Exception | LinkageError blocked) {
            SafeLog.summary("MIGRATION_BLOCKED", 0);
            System.exit(1);
        }
    }

    private static String password(Map<String, String> env) throws Exception {
        var path = Path.of(env.get("FIT_MIGRATION_PASSWORD_FILE"));
        if (!path.isAbsolute() || !Files.isRegularFile(path, NOFOLLOW_LINKS)) throw new IllegalArgumentException();
        try (var input = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(4097);
            if (bytes.length > 4096) throw new IllegalArgumentException();
            String value = new String(bytes, StandardCharsets.UTF_8).replaceFirst("\\r?\\n\\z", "");
            if (value.isBlank() || value.contains("\n") || value.contains("\r")) throw new IllegalArgumentException();
            return value;
        }
    }

    static void migrate(String command, DataSource source, LogStatus logs) {
        var db = new JdbcTemplate(source);
        if (!Boolean.TRUE.equals(db.queryForObject(MigrationCheck.CONTROLLED, Boolean.class))) {
            throw new IllegalStateException();
        }
        switch (command) {
            case "business" -> {
                Flyway.configure().dataSource(source).locations("classpath:db/migration")
                        .baselineOnMigrate(true).load().migrate();
                if (!logs.migrate(source, true)) throw new IllegalStateException();
            }
            case "native-update" -> {
                if (!Boolean.TRUE.equals(db.queryForObject("""
                        SELECT COUNT(*)=3 FROM information_schema.tables WHERE table_schema=DATABASE()
                        AND table_name IN ('user','flyway_schema_history','flyway_log_history')
                        """, Boolean.class))) throw new IllegalStateException();
                Flyway.configure().dataSource(source).locations("classpath:db/native-update")
                        .table("flyway_native_update_history").baselineOnMigrate(true).baselineVersion("0")
                        .load().migrate();
            }
            default -> throw new IllegalArgumentException();
        }
    }
}
