package com.example.fitapp.diagnostics;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.regex.Pattern;

/** 手动证明按原文绑定。自动证明按授权和有效期绑定，宿主复核结果另行校验。 */
record RetentionProof(String raw, boolean recovery, long binSeconds, long generalHours, long slowHours, long approved) {
    private static final long MONTH = 2_592_000;
    private static final Pattern RECOVERY = Pattern.compile("recovery-v1(?: (?:0|[1-9][0-9]*)){9}\\n?");
    static final String VARIABLES = """
            SELECT @@global.log_bin, @@global.binlog_format, @@global.binlog_expire_logs_auto_purge,
                   @@global.binlog_expire_logs_seconds, @@global.general_log, @@global.slow_query_log""";

    // 自动模式只覆盖固定的 ROW 恢复例外，其他六项均为零。宿主使用独立格式，旧服务拒绝。
    record Renewal(long approved, long issued, long expires, long checked, String code) {
        private static final Pattern FORMAT = Pattern.compile(
                "auto-v1(?: [1-9][0-9]{0,11}){4} (?:OK|RETRY|CLEANUP|ACCESS|COPIES|INSTANCE|PURGE|EVIDENCE|PAUSED)\\n?");

        static Renewal read(String raw, long now) {
            if (!FORMAT.matcher(raw).matches()) return null;
            var f = raw.strip().split(" ");
            var r = new Renewal(Long.parseLong(f[1]), Long.parseLong(f[2]), Long.parseLong(f[3]),
                    Long.parseLong(f[4]), f[5]);
            return r.approved <= r.checked && r.issued <= r.checked && r.checked <= now
                    && r.issued < r.expires && r.expires - r.issued <= MONTH ? r : null;
        }
    }

    boolean automatic() { return approved > 0; }

    static RetentionProof parse(String raw, long now, long failed) {
        if (raw.startsWith("auto-v1")) {
            var r = Renewal.read(raw, now);
            if (r == null || r.expires <= now || !(r.code.equals("OK") || r.code.equals("RETRY"))
                    || (failed != 0 && (r.code.equals("RETRY") || r.checked <= failed))) return null;
            // 日常成功复核不切换读写代次。重新授权或换证仍须撤销旧代次。
            return new RetentionProof("auto-v1 " + r.approved + " " + r.issued + " " + r.expires,
                    true, MONTH, 0, 0, r.approved);
        }
        boolean recovery = raw.startsWith("recovery-v1");
        if (recovery && !RECOVERY.matcher(raw).matches()) return null;
        String[] fields = raw.strip().split(" ");
        int start = recovery ? 1 : 0;
        if (fields.length != start + 9) return null;
        try {
            long issued = Long.parseLong(fields[start]), expires = Long.parseLong(fields[start + 1]);
            if (issued <= failed || issued > now || expires <= now) return null;
            long bin = Long.parseLong(fields[start + 2]);
            if (recovery && (expires - issued > MONTH || bin != MONTH)) return null;
            for (int i = recovery ? 4 : 2; i < fields.length; i++) {
                if (!fields[i].matches("[0-9]{1,3}") || Integer.parseInt(fields[i]) > 336) return null;
            }
            return new RetentionProof(raw, recovery, recovery ? bin : bin * 3600,
                    Long.parseLong(fields[start + 3]), Long.parseLong(fields[start + 4]), 0);
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    boolean matches(ResultSet row) throws SQLException {
        boolean binary = flag(row, 1);
        String format = row.getString(2);
        boolean purge = flag(row, 3);
        long seconds = row.getLong(4);
        if (row.wasNull() || seconds < 0 || format == null || format.isBlank()) return false;
        boolean general = flag(row, 5), slow = flag(row, 6);
        if ((general && generalHours == 0) || (slow && slowHours == 0)) return false;
        if (recovery) return binary && "ROW".equals(format) && purge && seconds == binSeconds;
        return !binary || (purge && seconds > 0 && seconds <= binSeconds);
    }

    private static boolean flag(ResultSet row, int column) throws SQLException {
        int value = row.getInt(column);
        if (row.wasNull() || (value != 0 && value != 1)) throw new SQLException();
        return value == 1;
    }

    @Override public String toString() { return "RetentionProof"; }
}
