package com.example.fitapp.diagnostics;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** 单实例单写队列。状态修改与累计共用行锁和版本。 */
@Repository
class ErrorIndex {
    static final long DAY = 86_400_000L;
    private final JdbcTemplate db;

    ErrorIndex(JdbcTemplate db) { this.db = db; }

    static class ConfigurationChanged extends IllegalStateException {}

    @Transactional(readOnly = true, timeout = 3)
    public void inspect(long now, RetentionProof proof) {
        if (!Boolean.TRUE.equals(db.queryForObject(RetentionProof.VARIABLES, (row, n) -> proof.matches(row))))
            throw new ConfigurationChanged();
        // 保留对索引表和读取权限的巡检。旧行的到期字段只作兼容，不再参与筛选。
        db.queryForList("SELECT event_key FROM log_error_event LIMIT 1");
        db.queryForList("SELECT fingerprint FROM log_error_group LIMIT 1");
        if (Integer.valueOf(1).equals(db.queryForObject("""
                SELECT COUNT(*) FROM information_schema.tables
                WHERE table_schema=DATABASE() AND table_name='log_audit'""", Integer.class)))
            db.queryForList("SELECT event_key FROM log_audit LIMIT 1");
    }

    static long expiry(long started, long written) {
        if (started <= 0 || written < started || written - started > 3_600_000L)
            throw new IllegalArgumentException();
        return Long.MAX_VALUE;
    }

    enum Saved { OK, DUPLICATE }

    @Transactional(timeout = 3)
    public Saved append(LogEvent e, LogIndex.Lease lease) {
        var report = e.report();
        if (report != null) {
            lease.requireExtra();
            if (report.previousKey() != null && !db.queryForList(
                    "SELECT event_key FROM log_error_event WHERE event_key=?", report.previousKey()).isEmpty())
                return Saved.DUPLICATE;
        }
        String group = e.fingerprint();
        if (!db.queryForList("SELECT event_key FROM log_error_event WHERE event_key=?", e.key()).isEmpty())
            return Saved.DUPLICATE;
        if (db.queryForList("SELECT fingerprint FROM log_error_group WHERE fingerprint=? FOR UPDATE", group).isEmpty()) {
            db.update("INSERT INTO log_error_group(fingerprint,first_ms,last_ms) VALUES(?,?,?)",
                    group, e.terminal(), e.terminal());
        }
        long now = System.currentTimeMillis();
        long expires = expiry(e.started(), now);
        lease.check();
        if (report != null) {
            db.update("""
                    INSERT INTO log_error_event
                    (event_key,fingerprint,started_ms,terminal_ms,written_ms,expires_ms,source,route_key,
                     site_key,error_type,reason_code,client_version,frames,actions)
                    VALUES(?,?,?,?,?,?,'CLIENT',?,?,?,'UNKNOWN',?,?,?)""",
                    e.key(), group, e.started(), e.terminal(), now, expires, e.route(), report.site(),
                    e.type(), e.client(), e.frames(), report.actions());
        } else db.update("""
                INSERT INTO log_error_event
                (event_key,fingerprint,started_ms,terminal_ms,written_ms,expires_ms,source,route_key,
                 site_key,error_type,reason_code,server_version,client_version,http_status,biz_code,
                 duration_ms,frames,error_id,trace_id,operation_id)
                VALUES(?,?,?,?,?,?,'SERVER',?,'',?,?,?,?,?,?,?,?,?,?,?)""",
                e.key(), group, e.started(), e.terminal(), now, expires, e.route(), e.type(), e.reason(),
                e.server(), e.client(), e.http(), e.biz(), e.duration(), e.frames(), e.errorId(),
                e.traceId(), e.operationId());
        db.update("""
                UPDATE log_error_group SET occurrences=occurrences+1,last_ms=?,empty_ms=NULL,
                revision=revision+1,state=IF(state='RESOLVED','PENDING',state) WHERE fingerprint=?""",
                e.terminal(), group);
        lease.check();
        return Saved.OK;
    }

    enum Action { STATUS, OVERVIEW, REQUESTS, ERRORS, DETAILS, STATE }

    private Long lockActor(LogIndex.Lease lease) {
        lease.requireExtra();
        Long actor = com.example.fitapp.security.UserContext.getUserId();
        if (actor == null || db.queryForList("SELECT id FROM `user` WHERE id=? FOR UPDATE", actor).isEmpty())
            throw new IllegalStateException();
        return actor;
    }

    private void record(Long actor, Action action, boolean ok, long started, LogIndex.Lease lease) {
        long now = System.currentTimeMillis();
        if (db.update("""
                INSERT INTO log_audit(event_key,user_id,action,result,started_ms,written_ms,expires_ms)
                VALUES(?,?,?,?,?,?,?)""", Trace.random(), actor, action.name(), ok ? "OK" : "CONFLICT",
                started, now, expiry(started, now)) != 1) throw new IllegalStateException();
        lease.requireExtra();
    }

    @Transactional(timeout = 3)
    public void audit(Action action, long started, LogIndex.Lease lease) {
        record(lockActor(lease), action, true, started, lease);
    }

    @Transactional(timeout = 3)
    public boolean auditedChange(Change update, long started, LogIndex.Lease lease) {
        var actor = lockActor(lease);
        boolean changed = change(update, lease);
        record(actor, Action.STATE, changed, started, lease);
        return changed;
    }

