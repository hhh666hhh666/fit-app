package com.example.fitapp.insights;

import com.example.fitapp.common.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.*;

class TrafficTest {
    @Test
    void archivesSkipActiveChangedOrUnrelatedFiles(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws java.io.IOException {
        var cutoff = LocalDate.of(2022, 1, 3);
        var old = dir.resolve("access-2022-01-01.0.log.gz");
        var changed = dir.resolve("error-2022-01-01.0.log.gz");
        var overlap = dir.resolve("access-2022-01-02.0.log.gz");
        var active = dir.resolve("running-2022-01-01.0.log");
        var other = dir.resolve("backup-2022-01-01.0.log.gz");
        for (var file : java.util.List.of(old, changed, overlap, active, other, dir.resolve(active.getFileName()+".gz")))
            java.nio.file.Files.writeString(file, "fixture");
        var files = SpaceCleanup.archives(dir, cutoff, SpaceCleanup.LIMIT + 1);
        assertThat(files).hasSize(2);
        java.nio.file.Files.writeString(changed, "new version");
        assertThat(SpaceCleanup.removeArchives(dir, files)).isEqualTo(new SpaceCleanup.Outcome(1, 1));
        assertThat(old).doesNotExist();
        for (var file : java.util.List.of(changed, overlap, active, other)) assertThat(file).exists();
    }

    @Test
    void archivesChooseOldestDaysThenNamesBeforeTruncation(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws java.io.IOException {
        var cutoff = LocalDate.of(2024, 1, 1);
        var newest = dir.resolve("access-2023-11-01.0.log.gz");
        var second = dir.resolve("running-2023-10-01.0.log.gz");
        var first = dir.resolve("error-2023-10-01.0.log.gz");
        var oldest = dir.resolve("running-2022-12-01.0.log.gz");
        for (var path : java.util.List.of(newest, second, first, oldest)) java.nio.file.Files.createFile(path);

        var batch = SpaceCleanup.archives(dir, cutoff, 3);
        assertThat(batch).extracting(SpaceCleanup.Archive::path).containsExactly(oldest, first, second);
        assertThat(SpaceCleanup.removeArchives(dir, batch.subList(0, 2)).removed()).isEqualTo(2);
        assertThat(SpaceCleanup.archives(dir, cutoff, 3)).extracting(SpaceCleanup.Archive::path)
                .containsExactly(second, newest);
    }

    @Test
    void spaceMeasuresNestedFilesAndDistinguishesMissingVolumes(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws java.io.IOException {
        var uploads = dir.resolve("uploads");
        assertThat(SpaceController.measure(uploads)).isNull();
        java.nio.file.Files.createDirectories(uploads.resolve("nested"));
        assertThat(SpaceController.measure(uploads).bytes()).isZero();
        java.nio.file.Files.writeString(uploads.resolve("nested/image"), "test");
        java.nio.file.Files.writeString(uploads.resolve("thumb"), "123");
        var result = SpaceController.measure(uploads);
        assertThat(result.files()).isEqualTo(2);
        assertThat(result.bytes()).isEqualTo(7);
    }

    @Test
    void forwardingRequiresConfiguredPeerAndSingleAddress() {
        var req = new MockHttpServletRequest();
        req.setRemoteAddr("192.0.2.5");
        req.addHeader("X-Real-IP", "203.0.113.7");
        req.addHeader("X-Forwarded-For", "198.51.100.9");
        assertThat(new ClientAddress("").get(req)).isEqualTo("192.0.2.5");
        var trusted = new ClientAddress("192.0.2.5");
        assertThat(trusted.get(req)).isEqualTo("203.0.113.7");
        req.addHeader("X-Real-IP", "203.0.113.8");
        assertThat(trusted.get(req)).isEmpty();
    }

    @Test
    void trustComparesNormalizedAddressesAndNeverTrustsInvalidPeers() {
        var request = new MockHttpServletRequest();
        request.addHeader("X-Real-IP", "203.0.113.9");
        request.setRemoteAddr("2001:db8:0:0:0:0:0:1");
        assertThat(new ClientAddress("2001:db8::1").get(request)).isEqualTo("203.0.113.9");
        request.setRemoteAddr("2001:db8::1");
        assertThat(new ClientAddress("2001:db8:0:0:0:0:0:1").get(request)).isEqualTo("203.0.113.9");
        request.setRemoteAddr("invalid");
        assertThat(new ClientAddress("invalid").get(request)).isEmpty();
    }

    @Test
    void existingIpsKeepTheirQuotaWhenTheMinuteIsFull() {
        var views = new Views(null, null, null);
        var current = Clock.fixed(Instant.ofEpochSecond(119), ZoneOffset.UTC);
        var next = Clock.fixed(Instant.ofEpochSecond(120), ZoneOffset.UTC);
        for (int n = 0; n < 4096; n++) assertThat(views.allowed("ip" + n, current)).isTrue();
        assertThat(views.allowed("extra", current)).isFalse();
        for (int n = 1; n < 120; n++) assertThat(views.allowed("ip0", current)).isTrue();
        assertThat(views.allowed("ip0", current)).isFalse();
        assertThat(views.allowed("ip1", current)).isTrue();
        assertThat(views.allowed("extra", next)).isTrue();
        assertThat(views.allowed("ip0", next)).isTrue();
    }

    @Test
    void exactIpKeysAndInvalidInput() {
        assertThat(ClientAddress.require("2001:db8::1")).isEqualTo(ClientAddress.require("2001:db8:0:0:0:0:0:1"));
        assertThat(ClientAddress.require("::ffff:192.0.2.12")).isEqualTo("192.0.2.12");
        assertThat(ClientAddress.require(" 255.0.255.1 ")).isEqualTo("255.0.255.1");
        for (String bad : new String[]{"localhost", "127.1", "300.2.3.4", "999.999.999.999", "0.0.0.256",
                "010.0.0.1", "1.00.2.3", "1.2.3.4.", "::ffff:192.0.2.256", "::ffff:010.0.0.1",
                "1:::2", "::1%en1", "0.0.0.0/0", "", null}) {
            assertThatThrownBy(() -> ClientAddress.require(bad)).isInstanceOf(BusinessException.class);
        }
    }

    @Test
    void offlineIndexUsesInclusiveRangesAndHandlesGaps() throws Exception {
        var index = new CountryIndex();
        assertThat(index.region("1.0.0.0")).isEqualTo(index.region("1.0.0.255"));
        assertThat(index.region("8.8.8.8")).isEqualTo("美国");
        assertThat(index.region("2001:4860:4860::8888")).isNotIn("未知", "未匹配");
        assertThat(index.region("127.0.0.1")).isEqualTo("本地网络");
        assertThat(index.region("192.0.2.1")).isEqualTo("未匹配");
    }

    @Test
    void windowsIncludeTodayAndDeviceCategoriesStayBounded() {
        var today = LocalDate.of(2026, 1, 1);
        assertThat(AnalyticsController.start(today, 7)).isEqualTo("2025-12-26");
        assertThat(AnalyticsController.start(today, 30)).isEqualTo("2025-12-03");
        assertThatThrownBy(() -> AnalyticsController.start(today, 0)).isInstanceOf(BusinessException.class);
        assertThat(Views.device("Linux Android")).isEqualTo("Android");
        assertThat(Views.device(null)).isEqualTo("未知");
    }
}
