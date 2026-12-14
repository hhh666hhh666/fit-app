package com.example.fitapp.diagnostics;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;
import java.sql.*;
import java.time.Instant;
import java.util.concurrent.*;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RetentionProofTest {
    @TempDir Path root;
    private static final String VALID = "recovery-v1 1 2592001 2592000 0 0 0 0 0 0";

    @Test
    void checksBytesAndAllLimitsBeforeAccepting() throws Exception {
        var status = new LogStatus(root);
        var file = root.resolve("retention");
        for (String text : new String[]{VALID, VALID + "\n", "1 2 336 0 0 0 0 0 0"}) {
            Files.writeString(file, text);
            assertThat(status.proof(1, 0)).isNotNull();
            assertThat(status.proof(1, 1)).isNull();
            assertThat(status.proof(0, 0)).isNull();
            assertThat(status.proof(2592001, 0)).isNull();
        }
        for (String text : new String[]{VALID + "\n\n", VALID + "\r\n", VALID + " ", " " + VALID,
                VALID.replace(" 1 ", "  1 "), VALID.replace(" 1 ", "\t1 "), VALID.replace(" 1 ", " 01 "),
                VALID.replace(" 1 ", " +1 "), VALID.replace(" 1 ", " １ "), VALID.replace(" 0", " -0"),
                VALID.replace("2592001", "2592002"), VALID.replace("2592000", "2591999"),
                VALID.replace("2592001", "9223372036854775808"), VALID.substring(0, VALID.length()-2),
                "1 2 720 0 0 0 0 0 0", "1 2 0 0 0 0 0 0 0" + " ".repeat(256)}) {
            Files.writeString(file, text);
            assertThat(status.proof(1, 0)).isNull();
        }
        for (int i = 4; i < 10; i++) {
            var parts = VALID.split(" ");
            for (String limit : new String[]{"336", "337", "?", "00"}) {
                parts[i] = limit;
                assertThat(RetentionProof.parse(String.join(" ", parts), 1, 0) != null).isEqualTo(limit.equals("336"));
            }
        }
        Files.delete(file);
        var target = Files.writeString(root.resolve("target"), VALID);
        try {
            Files.createSymbolicLink(file, target);
        } catch (FileSystemException windowsPrivilege) {
            if (!System.getProperty("os.name").startsWith("Windows")) throw windowsPrivilege;
            return; // Linux CI 始终验证软链。
        }
        assertThat(status.proof(1, 0)).isNull();
    }

    @Test
    void globalSettingsConstrainBothFormats() throws Exception {
        var row = mock(ResultSet.class);
        when(row.getString(2)).thenReturn("ROW");
        var zero = RetentionProof.parse("1 2 0 0 0 0 0 0 0", 1, 0);
        var legacy = RetentionProof.parse("1 2 336 0 0 0 0 0 0", 1, 0);
        var recovery = RetentionProof.parse(VALID, 1, 0);
        assertThat(zero.matches(row)).isTrue();
        assertThat(recovery.matches(row)).isFalse();
        when(row.getInt(1)).thenReturn(1);
        when(row.getInt(3)).thenReturn(1);
        assertThat(legacy.matches(row)).isFalse();
        when(row.getLong(4)).thenReturn(336 * 3600L);
        assertThat(zero.matches(row)).isFalse();
        assertThat(legacy.matches(row)).isTrue();
        when(row.getLong(4)).thenReturn(336 * 3600L + 1);
        assertThat(legacy.matches(row)).isFalse();
        when(row.getLong(4)).thenReturn(2592000L);
        assertThat(recovery.matches(row)).isTrue();
        when(row.getString(2)).thenReturn("MIXED");
        assertThat(recovery.matches(row)).isFalse();
        when(row.wasNull()).thenReturn(true);
        assertThatThrownBy(() -> legacy.matches(row)).isInstanceOf(SQLException.class);
    }

    @Test
    void autoProofFailsClosedAndRequiresEvidenceAfterFailure() {
        String raw = "auto-v1 20 10 100 30 ";
        var valid = RetentionProof.parse(raw + "OK\n", 31, 0);
        assertThat(valid).isNotNull();
        assertThat(valid.approved()).isEqualTo(20);
        assertThat(RetentionProof.parse(raw + "RETRY", 31, 0)).isEqualTo(valid);
        assertThat(RetentionProof.parse(raw + "RETRY", 31, 21)).isEqualTo(valid);
        assertThat(RetentionProof.parse(raw + "RETRY", 31, 30)).isNull();
        assertThat(RetentionProof.parse(raw + "OK", 31, 30)).isNull();
        assertThat(RetentionProof.parse(raw + "OK", 31, 29)).isEqualTo(valid);
        for (String code : new String[]{"ACCESS","PAUSED","COPIES","CLEANUP","PURGE","EVIDENCE","OK\n\n","ok"})
            assertThat(RetentionProof.parse(raw + code, 31, 0)).isNull();
        assertThat(RetentionProof.parse(raw + "OK", 100, 0)).isNull();
        assertThat(RetentionProof.parse(raw + "OK", 29, 0)).isNull();
        assertThat(RetentionProof.parse("auto-v1 1 1 2592002 2 OK", 2, 0)).isNull();
    }

    @Test
    void autoRenewalRechecksBothJobsAndNeverReusesOldLease() throws Exception {
        long now = Instant.now().getEpochSecond();
        var file = root.resolve("file");
        var path = root.resolve("retention");
        var status = new LogStatus(root);
        var guard = start();
        String prefix = "auto-v1 " + (now-100) + " ";
        String fields = (now-30) + " " + (now+60) + " " + (now-10) + " ";
        try {
            Files.writeString(file, "file " + now/3600*3600 + " " + now + " " + now + " OK 0");
            Files.writeString(path, prefix + fields + "OK");
            guard.inspect();
            var lease = guard.requireReady();
            Files.writeString(path, prefix + fields + "RETRY");
            assertThat(status.renewal(now).code()).isEqualTo("RETRY");
            lease.check();
            Files.writeString(path, prefix + now + " " + (now+2592000) + " " + now + " OK");
            assertThat(guard.ready()).isFalse();
            guard.inspect();
            assertThat(guard.ready()).isTrue();
            assertThatThrownBy(lease::check).isInstanceOf(IllegalStateException.class);
            String renewed = prefix + now + " " + (now+2592000) + " ";
            Files.writeString(path, renewed + now + " RETRY");
            Files.delete(file);
            assertThat(guard.ready()).isFalse();
            assertThat(guard.renewal(now).code()).isEqualTo("CLEANUP");
            Files.writeString(file, "file " + now/3600*3600 + " " + now + " " + now + " OK 0");
            assertThat(guard.renewal(now).code()).isEqualTo("WAITING");
            // 模拟下一次宿主复核，复核秒必须晚于本次失败。
            SECONDS.sleep(1);
            long checked = Instant.now().getEpochSecond();
            guard.inspect();
            assertThat(guard.ready()).isFalse();
            Files.writeString(path, renewed + checked + " OK");
            assertThat(guard.ready()).isFalse();
            guard.inspect();
            assertThat(guard.ready()).isTrue();
            assertThatThrownBy(lease::check).isInstanceOf(IllegalStateException.class);
            var recovered = guard.requireReady();
            Files.writeString(path, renewed + checked + " RETRY");
            assertThat(guard.renewal(checked).code()).isEqualTo("RETRY");
            recovered.check();
            guard.inspect();
            recovered.check();
            assertThat(status.renewal(checked + 26*3600 + 1).code()).isEqualTo("STALE");
            assertThat(status.renewal(now + 2592000).code()).isEqualTo("EXPIRED");
        } finally { guard.close(); }
    }

    @Test
    void detectedConfigurationChangeCannotBeClearedByScheduledRenewal() throws Exception {
        long now = Instant.now().getEpochSecond();
        var guard = start();
        try {
            Files.writeString(root.resolve("file"), "file " + now/3600*3600 + " " + now + " " + now + " OK 0");
            Files.writeString(root.resolve("retention"), "auto-v1 " + now + " " + now + " " + (now+200) + " " + now + " OK");
            doThrow(new ErrorIndex.ConfigurationChanged()).when(index).inspect(anyLong(), any());
            guard.inspect();
            assertThat(guard.ready()).isFalse();
            assertThat(guard.renewal(now).code()).isEqualTo("COPIES");
        } finally { guard.close(); }
    }

    private final ErrorIndex index = mock(ErrorIndex.class);

    private LogIndex start() throws Exception {
        long now = Instant.now().getEpochSecond();
        Files.createFile(root.resolve("db-required"));
        Files.writeString(root.resolve("db"), "db " + (now - (now-300)%3600) + " " + now + " " + now + " OK 0");
        issue(0);
        var guard = new LogIndex(new LogStatus(root), index, true);
        guard.inspect();
        assertThat(guard.ready()).isTrue();
        return guard;
    }

    private void issue(int last) throws Exception {
        long now = Instant.now().getEpochSecond();
        Files.writeString(root.resolve("retention"), "recovery-v1 " + (now - 60) + " " + (now + 60)
                + " 2592000 0 0 0 0 0 " + last);
    }

    @Test
    void renewalDuringInspectionInvalidatesOldReadsAndQueuedWrites() throws Exception {
        var guard = start();
        var release = new CountDownLatch(1);
        var writing = new CountDownLatch(1);
        try {
            var old = guard.requireReady();
            doAnswer(call -> {
                writing.countDown();
                release.await(3, SECONDS);
                old.check();
                return ErrorIndex.Saved.OK;
            }).when(index).append(any(), same(old));
            guard.offer(mock(LogEvent.class));
            assertThat(writing.await(3, SECONDS)).isTrue();
            guard.offer(mock(LogEvent.class));
            doAnswer(call -> {
                issue(1);
                assertThat(guard.ready()).isFalse();
                return null;
            }).doAnswer(call -> {
                for (int i=0; i<10; i++) assertThat(guard.ready()).isFalse();
                return null;
            }).when(index).inspect(anyLong(), any());
            guard.inspect();
            assertThat(guard.ready()).isFalse();
            assertThatThrownBy(guard::requireReady).isInstanceOf(IllegalStateException.class);
            guard.inspect();
            assertThat(guard.ready()).isTrue();
            assertThatThrownBy(old::check).isInstanceOf(IllegalStateException.class);
            release.countDown();
            org.awaitility.Awaitility.await().atMost(3, SECONDS).until(() -> guard.dropped.sum() == 2);
            verify(index).append(any(), any());
            verify(index, times(3)).inspect(anyLong(), any());
            assertThat(guard.ready()).isTrue();
        } finally {
            release.countDown();
            guard.close();
        }
    }

    @Test
    void lateSuccessCannotUndoFailureAndPollingDoesNotMoveCutoff() throws Exception {
        var guard = start();
        try {
            var db = root.resolve("db");
            String ok = Files.readString(db);
            doAnswer(call -> {
                Files.delete(db);
                assertThat(guard.ready()).isFalse();
                Files.writeString(db, ok);
                return null;
            }).doNothing().when(index).inspect(anyLong(), any());
            guard.inspect();
            guard.inspect();
            assertThat(guard.ready()).isFalse();
            long failed = Instant.now().getEpochSecond();
            org.awaitility.Awaitility.await().atMost(3, SECONDS)
                    .until(() -> Instant.now().getEpochSecond() > failed);
            assertThat(guard.ready()).isFalse();
            long now = Instant.now().getEpochSecond();
            Files.writeString(root.resolve("retention"), now + " " + (now+3600) + " 0 0 0 0 0 0 0");
            guard.inspect();
            assertThat(guard.ready()).isTrue();
        } finally {
            guard.close();
        }
    }

    @Test
    void timedOutInspectionCannotReuseTheSameProof() throws Exception {
        var guard = start();
        try {
            doAnswer(call -> { SECONDS.sleep(10); return null; }).when(index).inspect(anyLong(), any());
            guard.inspect();
            assertThat(guard.ready()).isFalse();
            reset(index);
            guard.inspect();
            verifyNoInteractions(index);
        } finally {
            guard.close();
        }
    }
}
