package com.example.fitapp.diagnostics;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;

class ReportingTest {
    static final String BODY = """
            {"type":"UNHANDLED_REJECTION","id":"0123456789abcdef0123456789abcdef","version":"1.0.0",
             "route":"client.photo","actions":["client.photo","private"],
             "frames":[{"module":"app","asset":"assets/main-abc.js","line":4,"column":9}]}
            """;

    static ClientReports client() {
        var reports = new ClientReports(null);
        reports.key = "a".repeat(64);
        reports.previous = "NONE";
        reports.assets = "1.0.0=assets/main-abc.js";
        return reports;
    }

    @Test void strictPayloadAndRotation() throws Exception {
        var json = new ObjectMapper();
        var c = client();
        var node = json.readTree(BODY);
        var first = c.parse(node, 1);
        assertThat(first.frames()).isEqualTo("app:4:9");
        assertThat(first.key()).hasSize(64);
        c.previous = c.key;
        c.key = "b".repeat(64);
        var rotated = c.parse(node, 2);
        assertThat(rotated.report().previousKey()).isEqualTo(first.key());
        assertThat(rotated.fingerprint()).isEqualTo(first.fingerprint());
        assertThat(c.parse(json.readTree(BODY.replace("client.photo","private")), 1).frames()).isNull();
        for (String bad : new String[]{"https://site/assets/main-abc.js","assets/foo.js","assets/%2e.js",
                "assets/main-abc.js?token", "assets/../abc.js", "a".repeat(200)})
            assertThatThrownBy(() -> c.parse(json.readTree(BODY.replace("assets/main-abc.js",bad)),1))
                    .isInstanceOf(IllegalArgumentException.class);
        for (String bad : new String[]{BODY.replace("app","secret"), BODY.replace(":4",":1.4"),
                BODY.replace(":9",":1000001"), BODY.replace("\"id\"", "\"raw\":1,\"id\"")})
            assertThatThrownBy(() -> c.parse(json.readTree(bad),1)).isInstanceOf(IllegalArgumentException.class);
        c.previous = "";
        assertThatThrownBy(() -> c.parse(node, 2)).isInstanceOf(IllegalStateException.class);
    }

    @Test void rejectedAttemptsDoNotConsumeSharedQuota() {
        var c = client();
        for (int i = 0; i < 100; i++) assertThat(c.permit(1, 1)).isEqualTo(i < 5);
        for (int actor = 2; actor <= 20; actor++)
            for (int i = 0; i < 5; i++) assertThat(c.permit(actor, 1)).isTrue();
        assertThat(c.permit(21, 59999)).isFalse();
        assertThat(c.permit(1, 60000)).isTrue();
        assertThat(c.permit(21, 59999)).isFalse();
    }

    @Test void heartbeatRealignsAfterEveryProbe() {
        for (long end : new long[]{60000, 61999, 62000, 65001, 119999}) {
            assertThat(end + HealthPublisher.nextDelay(end)).isEqualTo(122000);
        }
        assertThat(122000 + HealthPublisher.nextDelay(122000)).isEqualTo(182000);
    }

    @Test void requireFiveFullMinutes() {
        var o = new Overview(1);
        o.record(60001, Trace.Outcome.SYSTEM, true);
        assertThat(o.failures(300000)).isNull();
        assertThat(o.failures(360000)).isOne();
        assertThat(o.failures(420000)).isZero();
    }
}
