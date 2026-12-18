package com.example.fitapp.diagnostics;

import com.example.fitapp.common.Result;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import java.util.Collections;

/** 所有入口均由 WebConfig 的 JWT 和管理员拦截器保护。 */
@RestController
@RequestMapping("/api/admin/logs")
class LogController {
    private final ObjectProvider<DiagnosticStore> store;
    private final LogIndex guard;
    private final ErrorIndex errors;
    private final RequestLookup lookup;
    private final LogStatus status;
    private final boolean query, change;
    private final String origin;
    @Value("${fitapp.logs.audit:false}")
    private boolean audit;
    @Value("${fitapp.logs.receive:false}")
    private boolean receive;

    private Result<?> summary(ErrorIndex.Action action, long start, Object value) {
        if (audit) errors.audit(action, start, guard.requireReady());
        return Result.success(value);
    }

    LogController(ObjectProvider<DiagnosticStore> store, LogIndex guard, ErrorIndex errors, RequestLookup lookup,
                  LogStatus status, @Value("${fitapp.logs.query:false}") boolean query,
                  @Value("${fitapp.logs.change:false}") boolean change,
                  @Value("${fitapp.logs.origin:}") String origin) {
        this.store = store;
        this.guard = guard;
        this.errors = errors;
        this.lookup = lookup;
        this.status = status;
        this.query = query;
        this.change = change;
        this.origin = origin;
    }

    record Status(long sampled, DiagnosticStore.Health capture, LogStatus.Cleanup file, LogStatus.Cleanup db,
                  boolean receive, boolean indexing, boolean ready, long dropped, long since) {}
    private final long started = System.currentTimeMillis();

    @GetMapping("/status")
    Result<?> status() {
        if (!query) return disabled();
        long now = System.currentTimeMillis();
        var current = store.getIfAvailable();
        boolean ready = guard.ready();
        var result = new Status(now, current == null ? null : current.health(),
                status.cleanup("file", now / 1000), status.cleanup("db", now / 1000),
                receive, guard.enabled, ready, guard.dropped.sum(), started);
        // 巡检失败时仍提供只读健康摘要；其他查询和修改继续要求有效审计。
        return ready && status.extraReady() ? summary(ErrorIndex.Action.STATUS, now, result) : Result.success(result);
    }

    @GetMapping("/overview")
    Result<?> overview() {
        long now = System.currentTimeMillis();
        if (!query) return disabled();
        var current = store.getIfAvailable();
        return current == null ? Result.fail(503, "追踪已关闭，今日数据缺失")
                : summary(ErrorIndex.Action.OVERVIEW, now, current.overview.today(now));
    }

    @PostMapping("/requests")
    Result<?> requests(@RequestBody RequestLookup.Query body) {
        if (!query) return disabled();
        var current = store.getIfAvailable();
        if (current == null || !current.healthy()) return degraded();
        return summary(ErrorIndex.Action.REQUESTS, System.currentTimeMillis(), lookup.find(body));
    }

    record Search(ErrorIndex.Page page, boolean editable, long dropped, long evicted) {}

    @PostMapping("/errors")
    Result<?> search(@RequestBody ErrorIndex.Filter filter) {
        if (!query) return disabled();
        var lease = guard.requireReady();
        long now = System.currentTimeMillis();
        var page = errors.search(filter, now);
        lease.check();
        // 兼容旧管理端的 evicted 字段。索引已取消自动淘汰。
        return summary(filter.group() == null ? ErrorIndex.Action.ERRORS : ErrorIndex.Action.DETAILS,
                now, new Search(page, change, guard.dropped.sum(), 0L));
    }

    @PostMapping(value = "/state", consumes = "application/json")
    Result<?> state(HttpServletRequest request, @RequestBody JsonNode body) {
        if (!query || !change) return disabled();
        if (!trusted(request, origin)) return Result.fail(400, "管理端来源校验失败");
        if (!body.isObject() || body.size() != 3 || !body.path("group").asText().matches("[a-f0-9]{64}")
                || !body.path("group").isTextual() || !body.path("revision").isIntegralNumber()
                || !body.path("revision").canConvertToLong() || body.path("revision").longValue() < 0)
            throw new IllegalArgumentException();
        var update = new ErrorIndex.Change(body.get("group").textValue(),
                ErrorIndex.State.valueOf(body.path("state").asText()), body.get("revision").longValue());
        var lease = guard.requireReady();
        boolean changed = audit ? errors.auditedChange(update, System.currentTimeMillis(), lease)
                : errors.change(update, lease);
        return changed ? Result.success() : Result.fail(409, "异常组已变化，请刷新后重新决定");
    }

    static boolean trusted(HttpServletRequest request, String origin) {
        var auth = Collections.list(request.getHeaders("Authorization"));
        var origins = Collections.list(request.getHeaders("Origin"));
        var site = Collections.list(request.getHeaders("Sec-Fetch-Site"));
        return origin.matches("https?://[a-zA-Z0-9.-]+(:[0-9]{1,5})?")
                && auth.size() == 1 && auth.getFirst().matches("Bearer [a-zA-Z0-9_.-]+")
                && origins.size() == 1 && origins.getFirst().equals(origin)
                && (site.isEmpty() || site.size() == 1 && site.getFirst().equals("same-origin"));
    }

    private Result<?> disabled() { return Result.fail(503, "此功能未开启"); }

    @ExceptionHandler({IllegalArgumentException.class, org.springframework.http.converter.HttpMessageNotReadableException.class})
    Result<?> invalid() { return Result.fail(400, "请检查编号、筛选条件和时间范围"); }

    @ExceptionHandler(Exception.class)
    Result<?> degraded() { return Result.fail(503, "服务降级，请检查采集与清理状态后重试"); }
}
