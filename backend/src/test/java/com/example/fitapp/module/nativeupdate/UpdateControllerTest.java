package com.example.fitapp.module.nativeupdate;

import com.example.fitapp.security.JwtUtil.TokenClaims;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static com.example.fitapp.module.nativeupdate.UpdateAccess.Decision.*;
import static com.example.fitapp.module.nativeupdate.UpdateFixture.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class UpdateControllerTest {
    @TempDir Path root;
    private final UpdateAccess access = mock(UpdateAccess.class);
    private final byte[] apk = new byte[130_000];
    private UpdateController controller;
    private UpdateFixture fixture;

    @BeforeEach
    void setup() throws Exception {
        fixture = new UpdateFixture(root);
        var env = new MockEnvironment();
        fixture.settings.forEach(env::setProperty);
        fixture.ready(EPOCH);
        fixture.release(1, apk, EPOCH, GRANT);
        controller = new UpdateController(new UpdateChannel(env), access, JSON);
        when(access.check(any(), any())).thenReturn(ALLOWED);
    }

    private MockHttpServletResponse download(long id, MockHttpServletResponse response) throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/native-updates/stable/1/apk");
        request.setAttribute(TokenClaims.class.getName(), new TokenClaims(id, 1, EPOCH, Long.MAX_VALUE));
        controller.apk("1", request, response);
        return response;
    }

    private MockHttpServletResponse download(long id) throws Exception {
        return download(id, new MockHttpServletResponse());
    }

    @Test
    void switchPauseAndRevokeBeforeHeaders() throws Exception {
        when(access.check(any(), any())).thenReturn(ALLOWED).thenAnswer(call -> {
            fixture.release(2, new byte[]{2}, EPOCH, GRANT);
            return ALLOWED;
        }).thenReturn(ALLOWED);
        assertThat(download(1).getStatus()).isEqualTo(404);
        fixture.release(1, apk, EPOCH, GRANT);
        when(access.check(any(), any())).thenReturn(ALLOWED, DENIED);
        assertThat(download(1).getStatus()).isEqualTo(403);
        when(access.check(any(), any())).thenReturn(ALLOWED).thenAnswer(call -> {
            fixture.empty(true, EPOCH, GRANT);
            return ALLOWED;
        });
        assertThat(download(1).getStatus()).isEqualTo(503);
    }

    @Test
    void disconnectDoesNotAppendJsonOrRetainStreamSlot() throws Exception {
        var entered = new CountDownLatch(3);
        var stop = new CountDownLatch(1);
        var failedWrites = new AtomicInteger();
        class InterruptedResponse extends MockHttpServletResponse {
            @Override public ServletOutputStream getOutputStream() {
                return new ServletOutputStream() {
                    @Override public boolean isReady() { return true; }
                    @Override public void setWriteListener(WriteListener listener) {}
                    @Override public void write(int b) throws IOException {
                        entered.countDown();
                        try {
                            stop.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        failedWrites.incrementAndGet();
                        throw new IOException();
                    }
                };
            }
        }
        try (var executor = Executors.newFixedThreadPool(3)) {
            var tasks = new java.util.ArrayList<Future<MockHttpServletResponse>>();
            try {
                for (long id : new long[]{1, 2, 3}) {
                    tasks.add(executor.submit(() -> download(id, new InterruptedResponse())));
                }
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                for (long id : new long[]{1, 4}) {
                    var denied = download(id);
                    assertThat(denied.getStatus()).isEqualTo(429);
                    assertThat(denied.getHeader("Retry-After")).isNotBlank();
                }
            } finally {
                stop.countDown();
            }
            for (var task : tasks) {
                var response = task.get();
                assertThat(response.getStatus()).isEqualTo(200);
                assertThat(response.getContentType()).isEqualTo("application/vnd.android.package-archive");
            }
        }
        assertThat(failedWrites).hasValue(3);
        assertThat(download(1).getContentAsByteArray()).isEqualTo(apk);
    }
}
