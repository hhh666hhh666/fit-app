package com.example.fitapp.diagnostics;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxy;
import java.sql.SQLException;
import ch.qos.logback.core.AppenderBase;
import org.slf4j.MDC;
import org.springframework.boot.context.config.ConfigDataNotFoundException;
import org.springframework.boot.context.properties.ConfigurationPropertiesBindException;
import org.springframework.boot.context.properties.bind.BindException;

import java.io.OutputStream;
import java.io.PrintStream;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/** 生产根 appender。不调用 getFormattedMessage，也不序列化日志事件或异常。 */
public final class SafeLog extends AppenderBase<ILoggingEvent> {
    private static final PrintStream CONSOLE = System.err;
    private static final ConcurrentHashMap<String, Long> LAST = new ConcurrentHashMap<>();
    private static final Set<String> EVENTS = Set.of("JWT_DEFAULT_SECRET", "DATABASE_RETRY", "ACCOUNT_CLOSED",
            "INVALID_PLAN", "PHOTO_SCAN_FAILED", "PHOTO_MOVE_STARTED", "PHOTO_MOVE_FAILED", "PHOTO_MOVED",
            "MOUNT_UNKNOWN", "MOUNT_CHECK_FAILED", "PHOTO_MOUNT_MISSING", "PHOTO_DIRECTORY_FAILED",
            "PHOTO_READ_FAILED", "PHOTO_DELETE_FAILED", "RECOGNITION_FAILED", "UPSTREAM_FAILED",
            "FOOD_SCAN_FAILED", "FOOD_INDEX_FAILED", "FOOD_INDEXED", "TRASH_CLEAN_FAILED", "TRASH_CLEANED");
    static volatile DiagnosticStore store;
    static volatile boolean ready;

    public static void bootstrap() {
        // 保留独立的受控输出，覆盖框架接管日志前的 banner、失败分析器及未捕获异常。
        System.setErr(new PrintStream(OutputStream.nullOutputStream()));
        System.setOut(new PrintStream(OutputStream.nullOutputStream()));
        summary("BOOT", 0);
    }

    public static void started() {
        ready = true;
        summary("READY", 0);
    }

    static void summary(String reason, long count) {
        long now = System.nanoTime();
        Long last = LAST.get(reason);
        if (last != null && now - last < 60_000_000_000L) return;
        LAST.put(reason, now);
        CONSOLE.printf("{\"type\":\"running\",\"phase\":\"%s\",\"reason\":\"%s\",\"count\":%d}%n",
                ready ? "runtime" : "startup", reason, count);
    }

    // ConfigData 可能在 Logback 接管前失败。只检查异常类型，不读取属性名、值或路径。
    public static void failed(Throwable failure) {
        String config = null;
        for (int i = 0; i < 24 && failure != null; i++, failure = failure.getCause()) {
            if (failure instanceof ConfigDataNotFoundException) {
                config = "CONFIG_MISSING";
                break;
            }
            if (failure instanceof BindException || failure instanceof ConfigurationPropertiesBindException)
                config = "CONFIG_BIND";
        }
        if (config != null) summary(config, 0);
        summary("START_FAILED", 0);
    }

    public static MDC.MDCCloseable job() { return MDC.putCloseable("jobRunId", Trace.random()); }

    static String frames(Throwable e) {
        return Arrays.stream(e.getStackTrace())
                .filter(f -> f.getClassName().matches("com[.]example[.]fitapp[.](common|security)[.](TransientRetry|JwtInterceptor|AdminInterceptor|GlobalExceptionHandler)"))
                .limit(3).map(f -> f.getClassName().substring(f.getClassName().lastIndexOf('.') + 1)
                        + ":" + f.getLineNumber()).collect(Collectors.joining(","));
    }

    @Override
    protected void append(ILoggingEvent event) {
        if (Boolean.TRUE.equals(EXCLUDED.get())) return;
        boolean app = event.getLoggerName().startsWith("com.example.fitapp.");
        String component = component(event.getLoggerName());
        String reason;
        long count = 0;
        if (app && event.getMessage() != null && EVENTS.contains(event.getMessage())) {
            reason = event.getMessage();
            Object[] args = event.getArgumentArray();
            if (args != null && args.length > 0 && args[0] instanceof Number value) count = value.longValue();
            if (reason.equals("PHOTO_MOUNT_MISSING") || reason.equals("JWT_DEFAULT_SECRET")) summary(reason, 0);
        } else {
            if (!event.getLevel().isGreaterOrEqual(Level.WARN)) return;
            reason = reason(event.getThrowableProxy());
            // 不将框架对单次请求的警告复制到运行文件。
            if (ready && reason.equals("UNKNOWN")) return;
            summary(component + "_" + reason, 0);
        }
        DiagnosticStore target = store;
        if (target != null) {
            target.running(component, reason, event.getLevel().toString(), count, MDC.get("jobRunId"));
        }
    }

    static final ThreadLocal<Boolean> EXCLUDED = new ThreadLocal<>();

    private static String component(String name) {
        if (name.startsWith("org.flywaydb.")) return "FLYWAY";
        if (name.startsWith("com.zaxxer.")) return "HIKARI";
        if (name.startsWith("org.apache.")) return "TOMCAT";
        if (name.startsWith("com.example.fitapp.")) return "APP";
        return "SPRING";
    }

    static String databaseReason(Throwable e) {
        String result = "UNKNOWN";
        for (int i = 0; e != null && i < 24; i++, e = e.getCause()) {
            if (e instanceof java.sql.SQLException sql) {
                String state = sql.getSQLState();
                if ("28000".equals(state) || sql.getErrorCode() == 1045) return "DB_AUTH";
                if (sql instanceof java.sql.SQLTimeoutException ||
                        sql instanceof java.sql.SQLTransientConnectionException) return "DB_TIMEOUT";
                if (state != null && state.startsWith("08")) result = "DB_CONNECTION";
            }
            if (e instanceof org.springframework.jdbc.CannotGetJdbcConnectionException) result = "DB_CONNECTION";
        }
        return result;
    }

    static String reason(IThrowableProxy e) {
        String result = "UNKNOWN";
        for (int i = 0; i < 24 && e != null; i++, e = e.getCause()) {
            if (e instanceof ThrowableProxy proxy && proxy.getThrowable() instanceof SQLException sql) {
                String reason = databaseReason(sql);
                if (!reason.equals("UNKNOWN")) return reason;
            }
            String name = e.getClassName();
            if (name.contains("Flyway")) result = "MIGRATION";
            if (name.endsWith("FlywayValidateException")) return "MIGRATION_CONFLICT";
            if (name.contains("BindException") || name.contains("PlaceholderResolution")) result = "CONFIG";
            if (name.endsWith("AccessDeniedException")) return "DIRECTORY_DENIED";
            if (name.endsWith("SQLInvalidAuthorizationSpecException")) return "DB_AUTH";
            if (name.contains("Timeout") || name.endsWith("SQLTransientConnectionException")) result = "DB_TIMEOUT";
            if (name.contains("CommunicationsException") || name.endsWith("ConnectException")) result = "DB_CONNECTION";
        }
        return result;
    }
}
