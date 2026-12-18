package com.example.fitapp.diagnostics;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;
import java.util.concurrent.*;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class LogIndexTest {
    @TempDir Path root;
    private final ErrorIndex index = mock(ErrorIndex.class);

    private LogIndex start() throws Exception {
        long now = java.time.Instant.now().getEpochSecond();
        Files.writeString(root.resolve("file"), "file " + (now - now%3600) + " " + now + " " + now + " OK 0");
        Files.writeString(root.resolve("db"), "db " + (now - (now-300)%3600) + " " + now + " " + now + " OK 0");
        Files.createFile(root.resolve("db-required"));
        var guard = new LogIndex(new LogStatus(root), index, true);
        guard.inspect();
        assertThat(guard.ready()).isTrue();
        return guard;
    }

    @Test
    void bothJobsMustStayHealthy() throws Exception {
        var guard = start();
        try {
            for (String job : new String[]{"db", "file"}) {
                var path = root.resolve(job);
                var ok = Files.readString(path);
                Files.writeString(path, ok.replace("OK", "FAILED"));
                assertThat(guard.ready()).isFalse();
                Files.writeString(path, ok);
                assertThat(guard.ready()).isFalse();
                guard.inspect();
                assertThat(guard.ready()).isTrue();
            }
        } finally {
            guard.close();
        }
    }

    @Test
    void pauseDuringInspectionInvalidatesOldReadsAndQueuedWrites() throws Exception {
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
                Files.createFile(root.resolve("index-paused"));
                assertThat(guard.ready()).isFalse();
                return null;
            }).doAnswer(call -> {
                for (int i=0; i<10; i++) assertThat(guard.ready()).isFalse();
                return null;
            }).when(index).inspect();
            guard.inspect();
            assertThat(guard.ready()).isFalse();
            assertThatThrownBy(guard::requireReady).isInstanceOf(IllegalStateException.class);
            Files.delete(root.resolve("index-paused"));
            guard.inspect();
            assertThat(guard.ready()).isTrue();
            assertThatThrownBy(old::check).isInstanceOf(IllegalStateException.class);
            release.countDown();
            org.awaitility.Awaitility.await().atMost(3, SECONDS).until(() -> guard.dropped.sum() == 2);
            verify(index).append(any(), any());
            verify(index, times(3)).inspect();
            assertThat(guard.ready()).isTrue();
        } finally {
            release.countDown();
            guard.close();
        }
    }

    @Test
    void timeoutDiscardsLeaseAndNextSuccessfulCheckRecoversWithoutExternalState() throws Exception {
        var guard = start();
        try {
            var old = guard.requireReady();
            doAnswer(call -> { SECONDS.sleep(10); return null; }).doNothing().when(index).inspect();
            guard.inspect();
            assertThat(guard.ready()).isFalse();
            guard.inspect();
            assertThat(guard.ready()).isTrue();
            assertThatThrownBy(old::check).isInstanceOf(IllegalStateException.class);
        } finally {
            guard.close();
        }
    }

    @Test
    void lateSuccessCannotReactivateAfterPause() throws Exception {
        var guard = start();
        try {
            doAnswer(call -> {
                Files.createFile(root.resolve("index-paused"));
                assertThat(guard.ready()).isFalse();
                Files.delete(root.resolve("index-paused"));
                return null;
            }).doNothing().when(index).inspect();
            guard.inspect();
            assertThat(guard.ready()).isFalse();
            guard.inspect();
            assertThat(guard.ready()).isTrue();
        } finally {
            guard.close();
        }
    }
}
