package com.example.fitapp.diagnostics;

import com.example.fitapp.common.BusinessException;
import com.example.fitapp.security.UserContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.catalina.connector.ClientAbortException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.util.ServletRequestPathUtils;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static com.example.fitapp.diagnostics.Trace.Outcome.*;

/** 每次请求一个实例。身份只在通过 JWT 与账号版本校验后复制，不进 MDC。 */
public final class Trace {
    enum Outcome { SUCCESS, REJECTED, NOT_FOUND, UPSTREAM, SYSTEM, CANCELLED, INTERRUPTED, UNKNOWN }
    private static final String KEY = Trace.class.getName();
    static final Set<String> ROUTES = Set.of("account", "admin", "auth", "combos", "diet",
            "exercises", "food-recognition", "foods", "plans", "schedule", "settings", "stats",
            "trash", "workouts");
    final Instant start = Instant.now();
    final long nanos = System.nanoTime();
    final AtomicBoolean done = new AtomicBoolean();
    final AtomicInteger retries = new AtomicInteger();
    final String traceId, operationId, clientType, clientVersion, method;
    volatile String route = "unknown";
    volatile String errorId, frames, template;
    volatile String errorType = "UNKNOWN";
    volatile String reason = "UNKNOWN";
    volatile Integer code;
    volatile Long subject;
    volatile boolean external, knownBusiness, binary, upstream;
    volatile Outcome evidence;

    static String normalized(HttpServletRequest req) {
        // 与 MVC 使用同一个解析器，去掉路径参数，解码后保守排除整个外部 Agent 分支。
        String path = ServletRequestPathUtils.parseAndCache(req).pathWithinApplication().elements().stream()
                .map(e -> e instanceof org.springframework.http.server.PathContainer.PathSegment s
                        ? s.valueToMatch() : e.value()).collect(java.util.stream.Collectors.joining());
        return path.replaceAll("/{2,}", "/");
    }

    Trace(HttpServletRequest req, boolean trusted) {
        this(req, trusted, normalized(req));
    }

    Trace(HttpServletRequest req, boolean trusted, String path) {
        String id = trusted ? id(req, "X-Request-Id") : null;
        traceId = id == null ? random() : id;
        operationId = id(req, "X-Operation-Id");
        String platform = single(req, "X-Client-Type");
        clientType = Set.of("H5", "ANDROID", "ADMIN").contains(platform) ? platform : "unknown";
        clientVersion = version(single(req, "X-Client-Version"));
        method = Set.of("GET", "POST", "PUT", "DELETE", "HEAD", "PATCH").contains(req.getMethod())
                ? req.getMethod() : "OTHER";
        external = path.startsWith("/api/agent/") && !path.equals("/api/agent/token");
        req.setAttribute(KEY, this);
    }

    static String random() { return UUID.randomUUID().toString().replace("-", ""); }

    static String version(String v) {
        return v != null && v.length() <= 32 && v.matches("dev|v?[0-9]+[.][0-9]+[.][0-9]+") ? v : "unknown";
    }

    private static String single(HttpServletRequest req, String name) {
        var values = req.getHeaders(name);
        if (values == null || !values.hasMoreElements()) return "";
        String first = values.nextElement();
        return values.hasMoreElements() || first == null || first.length() > 32 ? "" : first;
    }

    private static String id(HttpServletRequest req, String name) {
        String value = single(req, name);
        return value.matches("[a-f0-9]{32}") ? value : null;
    }

    static Trace of(HttpServletRequest req) { return (Trace) req.getAttribute(KEY); }

    private static Trace current() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a
                ? of(a.getRequest()) : null;
    }

    public static void authenticated(HttpServletRequest req) {
        Trace t = of(req);
        if (t != null && !t.external) t.subject = UserContext.getUserId();
    }

    public static void result(HttpServletRequest req, int code, HttpServletResponse res) {
        Trace t = of(req);
        if (t == null) return;
        t.code = code;
        t.match(req);
        t.markError(res);
    }

    public static void binary(HttpServletRequest req) {
        Trace t = of(req);
        if (t != null) t.binary = true;
    }

    public static void retried() {
        Trace t = current();
        if (t != null) t.retries.incrementAndGet();
    }

    public static void upstream() {
        Trace t = current();
        if (t != null) t.upstream = true;
    }

    public static void failure(Exception e) {
        Trace t = current();
        if (t != null) t.note(e);
    }

    void match(HttpServletRequest req) {
        Object matched = req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (!(matched instanceof String path) || !path.startsWith("/api/")) return;
        template = path;
        String group = path.substring(5).split("/", 2)[0];
        if (group.equals("agent")) {
            if (!path.equals("/api/agent/token")) external = true;
            else route = "token";
        } else if (Set.of("body", "bowel", "diary", "profile").contains(group)) {
            route = "private";
        } else if (ROUTES.contains(group)) {
            route = switch (path) {
                case "/api/account/delete" -> "closeAccount";
                case "/api/workouts" -> method.equals("POST") ? "saveWorkout" : "workouts";
                default -> path.contains("photo") || path.contains("avatar") || path.endsWith("/image")
                        || path.endsWith("/media") || path.endsWith("/thumb") ? "image" : group;
            };
        }
    }

    Long identity(boolean enabled) {
        return enabled && !external && !Set.of("unknown", "auth", "closeAccount").contains(route)
                && !Integer.valueOf(401).equals(code) ? subject : null;
    }

    public static boolean disconnected(Throwable e) {
        for (int i = 0; e != null && i < 12; i++, e = e.getCause()) {
            if (e instanceof ClientAbortException) return true;
        }
        return false;
    }

    void note(Throwable e) {
        if (disconnected(e)) evidence = CANCELLED;
        else if (e instanceof AsyncRequestNotUsableException) evidence = INTERRUPTED;
        else if (e instanceof NoResourceFoundException) evidence = NOT_FOUND;
        else if (e instanceof HttpMessageNotReadableException
                || e instanceof ErrorResponse er && er.getStatusCode().is4xxClientError()) evidence = REJECTED;
        else if (e instanceof BusinessException) knownBusiness = true;
        // 图片已开始传输时响应可能仍为 200，读取失败也不会再写入业务码。
        else if (binary && evidence == null && e != null) evidence = SYSTEM;
        if (!external && e != null && !(e instanceof BusinessException)) {
            errorType = LogEvent.classify(e);
            frames = SafeLog.frames(e);
            reason = SafeLog.databaseReason(e);
        }
    }

    Outcome outcome(int status) {
        int biz = code == null ? -1 : code;
        if (evidence == CANCELLED || evidence == INTERRUPTED) return evidence;
        if (biz == 404 || status == 404 || evidence == NOT_FOUND) return NOT_FOUND;
        if (evidence == REJECTED || status / 100 == 4 || biz == 400 || biz == 401 || biz == 403 || biz == 409)
            return REJECTED;
        if (upstream) return UPSTREAM;
        if (status / 100 == 5 || biz == 500 || biz == 503 || evidence == SYSTEM) return SYSTEM;
        if (biz == 1000 && knownBusiness) return REJECTED;
        if (status / 100 == 2 && (biz == 0 || (code == null && binary))) return SUCCESS;
        return UNKNOWN;
    }

    synchronized void markError(HttpServletResponse res) {
        if (!external && !res.isCommitted() && errorId == null && outcome(res.getStatus()) == SYSTEM) {
            errorId = random();
            res.setHeader("X-Error-Id", errorId);
        }
    }
}
