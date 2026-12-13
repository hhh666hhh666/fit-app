package com.example.fitapp.diagnostics;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** 墙钟负责 UTC 日期，单调时钟负责检测跳变。只有巡检能恢复写入。 */
final class ClockGuard {
    private final LongSupplier wallMillis;
    private final LongSupplier nanos;
    private long anchorMillis;
    private long anchorNanos;
    private int remaining;

    ClockGuard(LongSupplier wallMillis, LongSupplier nanos) {
        this.wallMillis = wallMillis;
        this.nanos = nanos;
        anchorMillis = wallMillis.getAsLong();
        anchorNanos = nanos.getAsLong();
    }

    synchronized boolean check(boolean inspection) {
        long wall = wallMillis.getAsLong();
        long tick = nanos.getAsLong();
        long elapsed = tick - anchorNanos;
        long delta = wall - anchorMillis;
        if (elapsed < 0 || delta < 0 || Math.abs(delta - TimeUnit.NANOSECONDS.toMillis(elapsed)) >= 2000) {
            remaining = 2;
            anchorMillis = wall;
            anchorNanos = tick;
            return false;
        }
        // 写线程触发的即时复检不能代替两个相隔足够时间的稳定样本。
        if (inspection && (remaining == 0 || elapsed >= TimeUnit.SECONDS.toNanos(30))) {
            anchorMillis = wall;
            anchorNanos = tick;
            if (remaining > 0) remaining--;
        }
        return remaining == 0;
    }
}
