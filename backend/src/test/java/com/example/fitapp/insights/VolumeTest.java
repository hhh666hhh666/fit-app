package com.example.fitapp.insights;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class VolumeTest {
    @Test
    void dailySamplesAndPressureRecoverIndependently(@TempDir Path root) throws Exception {
        var file = root.resolve("volume");
        var today = TrafficMonitor.now().toLocalDate();
        var volume = new Volume(file);
        long gib = 1L << 30;
        for (int n = 32; n >= 0; n--) volume.update(today.minusDays(n), 10 * gib, gib);
        assertThat(volume.low()).isFalse();
        volume = new Volume(file);
        var monitor = new TrafficMonitor(null, null, null, volume);
        volume.update(today, 10 * gib, gib - 1);
        assertThat(monitor.skipOptional()).isTrue();
        assertThat(monitor.lost()).isOne();
        assertThat(volume.history()).hasSize(30).endsWith(new Volume.Sample(today, 9 * gib));
        volume.update(today, 10 * gib, gib);
        assertThat(monitor.skipOptional()).isFalse();
        Files.writeString(file, "invalid sample");
        assertThat(volume.history()).isEmpty();
    }
}
