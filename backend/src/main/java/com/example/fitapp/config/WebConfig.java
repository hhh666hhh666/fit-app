package com.example.fitapp.config;

import com.example.fitapp.security.AdminInterceptor;
import com.example.fitapp.security.AgentTokenInterceptor;
import com.example.fitapp.security.JwtInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import jakarta.servlet.DispatcherType;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;
import java.util.List;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Arrays;

@Configuration
@RequiredArgsConstructor
public class WebConfig implements WebMvcConfigurer {

    private final JwtInterceptor jwtInterceptor;
    private final AgentTokenInterceptor agentTokenInterceptor;
    private final AdminInterceptor adminInterceptor;

    /**
     * 允许跨域的前端来源（逗号分隔）。默认空 = 不允许跨域。
     *
     * 同源部署（前端与 /api 同域，由同一个反代暴露）压根不需要 CORS；
     * 只有本机换别的前端开发服务器、或将来前后端真的不同域时才设它。
     */
    @Value("${fitapp.cors.allowed-origins:}")
    private String allowedOrigins;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new org.springframework.web.servlet.HandlerInterceptor() {
            @Override
            public boolean preHandle(jakarta.servlet.http.HttpServletRequest request,
                                     jakarta.servlet.http.HttpServletResponse response, Object handler) {
                response.setHeader("Cache-Control", "no-store");
                return true;
            }
        }).addPathPatterns("/api/admin/**");
        registry.addInterceptor(jwtInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns(
                        "/api/auth/login",
                        "/api/auth/register",
                        "/api/traffic/public",
                        // 外部 agent 取数只认 agent 令牌；/docs 公开、不含用户数据（ADR 0043）
                        "/api/agent/current",
                        "/api/agent/history",
                        "/api/agent/photos/**",
                        "/api/agent/docs",
                        "/swagger-ui/**",
                        "/swagger-ui.html",
                        "/v3/api-docs/**"
                );
        // 管理端：先过 JWT（上面那个），再看管理员标记（ADR 0048）。注册顺序就是执行顺序。
        registry.addInterceptor(adminInterceptor)
                .addPathPatterns("/api/admin/**");
        registry.addInterceptor(agentTokenInterceptor)
                .addPathPatterns("/api/agent/current", "/api/agent/history", "/api/agent/photos/**");
    }

    @Bean
    FilterRegistrationBean<jakarta.servlet.Filter> nativeUpdateHeaders() {
        // 在跨域、IP 限制及 JWT 校验之前写头，拒绝响应也不能进入共享缓存。
        var bean = new FilterRegistrationBean<jakarta.servlet.Filter>((request, response, chain) -> {
            var http = (jakarta.servlet.http.HttpServletResponse) response;
            http.setHeader("Cache-Control", "private, no-store");
            http.setHeader("X-Content-Type-Options", "nosniff");
            chain.doFilter(request, response);
        });
        bean.addUrlPatterns("/api/native-updates/*");
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 5);
        return bean;
    }

    @Bean
    FilterRegistrationBean<CorsFilter> apiCorsFilter() {
        String[] origins = allowedOrigins == null ? new String[0]
                : Arrays.stream(allowedOrigins.split(","))
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .toArray(String[]::new);
        var source = new UrlBasedCorsConfigurationSource();
        if (origins.length > 0) {
            var cors = new CorsConfiguration();
            cors.setAllowedOrigins(Arrays.asList(origins));
            cors.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
            cors.setAllowedHeaders(List.of("*"));
            cors.setExposedHeaders(List.of("X-Request-Id", "X-Error-Id"));
            cors.setAllowCredentials(false);
            cors.setMaxAge(3600L);
            source.registerCorsConfiguration("/**", cors);
        }
        var bean = new FilterRegistrationBean<CorsFilter>(new CorsFilter(source) {
            @Override
            protected boolean shouldNotFilterErrorDispatch() { return false; }
        });
        bean.setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ERROR);
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        bean.setEnabled(origins.length > 0);
        return bean;
    }
}
