package com.example.fitapp.insights;

import com.example.fitapp.common.Result;
import com.example.fitapp.module.auth.vo.LoginVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.core.MethodParameter;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.*;
import org.springframework.web.servlet.config.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import java.time.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

@RestControllerAdvice
@RequiredArgsConstructor
class TrafficMonitor implements WebMvcConfigurer, HandlerInterceptor, ResponseBodyAdvice<Object> {
    private static final String START = "traffic.start", CODE = "traffic.code", ACTOR = "fit.authenticatedId";
    private final JdbcTemplate db;
    private final ClientAddress address;
    private final ObjectMapper mapper;
    private final Volume volume;
    private final LongAdder dropped = new LongAdder();

    static LocalDateTime now() {
        return LocalDateTime.now(ZoneId.of("Asia/Shanghai"));
    }

    boolean skipOptional() {
        if (!volume.low()) return false;
        dropped.increment();
        return true;
    }

    long lost() {
        return dropped.sum();
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).order(-10).addPathPatterns("/api/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) throws Exception {
        if ("OPTIONS".equals(req.getMethod()) || req.getAttribute(START) != null) return true;
        String ip = address.get(req);
        if (!ip.isEmpty() && Boolean.TRUE.equals(db.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM ip_block WHERE ip=?)", Boolean.class, ip))) {
            if (!"private, no-store".equals(res.getHeader("Cache-Control"))) {
                res.setHeader("Cache-Control", "no-store");
            }
            res.setStatus(403);
            res.setContentType("application/json;charset=UTF-8");
            record(req, "BLOCK", ip, 403, 0);
            mapper.writeValue(res.getWriter(), Result.fail(403, "该 IP 已被限制访问"));
            return false;
        }
        if (handler instanceof HandlerMethod) req.setAttribute(START, System.nanoTime());
        return true;
    }

    @Override
    public boolean supports(MethodParameter type, Class<? extends HttpMessageConverter<?>> converter) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter type, MediaType media,
                                  Class<? extends HttpMessageConverter<?>> converter,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        if (request instanceof ServletServerHttpRequest r && body instanceof Result<?> result) {
            r.getServletRequest().setAttribute(CODE, result.code());
            if (result.data() instanceof LoginVO login) r.getServletRequest().setAttribute(ACTOR, login.userId());
        }
        return body;
    }

    static String action(HttpServletRequest req) {
        Object pattern = req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return req.getMethod() + " " + (pattern == null ? "unknown" : pattern);
    }

    @Override
    public void afterCompletion(HttpServletRequest req, HttpServletResponse res, Object handler, Exception ex) {
        if (!(req.getAttribute(START) instanceof Long start)) return;
        String route = action(req);
        if (route.contains(" /api/traffic/") || route.contains(" /api/diagnostics/")
                || req.getAttribute("traffic.audited") != null) return;
        int code = req.getAttribute(CODE) instanceof Integer c ? c : res.getStatus() >= 400 ? res.getStatus() : 0;
        if (code == 0 && route.equals("POST /api/account/delete")) return;
        if (code == 0 && ex == null && route.startsWith("GET /api/") && !route.startsWith("GET /api/admin/")
                && skipOptional()) return;
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        record(req, "API", address.get(req), ex == null ? code : 500, elapsed);
    }

    private void record(HttpServletRequest req, String kind, String ip, int code, long elapsed) {
        try {
            db.update("""
                    INSERT INTO traffic_event(happened,kind,ip,user_id,action,result_code,elapsed_ms)
                    VALUES(?,?,?,?,?,?,?)
                    """, now(), kind, ip, req.getAttribute(ACTOR), action(req), code, elapsed);
        } catch (DataAccessException ignored) {
            // 账号刚注销等情况下丢弃事件，不改变已经完成的业务结果。
            dropped.increment();
        }
    }
}
