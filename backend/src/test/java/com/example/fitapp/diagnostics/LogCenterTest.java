package com.example.fitapp.diagnostics;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.file.*;
import java.sql.SQLException;
import java.time.*;
import java.util.Set;
import java.util.zip.GZIPOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.*;

class LogCenterTest {
    @TempDir Path root;

    @Test
    void sameOriginOnly() {
        String origin = "https://admin.test:444";
        var request = new MockHttpServletRequest();
        request.addHeader("Host","admin.test:444");
        request.addHeader("Authorization","Bearer opaque");
        assertThat(LogController.trusted(request,origin)).isFalse();
        for (String invalid : Set.of("null","https://admin.test","http://admin.test:444",origin+","+origin)) {
            request.addHeader("Origin",invalid);
            assertThat(LogController.trusted(request,origin)).isFalse();
            request.removeHeader("Origin");
        }
        request.addHeader("Origin",origin);
        assertThat(LogController.trusted(request,origin)).isTrue();
        request.addHeader("Sec-Fetch-Site","same-site");
        assertThat(LogController.trusted(request,origin)).isFalse();
        request.removeHeader("Sec-Fetch-Site");
        request.addHeader("Sec-Fetch-Site","same-origin");
        assertThat(LogController.trusted(request,origin)).isTrue();
        request.addHeader("Origin",origin);
        assertThat(LogController.trusted(request,origin)).isFalse();
        request.removeHeader("Origin");
        request.addHeader("Origin",origin);
        request.removeHeader("Authorization");
        assertThat(LogController.trusted(request,origin)).isFalse();
    }

    @Test
    void failedInspectionRequiresNewEvidence() throws Exception {
        long now = Instant.now().getEpochSecond();
        Files.createFile(root.resolve("db-required"));
        Files.writeString(root.resolve("db"), "db " + (now - (now-300)%3600) + " " + now + " " + now + " OK 0");
        Files.writeString(root.resolve("retention"), now + " " + (now+3600) + " 0 0 0 0 0 0 0");
        ErrorIndex db = org.mockito.Mockito.mock(ErrorIndex.class);
        var guard = new LogIndex(new LogStatus(root), db, true);
        try {
            guard.inspect();
            assertThat(guard.ready()).isTrue();
            org.mockito.Mockito.doThrow(new IllegalStateException()).when(db).inspect(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any());
            guard.inspect();
            assertThat(guard.ready()).isFalse();
            org.mockito.Mockito.reset(db);
            guard.inspect();
            assertThat(guard.ready()).isFalse();
        } finally {
            guard.close();
        }
    }

