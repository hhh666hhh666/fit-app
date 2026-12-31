package com.example.fitapp.module.nativeupdate;

import com.example.fitapp.common.Result;
import com.example.fitapp.diagnostics.Trace;
import com.example.fitapp.security.JwtUtil.TokenClaims;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

@RestController
@RequestMapping("/api/native-updates/stable")
final class UpdateController {
    private final UpdateChannel channel;
    private final UpdateAccess access;
    private final ObjectMapper mapper;
    private final Set<Long> streams = new HashSet<>();

    UpdateController(UpdateChannel channel, UpdateAccess access, ObjectMapper mapper) {
        this.channel = channel;
        this.access = access;
        this.mapper = mapper;
    }

    @GetMapping
    void manifest(HttpServletRequest request, HttpServletResponse response) throws IOException {
        serve(request, response, null);
    }

    @GetMapping("/{sequence}/apk")
    void apk(@PathVariable String sequence, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (!sequence.matches("[1-9][0-9]{0,18}")
                || !request.getRequestURI().endsWith("/stable/" + sequence + "/apk")) {
            fail(request, response, 400);
            return;
        }
        try {
            serve(request, response, Long.parseLong(sequence));
        } catch (NumberFormatException invalid) {
            fail(request, response, 400);
        }
    }

    private void serve(HttpServletRequest request, HttpServletResponse response, Long requested) throws IOException {
        TokenClaims claims = (TokenClaims) request.getAttribute(TokenClaims.class.getName());
        if (!"GET".equals(request.getMethod())) {
            fail(request, response, 405);
            return;
        }
        if (request.getHeader("Range") != null) {
            fail(request, response, 416);
            return;
        }
        boolean acquired = false;
        try {
            for (int attempt = 0; attempt < 3; attempt++) {
                var state = channel.snapshot();
                var decision = access.check(claims, state);
                if (decision != UpdateAccess.Decision.ALLOWED) {
                    fail(request, response, decision == UpdateAccess.Decision.LOGIN ? 401 : 403);
                    return;
                }
                var pointer = state.current();
                if (pointer == null || requested != null && pointer.sequence() != requested) {
                    if (!state.equals(channel.snapshot())) continue;
                    if (requested == null) json(request, response, Result.success());
                    else fail(request, response, 404);
                    return;
                }
                if (requested != null && !acquired) {
                    synchronized (streams) {
                        acquired = streams.size() < 3 && streams.add(claims.userId());
                    }
                    if (!acquired) {
                        response.setHeader("Retry-After", "30");
                        fail(request, response, 429);
                        return;
                    }
                }
                try (var release = channel.open(pointer)) {
                    // 读包耗时期间账号、令牌、邀请或指针都可能改变。复核后再提交首字节。
                    if (access.check(claims, state) != UpdateAccess.Decision.ALLOWED
                            || !state.equals(channel.snapshot())) continue;
                    release.manifest().checkTime(Instant.now().getEpochSecond());
                    if (requested == null) json(request, response, Result.success(release.manifest().envelope()));
                    else stream(request, response, release);
                    return;
                } catch (IOException | GeneralSecurityException | RuntimeException failure) {
                    if (!response.isCommitted() && !state.equals(channel.snapshot())) continue;
                    throw failure;
                }
            }
            fail(request, response, 503);
        } catch (IOException | GeneralSecurityException | RuntimeException failure) {
            Trace.failure(failure);
            if (!response.isCommitted()) fail(request, response, 503);
            // 二进制响应若已提交，保留声明长度并截断。决不追加 JSON 或将原始异常交给容器打印。
        } finally {
            if (acquired) synchronized (streams) { streams.remove(claims.userId()); }
        }
    }

    private static void stream(HttpServletRequest request, HttpServletResponse response, UpdateChannel.Release release)
            throws IOException {
        // 应用全局强制响应文本使用 UTF-8。APK 是二进制，不附加字符集。
        response.setCharacterEncoding((String) null);
        response.setContentType("application/vnd.android.package-archive");
        response.setHeader("Content-Disposition", "attachment; filename=\"app.apk\"");
        long remaining = release.manifest().apkBytes();
        response.setContentLengthLong(remaining);
        var output = response.getOutputStream();
        Trace.binary(request);
        response.flushBuffer();
        var buffer = ByteBuffer.allocate(64 * 1024);
        while (remaining > 0) {
            buffer.clear().limit((int) Math.min(buffer.capacity(), remaining));
            int count = release.apk().read(buffer);
            if (count <= 0) throw new EOFException();
            output.write(buffer.array(), 0, count);
            remaining -= count;
        }
        output.flush();
        Trace.result(request, 0, response);
    }

    private void fail(HttpServletRequest request, HttpServletResponse response, int status) throws IOException {
        response.setStatus(status == 401 ? 200 : status);
        String message = switch (status) {
            case 401 -> "请重新登录后检查更新";
            case 403 -> "没有更新资格";
            case 404 -> "该版本已不可用";
            case 429 -> "请稍后重试";
            case 503 -> "更新服务暂不可用";
            default -> "请求不受支持";
        };
        json(request, response, Result.fail(status, message));
    }

    private void json(HttpServletRequest request, HttpServletResponse response, Result<?> result) throws IOException {
        request.setAttribute("traffic.code", result.code());
        Trace.result(request, result.code(), response);
        response.setContentType("application/json;charset=UTF-8");
        mapper.writeValue(response.getOutputStream(), result);
    }
}
