package com.example.fitapp.insights;

import com.example.fitapp.common.BusinessException;
import com.example.fitapp.common.ResultCode;
import com.example.fitapp.common.Result;
import com.example.fitapp.security.UserContext;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.*;

import static com.example.fitapp.insights.TrafficMonitor.now;

@RestController
@RequestMapping("/api/admin/security")
@RequiredArgsConstructor
class SecurityController {
    private final JdbcTemplate db;
    private final ClientAddress address;

    record Search(String tab, String ip, int days, Long before) {}
    record Entry(long id, LocalDateTime time, String ip, String action, Long actor, int code,
                 String target, long hits, boolean blocked) {}
    record Page(String current, List<Entry> rows, Long next) {}
    record Change(String ip, Boolean blocked) {}

    @PostMapping("/query")
    Result<Page> query(@RequestBody Search query, HttpServletRequest request) {
        String current = address.get(request);
        String ip = query.ip() == null || query.ip().isBlank() ? "" : ClientAddress.require(query.ip().trim());
        var from = AnalyticsController.start(now().toLocalDate(), query.days());
        long cursor = query.before() == null ? Long.MAX_VALUE : query.before();
        if ("blocks".equals(query.tab())) {
            var rows = db.query("""
                    SELECT ip,created_at FROM ip_block WHERE (?='' OR ip=?) ORDER BY created_at DESC,ip
                    LIMIT 51 OFFSET ?
                    """, (r, n) -> new Entry(0, r.getObject(2, LocalDateTime.class), r.getString(1),
                    "已封禁", null, 0, null, 1, true), ip, ip, query.before() == null ? 0 : Math.max(0, cursor));
            return page(current, rows, query.before() == null ? 50 : cursor + 50);
        }
        List<Entry> rows;
        if ("alerts".equals(query.tab())) {
            // 北京时间固定十分钟窗口。先按来源聚合，再按各组最新记录分页。
            rows = db.query("""
                    SELECT MAX(e.id),MAX(e.happened),e.ip,
                           CASE WHEN SUM(e.kind='BLOCK')>0 THEN '命中黑名单'
                                WHEN SUM(e.action='POST /api/auth/login' AND e.result_code<>0)>=5 THEN '多次登录失败'
                                ELSE '高频访问' END,
                           NULL,MAX(e.result_code),NULL,COUNT(*),b.ip IS NOT NULL
                    FROM traffic_event e LEFT JOIN ip_block b ON e.ip=b.ip
                    WHERE e.happened>=? AND (?='' OR e.ip=?)
                    GROUP BY e.ip,b.ip,DATE(e.happened),HOUR(e.happened),FLOOR(MINUTE(e.happened)/10)
                    HAVING MAX(e.id)<? AND (COUNT(*)>=120 OR SUM(e.kind='BLOCK')>0 OR
                           SUM(e.action='POST /api/auth/login' AND e.result_code<>0)>=5)
                    ORDER BY 1 DESC LIMIT 51
                    """, SecurityController::entry, from, ip, ip, cursor);
        } else {
            String filter = switch (Objects.toString(query.tab(), "")) {
                case "logins" -> "e.action IN ('POST /api/auth/login','POST /api/auth/register')";
                case "audit" -> """
                        e.kind='API' AND (e.action LIKE '% /api/admin/%'
                        OR (e.action NOT LIKE 'GET %' AND e.action NOT LIKE '% /api/auth/%'))
                        """;
                case "access" -> "1=1";
                default -> throw new BusinessException(ResultCode.BAD_REQUEST, "未知安全记录类型");
            };
            rows = db.query("""
                    SELECT e.id,e.happened,e.ip,
                           IF(e.kind='VIEW',CONCAT('浏览 · ',e.action),e.action),
                           e.user_id,e.result_code,e.target_ip,1,b.ip IS NOT NULL
                    FROM traffic_event e LEFT JOIN ip_block b ON e.ip=b.ip
                    WHERE e.happened>=? AND (?='' OR e.ip=?) AND e.id<? AND
                    """ + filter + " ORDER BY e.id DESC LIMIT 51", SecurityController::entry, from, ip, ip, cursor);
        }
        return page(current, rows, rows.size() > 50 ? rows.get(49).id() : 0);
    }

    private static Entry entry(java.sql.ResultSet r, int n) throws java.sql.SQLException {
        return new Entry(r.getLong(1), r.getObject(2, LocalDateTime.class), r.getString(3),
                r.getString(4), r.getObject(5, Long.class), r.getInt(6), r.getString(7),
                r.getLong(8), r.getBoolean(9));
    }

    private static Result<Page> page(String current, List<Entry> rows, long next) {
        return Result.success(new Page(current, rows.stream().limit(50).toList(), rows.size() > 50 ? next : null));
    }

    @PostMapping("/block")
    @Transactional
    public Result<Void> change(@RequestBody Change change, HttpServletRequest request) {
        String ip = ClientAddress.require(change.ip());
        String current = address.get(request);
        if (change.blocked() == null) throw new BusinessException(ResultCode.BAD_REQUEST, "请选择操作");
        if (change.blocked() && (current.isBlank() || current.equals(ip))) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "无法确认来源或正在封禁当前 IP");
        }
        long actor = UserContext.requireUserId();
        if (change.blocked()) {
            db.update("INSERT INTO ip_block(ip,created_at) VALUES(?,?) ON DUPLICATE KEY UPDATE ip=ip", ip, now());
        } else {
            db.update("DELETE FROM ip_block WHERE ip=?", ip);
        }
        db.update("""
                INSERT INTO traffic_event(happened,kind,ip,user_id,action,result_code,target_ip)
                VALUES(?,'API',?,?,?,0,?)
                """, now(), current, actor, change.blocked() ? "POST /api/admin/security/block · 封禁"
                : "POST /api/admin/security/block · 解封", ip);
        request.setAttribute("traffic.audited", true);
        return Result.success();
    }
}