    private Trace trace(String path) {
        var req = new MockHttpServletRequest("GET",path);
        req.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE,path);
        Trace t = new Trace(req,false);
        t.match(req);
        t.frames = "AdminInterceptor:42";
        return t;
    }

    @Test
    void mappingAndPrivacy() {
        assertThat(LogEvent.ROUTES.values()).doesNotHaveDuplicates();
        assertThat(LogEvent.classify(new IOException(new SQLException()))).isEqualTo("DATABASE");
        assertThat(LogEvent.classify(new IOException())).isEqualTo("IO");
        assertThat(LogEvent.classify(new SocketTimeoutException())).isEqualTo("TIMEOUT");
        var t = trace("/api/account");
        var first = LogEvent.capture(t, 1, "1.0.0",500,0);
        t.frames = "AdminInterceptor:43";
        assertThat(first.fingerprint()).isEqualTo(LogEvent.capture(t,2,"2.0.0",503,10).fingerprint())
                .isNotEqualTo(LogEvent.capture(trace("/api/account/avatars"),1,"dev",500,0).fingerprint());
        assertThat(LogEvent.capture(trace("/api/unknown"),1,"dev",500,0)).isNull();
        var privateEvent = LogEvent.capture(trace("/api/diary"),1,"dev",500,0);
        assertThat(privateEvent.route()).isEqualTo("private");
        assertThat(privateEvent.frames()).isNull();
        assertThat(SafeFields.frames("private","AdminInterceptor:42")).isNull();
        assertThat(SafeFields.frames("get.account","Secret:42")).isNull();
        for (String path : Set.of("/api/admin/logs","/api/admin//logs/errors","/api/admin/%6cogs;x/state",
                "/api/diagnostics/client")) {
            var req = new MockHttpServletRequest("POST",path);
            req.setServletPath(path);
            assertThat(RequestTracking.excluded(Trace.normalized(req))).isTrue();
            try {
                RequestTracking.dispatch(req, new org.springframework.mock.web.MockHttpServletResponse(),
                        (request,response) -> assertThat(Trace.of(req)).isNull(), null);
            } catch (Exception failure) { throw new AssertionError(failure); }
        }
    }

    @Test
    void terminalCountersAcrossMidnight() {
        long midnight = Instant.parse("2026-12-13T16:00:00Z").toEpochMilli();
        var counters = new Overview(midnight-120000);
        counters.record(midnight-60000, Trace.Outcome.SUCCESS,false);
        counters.record(midnight-1000, Trace.Outcome.REJECTED,false);
        counters.record(midnight-1, Trace.Outcome.SYSTEM,true);
        var day = counters.today(midnight-1);
        assertThat(day.requests()).isEqualTo(3);
        assertThat(day.errors()).isOne();
        assertThat(day.slow()).isOne();
        assertThat(day.hours()).containsExactly(new Overview.Hour(midnight-120000,midnight,1));
        counters.record(midnight,Trace.Outcome.SUCCESS,false);
        assertThat(counters.today(midnight).requests()).isOne();
        assertThat(counters.today(midnight).errors()).isZero();
    }

    @Test
    void gatesAreIndependentAndExpire() throws Exception {
        long hour = 1705190400;
        var status = new LogStatus(root);
        assertThat(ErrorIndex.expiry(1704153300000L,1704153300000L)).isEqualTo(hour*1000);
        assertThat(ErrorIndex.expiry(1704153900000L,1704153900000L)).isEqualTo(hour*1000+ErrorIndex.DAY);
        assertThatThrownBy(() -> ErrorIndex.expiry(1,3600002)).isInstanceOf(IllegalArgumentException.class);
        assertThat(status.cleanup("file",hour).code()).isEqualTo("UNKNOWN");
        Files.writeString(root.resolve("file"),"file 1705190400 1705190410 1705190410 OK 1");
        Files.writeString(root.resolve("db"),"db 1705190700 1705190710 0 TIMEOUT 0");
        assertThat(status.cleanup("db",hour+320).code()).isEqualTo("TIMEOUT");
        assertThat(status.cleanup("file",hour+320).code()).isEqualTo("OK");
        assertThat(status.cleanup("file",hour).code()).isEqualTo("UNKNOWN");
        assertThat(status.cleanup("file",hour+6900).code()).isEqualTo("UNKNOWN");
        Files.writeString(root.resolve("db"),"db 1705190700 1705190710 1705190710 OK 0");
        Files.createFile(root.resolve("db-required"));
        Files.writeString(root.resolve("retention"),"1705190400 1705191000 0 0 0 0 336 0 1");
        assertThat(status.ready(hour+320,0)).isNotNull();
        assertThat(status.ready(hour+320,hour)).isNull();
        assertThat(status.ready(hour+600,0)).isNull();
    }

    @Test
    void boundedLookupNeverJoinsUnknownSubjects() throws Exception {
        long end = System.currentTimeMillis();
        Instant time = Instant.ofEpochMilli(end-1000);
        String op = Trace.random(), trace = Trace.random(), error = Trace.random();
        String row = """
                {"schemaVersion":1,"type":"access","time":"%s","route":"private","traceId":"%s","operationId":"%s","errorId":"%s","userId":87654321,"outcome":"SYSTEM","durationMs":42,"url":"secret","frames":"secret"}
                """.formatted(time,trace,op,error);
        Path current = Files.createDirectory(root.resolve("current"));
        Path file = current.resolve("access-"+time.atZone(ZoneOffset.UTC).toLocalDate()+".0.log");
        var lookup = new RequestLookup(current);
        var query = new RequestLookup.Query(RequestLookup.Kind.OPERATION,op,end-3600000,end);
        Files.writeString(file,row);
        try (var gz = new GZIPOutputStream(Files.newOutputStream(file.resolveSibling(file.getFileName()+".gz")))) {
            gz.write(row.replace(trace,Trace.random()).replace(error,Trace.random()).getBytes(UTF_8));
        }
        var hits = lookup.find(query);
        assertThat(hits.rows()).hasSize(2);
        assertThat(new ObjectMapper().writeValueAsString(hits)).doesNotContain("secret","userId","87654321","frames");
        assertThat(lookup.find(new RequestLookup.Query(RequestLookup.Kind.TRACE,trace,query.start(),end)).rows()).hasSize(1);
        assertThat(lookup.find(new RequestLookup.Query(RequestLookup.Kind.ERROR,error,query.start(),end)).rows()).hasSize(1);
        for (String bad : new String[]{row.replace("87654321","1"),row.replace("87654321","null"),
                row.repeat(101),row+"{",row.replace("schemaVersion","legacy")}) {
            Files.writeString(file,bad);
            var blocked = lookup.find(query);
            assertThat(blocked.code()).isEqualTo("UNVERIFIED");
            assertThat(blocked.rows()).isEmpty();
        }
        assertThatThrownBy(() -> lookup.find(new RequestLookup.Query(query.kind(),"../",query.start(),end)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> lookup.find(new RequestLookup.Query(query.kind(),op,end-14*ErrorIndex.DAY,end-14*ErrorIndex.DAY+1)))
                .isInstanceOf(ErrorIndex.Expired.class);
        Files.move(current,root.resolve("isolated"));
        Files.createDirectory(current);
        assertThat(lookup.find(query).rows()).isEmpty();
    }

    @Test
    void partialScanSkipsBadRowsAndFragmentsButNeverLinksSubjects() throws Exception {
        long now = System.currentTimeMillis();
        long at = now - 5000 - now % 1000;
        Instant time = Instant.ofEpochMilli(at);
        String prefix = "access-" + time.atZone(ZoneOffset.UTC).toLocalDate() + ".";
        String target = Trace.random(), op = Trace.random(), error = Trace.random();
        String row = """
                {"schemaVersion":1,"type":"access","time":"%s","route":"private","traceId":"%s","operationId":"%s","errorId":"%s","userId":42,"outcome":"SYSTEM","durationMs":12}
                """.formatted(time,target,op,error);
        var lookup = new RequestLookup(root);
        long start = now - 3600000, end = now + 2000;
        var trace = new RequestLookup.Query(RequestLookup.Kind.TRACE,target,start,end);
        var operation = new RequestLookup.Query(RequestLookup.Kind.OPERATION,op,start,end);
        Path first = root.resolve(prefix+"0.log"), later = root.resolve(prefix+"1.log");
        Files.writeString(later,row);
        assertThat(lookup.find(trace).code()).isEqualTo("OK");
        for (String bad : new String[]{"{",row.replace("schemaVersion\":1","schemaVersion\":0"),
                "invalid\n","x".repeat(32769)+"\n"}) {
            Files.writeString(first,bad);
            var matches = lookup.find(trace);
            assertThat(matches.code()).isEqualTo("PARTIAL");
            assertThat(matches.rows()).hasSize(1);
            assertThat(lookup.find(operation).code()).isEqualTo("UNVERIFIED");
            assertThat(lookup.find(operation).rows()).isEmpty();
        }
        Files.writeString(first,"{}\n"+row);
        assertThat(lookup.find(trace).rows()).hasSize(2);
        Files.delete(first);
        Files.writeString(root.resolve(prefix+"0.log.12345.tmp"),row);
        var byError = lookup.find(new RequestLookup.Query(RequestLookup.Kind.ERROR,error,start,end));
        assertThat(byError.code()).isEqualTo("PARTIAL");
        assertThat(byError.rows()).hasSize(1);
        assertThat(lookup.find(operation).rows()).isEmpty();
        Files.writeString(root.resolve(prefix+"2.log"),row.replace(target,Trace.random()));
        long last = at+1;
        Files.writeString(root.resolve(prefix+"10.log"),row.replace(target,Trace.random())
                .replace(time.toString(),Instant.ofEpochMilli(last).toString()));
        var miss = lookup.find(new RequestLookup.Query(RequestLookup.Kind.TRACE,Trace.random(),start,end));
        assertThat(miss.rows()).isEmpty();
        assertThat(miss.resume()).isEqualTo(last);
        assertThatThrownBy(() -> lookup.find(new RequestLookup.Query(trace.kind(),target,start,now+60000)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> lookup.find(new RequestLookup.Query(trace.kind(),target,now-ErrorIndex.DAY,end)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
