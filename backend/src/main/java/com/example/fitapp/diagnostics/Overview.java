package com.example.fitapp.diagnostics;

import java.util.ArrayList;
import java.util.List;

/** 北京时间每天 1440 个槽。分钟标签避免跨日重置与并发请求互相覆盖。 */
final class Overview {
    private static final int MINUTES = 1440;
    private final long[] stamp = new long[MINUTES], requests = new long[MINUTES],
            errors = new long[MINUTES], slow = new long[MINUTES];
    private final long started;

    synchronized Long failures(long now) {
        long end = now / 60000;
        if ((end - 5) * 60000 < started) return null;
        long sum = 0;
        for (long m = end - 5; m < end; m++) {
            int slot = (int) (m % MINUTES);
            if (stamp[slot] == m) sum += errors[slot];
        }
        return sum;
    }

    Overview(long started) { this.started = started; }

    synchronized void record(long at, Trace.Outcome outcome, boolean isSlow) {
        long minute = at / 60000;
        int slot = (int) (minute % MINUTES);
        if (stamp[slot] > minute) return;
        if (stamp[slot] != minute) {
            stamp[slot] = minute;
            requests[slot] = errors[slot] = slow[slot] = 0;
        }
        requests[slot]++;
        if (outcome == Trace.Outcome.SYSTEM) errors[slot]++;
        if (isSlow) slow[slot]++;
    }

    record Hour(long start, long end, long errors) {}
    record Today(long start, long end, long requests, long errors, long slow, List<Hour> hours) {}

    synchronized Today today(long now) {
        long day = ((now / 60000 + 480) / MINUTES * MINUTES - 480) * 60000;
        long from = Math.max(day, started);
        long count = 0, failures = 0, delayed = 0;
        var hours = new ArrayList<Hour>();
        for (long hour = day; hour <= now; hour += 3600000) {
            if (hour + 3600000 <= from) continue;
            long n = 0;
            for (long m = hour / 60000; m < hour / 60000 + 60 && m <= now / 60000; m++) {
                int i = (int) (m % MINUTES);
                if (stamp[i] != m) continue;
                count += requests[i];
                delayed += slow[i];
                n += errors[i];
            }
            failures += n;
            hours.add(new Hour(Math.max(hour, from), Math.min(now + 1, hour + 3600000), n));
        }
        return new Today(from, now + 1, count, failures, delayed, hours);
    }
}