    enum State { PENDING, RESOLVED, IGNORED }
    record Change(String group, State state, Long revision) {}

    @Transactional(timeout = 3)
    public boolean change(Change change, LogIndex.Lease lease) {
        boolean changed = db.update("""
                UPDATE log_error_group g SET state=?, revision=revision+1
                WHERE fingerprint=? AND revision=? AND EXISTS
                (SELECT 1 FROM log_error_event e WHERE e.fingerprint=g.fingerprint)""",
                change.state.name(), change.group, change.revision) == 1;
        lease.check();
        return changed;
    }

    record Filter(long start, long end, String source, String server, String client, String type,
                  String route, State state, Integer page, Integer size, String group) {}
    record Summary(String group, State state, long revision, long total, long matches, long latest,
                   String route, String type, String server, String client, String source) {}
    record Detail(long time, String source, String route, String type, String reason, String server,
                  String client, Integer http, Integer biz, Long duration, String frames,
                  String errorId, String traceId, String operationId, String actions) {}
    record Page(List<?> rows, boolean more) {}

    private static final Set<String> TYPES = Set.of("DATABASE","IO","TIMEOUT","APPLICATION","UNKNOWN");
    static boolean route(String value) { return ClientReports.ROUTES.contains(value) || "private".equals(value) || LogEvent.ROUTES.containsValue(value); }

    @Transactional(readOnly = true, timeout = 3)
    public Page search(Filter f, long now) {
        int page = f.page == null ? 1 : f.page, size = f.size == null ? 50 : f.size;
        if (page < 1 || page > 20_000 || size < 1 || size > 100 || f.start >= f.end
                || f.end > now + 30_000 || f.start > now || f.start <= 0 || f.end - f.start > 14 * DAY
                || f.source != null && !Set.of("SERVER","CLIENT").contains(f.source)
                || f.type != null && !TYPES.contains(f.type) && !ClientReports.TYPES.contains(f.type)
                || f.route != null && !route(f.route)
                || f.group != null && !f.group.matches("[a-f0-9]{64}")
                || f.client != null && !Trace.version(f.client).equals(f.client)
                || f.server != null && !Trace.version(f.server).equals(f.server)) throw new IllegalArgumentException();
        StringBuilder where = new StringBuilder("""
                FROM log_error_event e JOIN log_error_group g USING(fingerprint)
                WHERE e.terminal_ms>=? AND e.terminal_ms<?""");
        List<Object> args = new ArrayList<>(List.of(f.start, Math.min(f.end, now + 1)));
        String[] columns = {"source","server_version","client_version","error_type","route_key","state","fingerprint"};
        Object[] values = {f.source,f.server,f.client,f.type,f.route,f.state == null ? null : f.state.name(),f.group};
        for (int i = 0; i < columns.length; i++) {
            if (values[i] == null) continue;
            where.append(" AND ").append(columns[i]).append("=?");
            args.add(values[i]);
        }
        args.add(size + 1);
        args.add((page - 1) * size);
        String sql = f.group == null ? """
                SELECT * FROM (SELECT fingerprint,state,revision,occurrences,terminal_ms,route_key,error_type,source,
                server_version,client_version,COUNT(*) OVER(PARTITION BY fingerprint) AS hits,
                ROW_NUMBER() OVER(PARTITION BY fingerprint ORDER BY terminal_ms DESC,event_key DESC) AS rn
                """ + where + ") x WHERE rn=1 ORDER BY terminal_ms DESC,fingerprint LIMIT ? OFFSET ?"
                : "SELECT e.* " + where + " ORDER BY terminal_ms DESC,event_key DESC LIMIT ? OFFSET ?";
        List<?> rows = db.query(sql, (r, i) -> {
            String route = r.getString("route_key"), type = r.getString("error_type");
            String server = Trace.version(r.getString("server_version")), client = Trace.version(r.getString("client_version"));
            long time = r.getLong("terminal_ms");
            String source = r.getString("source");
            boolean reported = "CLIENT".equals(source);
            if (reported ? !ClientReports.ROUTES.contains(route) || !ClientReports.TYPES.contains(type)
                    : !"SERVER".equals(source) || !route(route) || !TYPES.contains(type))
                throw new IllegalStateException();
            if (f.group == null) {
                String key = r.getString("fingerprint");
                if (!key.matches("[0-9a-f]{64}")) throw new IllegalStateException();
                return new Summary(key, State.valueOf(r.getString("state")), r.getLong("revision"),
                        r.getLong("occurrences"), r.getLong("hits"), time, route, type, server, client, source);
            }
            return new Detail(time, source, route, type, SafeFields.reason(r.getString("reason_code")),
                    server, client, r.getObject("http_status",Integer.class), r.getObject("biz_code",Integer.class),
                    r.getObject("duration_ms",Long.class), reported ? ClientReports.frames(route, r.getString("frames")) : SafeFields.frames(route,r.getString("frames")),
                    SafeFields.id(r.getString("error_id")), SafeFields.id(r.getString("trace_id")),
                    SafeFields.id(r.getString("operation_id")), reported ? ClientReports.actions(r.getString("actions")) : null);
        }, args.toArray());
        return new Page(rows.subList(0, Math.min(size, rows.size())), rows.size() > size);
    }
}
