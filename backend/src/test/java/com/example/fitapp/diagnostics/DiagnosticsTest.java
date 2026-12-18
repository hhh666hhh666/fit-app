package com.example.fitapp.diagnostics;

import jakarta.servlet.http.HttpServletRequest;
import org.apache.catalina.connector.ClientAbortException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class DiagnosticsTest {
    @Test
    void independentLoggerWritesOnlyControlledLines(@TempDir Path dir) throws Exception {
        try (DailyFiles files = new DailyFiles(dir)) {
            files.write(DailyFiles.Channel.access, LocalDate.now(ZoneOffset.UTC), written -> "{\"ok\":1}");
        }
        try (var list = Files.list(dir)) {
            Path path = list.findFirst().orElseThrow();
            assertTrue(DailyFiles.current(path.getFileName().toString(), LocalDate.now(ZoneOffset.UTC)));
            assertEquals("{\"ok\":1}\n", Files.readString(path));
        }
    }

    @Test
    void driftIsBoundedAndClockStepsRequireTwoStableInspections() {
        AtomicLong wall = new AtomicLong(1_000_000);
        AtomicLong nanos = new AtomicLong();
        var clock = new ClockGuard(wall::get, nanos::get);
        for (int i = 0; i < 1440; i++) {
            wall.addAndGet(60_006);
            nanos.addAndGet(60_000_000_000L);
            assertTrue(clock.check(true));
        }
        for (int jump : new int[]{3000, -3000}) {
            wall.addAndGet(jump);
            assertFalse(clock.check(false));
            assertFalse(clock.check(true));
            for (int i = 1; i <= 2; i++) {
                wall.addAndGet(60_000);
                nanos.addAndGet(60_000_000_000L);
                assertFalse(clock.check(false));
                assertEquals(i == 2, clock.check(true));
            }
            assertTrue(clock.check(false));
        }
    }

    @Test
    void lateEntryAndMidnightDoNotAbortFollowingWrites(@TempDir Path dir) throws Exception {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        try (DailyFiles files = new DailyFiles(dir)) {
            assertTrue(files.write(DailyFiles.Channel.access, today.minusDays(1), now -> "first"));
            assertFalse(files.write(DailyFiles.Channel.access, today, now -> null));
            assertTrue(files.write(DailyFiles.Channel.access, today, now -> "next"));
        }
        assertEquals(java.util.List.of("first", "next"), Files.readAllLines(dir.resolve("access-" + today + ".0.log")));
        assertFalse(Files.exists(dir.resolve("access-" + today.minusDays(1) + ".0.log")));
    }

    @Test
    void emptyCrashProbeDoesNotBlockRecoveryButUnsafeFilesDo(@TempDir Path dir) throws Exception {
        var today = LocalDate.now(ZoneOffset.UTC);
        try (DailyFiles files = new DailyFiles(dir)) {
            Path probe = Files.createFile(dir.resolve("probe-1.tmp"));
            assertTrue(files.checkDirectory(today));
            Files.writeString(probe, "unexpected");
            assertFalse(files.checkDirectory(today));
            Files.delete(probe);
            for (LocalDate date : java.util.List.of(today.plusDays(1), today.minusDays(13))) {
                Path invalid = Files.createFile(dir.resolve("access-" + date + ".0.log"));
                assertEquals(date.isBefore(today), files.checkDirectory(today));
                Files.delete(invalid);
            }
            assertTrue(files.checkDirectory(today));
        }
    }

    @Test
    void eventCountsAcceptLongButNeverParseFreeText() {
        var store = org.mockito.Mockito.mock(DiagnosticStore.class);
        var event = new ch.qos.logback.classic.spi.LoggingEvent();
        event.setLoggerName("com.example.fitapp.module.trash.service.TrashCleaner");
        event.setLevel(ch.qos.logback.classic.Level.INFO);
        event.setMessage("TRASH_CLEANED");
        Object[] values = {3_000_000_000L};
        event.setArgumentArray(values);
        DiagnosticStore previous = SafeLog.store;
        SafeLog.store = store;
        try {
            var appender = new SafeLog();
            appender.append(event);
            org.mockito.Mockito.verify(store).running("APP", "TRASH_CLEANED", "INFO", 3_000_000_000L, null);
            values[0] = "synthetic-only";
            appender.append(event);
            org.mockito.Mockito.verify(store).running("APP", "TRASH_CLEANED", "INFO", 0L, null);
        } finally {
            SafeLog.store = previous;
        }
    }

    @Test
    void thumbsUseImageRoute() {
        var req = new MockHttpServletRequest("GET", "/api/trash/12/thumb");
        var trace = new Trace(req, false);
        match(trace, req, "/api/trash/{id}/thumb");
        assertEquals("image", trace.route);
    }

    @Test
    void databaseFailureUsesStructuredStateOnly() {
        var failure = new java.sql.SQLException("synthetic password must not escape", "28000", 1045);
        assertEquals("DB_TIMEOUT", SafeLog.databaseReason(new RuntimeException(
                new java.sql.SQLTransientConnectionException("synthetic-only"))));
        assertEquals("DB_AUTH", SafeLog.reason(new ch.qos.logback.classic.spi.ThrowableProxy(failure)));
    }

    @Test
    void asyncCompletionAndDispatchShareOneTrace() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/account");
        request.setServletPath("/api/account");
        request.setAsyncSupported(true);
        var response = new MockHttpServletResponse();
        var store = org.mockito.Mockito.mock(DiagnosticStore.class);
        org.slf4j.MDC.put("traceId", "outer");
        try {
            RequestTracking.dispatch(request, response, (req, res) -> {
                assertEquals(response.getHeader("X-Request-Id"), org.slf4j.MDC.get("traceId"));
                req.startAsync(req, res);
            }, store);
            assertEquals("outer", org.slf4j.MDC.get("traceId"));
            org.mockito.Mockito.verifyNoInteractions(store);
            request.getAsyncContext().complete();
            org.mockito.Mockito.verify(store).finish(Trace.of(request), 200);
        } finally {
            org.slf4j.MDC.clear();
        }
    }

    @Test
    void writeWindowUsesStartButOldArchivesRemainValid() {
        Instant start = Instant.parse("2026-11-30T23:59:55Z");
        assertTrue(DiagnosticStore.withinWindow(start, start.plusSeconds(3600)));
        assertFalse(DiagnosticStore.withinWindow(start, start.plusSeconds(3600).plusNanos(1)));
        assertFalse(DiagnosticStore.withinWindow(start, start.minusSeconds(1)));
        LocalDate day = LocalDate.parse("2026-12-14");
        assertTrue(DailyFiles.current("error-2026-12-01.0.log.gz", day));
        assertTrue(DailyFiles.current("access-2026-12-02.0.log", day));
        assertFalse(DailyFiles.current("access-2026-12-15.0.log", day));
    }

    @Test
    void onlyVerifiedRoutesAndSingleHeaders() {
        var req = new MockHttpServletRequest("GET", "/api/account");
        String forged = "a".repeat(32);
        req.addHeader("X-Request-Id", forged);
        req.addHeader("X-Operation-Id", forged);
        req.addHeader("X-Operation-Id", forged);
        req.addHeader("X-Client-Version", "v1.2.3?password");
        var trace = new Trace(req, false);
        assertNotEquals(forged, trace.traceId);
        assertNull(trace.operationId);
        assertEquals("unknown", trace.clientVersion);
        trace.subject = 42L;
        assertNull(trace.identity(true));
        match(trace, req, "/api/account/delete");
        assertNull(trace.identity(true));
        match(trace, req, "/api/diary/{id}");
        assertEquals("private", trace.route);
        assertEquals(42L, trace.identity(true));
        assertNull(trace.identity(false));
        assertEquals(forged, new Trace(req, true).traceId);
    }

    private void match(Trace trace, HttpServletRequest req, String path) {
        req.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, path);
        trace.match(req);
    }

    @Test
    void classificationKeepsProtocolAndOnlyMarksSystemErrors() {
        var req = new MockHttpServletRequest("POST", "/api/workouts");
        var res = new MockHttpServletResponse();
        var t = new Trace(req, false);
        for (int code : new int[]{400, 401, 403, 404, 409}) {
            Trace.result(req, code, res);
            assertNull(t.errorId);
            assertEquals(code == 404 ? Trace.Outcome.NOT_FOUND : Trace.Outcome.REJECTED, t.outcome(200));
        }
        t.upstream = true;
        Trace.result(req, 500, res);
        assertEquals(Trace.Outcome.UPSTREAM, t.outcome(200));
        assertNull(t.errorId);
        t.upstream = false;
        Trace.result(req, 503, res);
        assertEquals(Trace.Outcome.SYSTEM, t.outcome(200));
        assertEquals(t.errorId, res.getHeader("X-Error-Id"));
        t.note(new IOException("private"));
        assertEquals(Trace.Outcome.SYSTEM, t.outcome(200));
        t.note(new ClientAbortException("private"));
        assertEquals(Trace.Outcome.CANCELLED, t.outcome(200));
    }

    @Test
    void excludesExternalAgentAndDoesNotRewriteCommittedHeaders() {
        for (String path : new String[]{"/api/agent/current", "/api/agent;v=1/history",
                "/api/%61gent/photos/12", "/api/agent/docs"}) {
            var req = new MockHttpServletRequest("GET", path);
            var trace = new Trace(req, false);
            assertTrue(trace.external);
            Trace.result(req, 500, new MockHttpServletResponse());
            assertNull(trace.errorId);
        }
        var req = new MockHttpServletRequest("GET", "/api/agent/token");
        var trace = new Trace(req, false);
        var res = new MockHttpServletResponse();
        res.setCommitted(true);
        Trace.result(req, 500, res);
        assertFalse(trace.external);
        assertNull(trace.errorId);
    }
}
