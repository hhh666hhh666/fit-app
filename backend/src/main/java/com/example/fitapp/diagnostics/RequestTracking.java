package com.example.fitapp.diagnostics;

import com.example.fitapp.common.Result;
import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.catalina.valves.ValveBase;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.MethodParameter;
import org.springframework.core.Ordered;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.*;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import java.io.IOException;
import java.util.EnumSet;

@Configuration
@ConditionalOnProperty(name = "fitapp.diagnostics.enabled", havingValue = "true")
public class RequestTracking {
    private static final String TRUSTED = RequestTracking.class.getName();

    // native 转发策略会重写 remoteAddr。只核对 TCP 对端，绝不按转发头判断。
    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> peerCheck(
            @Value("${fitapp.diagnostics.peer:}") String peer) {
        return factory -> factory.addContextValves(new ValveBase(true) {
            @Override
            public void invoke(org.apache.catalina.connector.Request req,
                               org.apache.catalina.connector.Response res) throws IOException, ServletException {
                if (!peer.isBlank() && peer.equals(req.getPeerAddr())) req.setAttribute(TRUSTED, true);
                getNext().invoke(req, res);
            }
        });
    }

    @Bean
    DiagnosticStore diagnosticStore(@Value("${fitapp.diagnostics.identity:false}") boolean identity,
                                    @Value("${fitapp.version:dev}") String version, LogIndex index,
                                    @Value("${fitapp.logs.query:false}") boolean query) {
        return new DiagnosticStore(identity, version, index, query);
    }

    @Bean
    FilterRegistrationBean<Filter> traceFilter(DiagnosticStore store) {
        var bean = new FilterRegistrationBean<Filter>((request, response, chain) ->
                dispatch((HttpServletRequest) request, (HttpServletResponse) response, chain, store));
        bean.setDispatcherTypes(EnumSet.of(DispatcherType.REQUEST, DispatcherType.ASYNC, DispatcherType.ERROR));
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        return bean;
    }

    static boolean excluded(String path) {
        return path.equals("/api/admin/logs") || path.startsWith("/api/admin/logs/")
                || path.equals("/api/diagnostics/client") || path.startsWith("/api/traffic/");
    }

    private static final String EXCLUDED = RequestTracking.class.getName() + ".excluded";

    static void dispatch(HttpServletRequest req, HttpServletResponse res, FilterChain chain, DiagnosticStore store)
            throws ServletException, IOException {
        Trace trace = Trace.of(req);
        if (trace == null && req.getDispatcherType() == DispatcherType.REQUEST
                && !"OPTIONS".equals(req.getMethod()) && req.getServletPath().startsWith("/api/")) {
            try {
                String path = Trace.normalized(req);
                if (excluded(path)) req.setAttribute(EXCLUDED, true);
                else trace = new Trace(req, Boolean.TRUE.equals(req.getAttribute(TRUSTED)), path);
            } catch (RuntimeException ignored) {
                // 路径解析或头异常交给原处理链，诊断不改变请求。
            }
        }
        if (trace == null) {
            if (Boolean.TRUE.equals(req.getAttribute(EXCLUDED))) {
                SafeLog.EXCLUDED.set(true);
                try {
                    chain.doFilter(req, res);
                } finally {
                    SafeLog.EXCLUDED.remove();
                }
            } else chain.doFilter(req, res);
            return;
        }
        String previous = MDC.get("traceId");
        boolean escaped = false;
        if (trace.external) SafeLog.EXCLUDED.set(true);
        if (!trace.external) MDC.put("traceId", trace.traceId);
        try {
            if (!res.isCommitted() && !trace.external) res.setHeader("X-Request-Id", trace.traceId);
            chain.doFilter(req, res);
        } catch (Exception e) {
            escaped = true;
            trace.note(e);
            if (trace.evidence == null) trace.evidence = Trace.Outcome.SYSTEM;
            trace.markError(res);
            throw e;
        } finally {
            SafeLog.EXCLUDED.remove();
            if (previous == null) MDC.remove("traceId");
            else MDC.put("traceId", previous);
            trace.match(req);
            trace.markError(res);
            if (req.isAsyncStarted()) {
                try {
                    req.getAsyncContext().addListener(new Completion(trace, res, store));
                } catch (IllegalStateException alreadyComplete) {
                    store.finish(trace, res.getStatus());
                }
            } else if (req.getDispatcherType() != DispatcherType.ASYNC) {
                store.finish(trace, escaped && !res.isCommitted() && res.getStatus() < 400
                        ? HttpServletResponse.SC_INTERNAL_SERVER_ERROR : res.getStatus());
            }
        }
    }

    private record Completion(Trace trace, HttpServletResponse response, DiagnosticStore store)
            implements AsyncListener {
        public void onComplete(AsyncEvent e) { store.finish(trace, response.getStatus()); }
        public void onStartAsync(AsyncEvent e) { e.getAsyncContext().addListener(this); }
        public void onTimeout(AsyncEvent e) { trace.evidence = Trace.Outcome.INTERRUPTED; }
        public void onError(AsyncEvent e) {
            trace.note(e.getThrowable());
            if (trace.evidence == null) trace.evidence = Trace.Outcome.SYSTEM;
        }
    }

    @RestControllerAdvice
    static class ResultAdvice implements ResponseBodyAdvice<Object> {
        public boolean supports(MethodParameter p, Class<? extends HttpMessageConverter<?>> c) { return true; }

        public Object beforeBodyWrite(Object body, MethodParameter p, MediaType media,
                Class<? extends HttpMessageConverter<?>> converter, ServerHttpRequest req, ServerHttpResponse res) {
            if (req instanceof ServletServerHttpRequest request && res instanceof ServletServerHttpResponse response) {
                var servlet = request.getServletRequest();
                Trace t = Trace.of(servlet);
                if (body instanceof Result<?> result) Trace.result(servlet, result.code(), response.getServletResponse());
                else if (t != null) t.binary = body instanceof byte[] || body instanceof org.springframework.core.io.Resource;
            }
            return body;
        }
    }
}
