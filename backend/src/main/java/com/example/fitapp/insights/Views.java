package com.example.fitapp.insights;

import com.example.fitapp.common.Result;
import com.example.fitapp.security.UserContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.Clock;
import java.time.ZoneId;
import java.util.*;

import static com.example.fitapp.insights.TrafficMonitor.now;

@RestController
@RequiredArgsConstructor
class Views {
    private static final Map<String, String> PAGES = Map.ofEntries(
            Map.entry("pages/home/index", "首页"),
            Map.entry("pages/login/index", "登录"),
            Map.entry("pages/session/index", "训练中"),
            Map.entry("pages/summary/index", "训练完成"),
            Map.entry("pages/log/index", "训练日志"),
            Map.entry("pages/detail/index", "训练详情"),
            Map.entry("pages/stats/index", "统计"),
            Map.entry("pages/body/index", "身体档案"),
            Map.entry("pages/bowel/index", "排便记录"),
            Map.entry("pages/eat-count/index", "边吃边数"),
            Map.entry("pages/changelog/index", "更新日志"),
            Map.entry("pages/library/index", "动作库"),
            Map.entry("pages/exercise-detail/index", "动作详情"),
            Map.entry("pages/plans/index", "训练计划"),
            Map.entry("pages/plan-edit/index", "编辑计划"),
            Map.entry("pages/diet/index", "饮食记录"),
            Map.entry("pages/foods/index", "食物库"),
            Map.entry("pages/food-edit/index", "编辑食物"),
            Map.entry("pages/food-detail/index", "食物详情"),
            Map.entry("pages/settings/index", "设置"),
            Map.entry("pages/week/index", "训练安排"),
            Map.entry("pages/profile/index", "我的"),
            Map.entry("pages/album/index", "照片"),
            Map.entry("pages/trash/index", "回收站"),
            Map.entry("pages/recognition-log/index", "识别明细"),
            Map.entry("pages/recognition-log/detail", "识别详情"),
            Map.entry("pages/recognition-log/stats", "用量统计"),
            Map.entry("pages/diary/index", "日记"),
            Map.entry("pages/diary-entry/index", "日记"),
            Map.entry("pages/agent/index", "外部 agent"),
            Map.entry("pages/account/index", "账号"));
    private final JdbcTemplate db;
    private final ClientAddress address;
    private final TrafficMonitor monitor;
    private final Map<String, Integer> rates = new HashMap<>();
    private long minute;

    record View(@NotNull @Pattern(regexp = "[0-9a-f]{32}") String visitor,
                @NotNull @Size(max = 60) String page,
                @NotNull @Pattern(regexp = "[a-zA-Z0-9.-]{0,80}") String source,
                @NotNull @Size(max = 64) String zone, boolean pulse) {}

    synchronized boolean allowed(String ip, Clock clock) {
        // 持锁后再读时间，避免跨分钟排队的请求将计数窗口切回上一分钟。
        long bucket = clock.millis() / 60000;
        if (minute != bucket) {
            rates.clear();
            minute = bucket;
        }
        if (rates.size() >= 4096 && !rates.containsKey(ip)) return false;
        return rates.merge(ip, 1, Integer::sum) <= 120;
    }

    @PostMapping({"/api/traffic/public", "/api/traffic/view"})
    Result<Void> collect(@Valid @RequestBody View view, HttpServletRequest req) {
        String page = PAGES.get(view.page());
        if (page == null) return Result.fail(400, "未知页面");
        String ip = address.get(req);
        if (!allowed(ip, Clock.systemUTC())) return Result.fail(429, "上报频率过高");
        if (monitor.skipOptional()) return Result.success();
        var time = now();
        Long actor = UserContext.getUserId();
        if (view.pulse()) {
            db.update("""
                    UPDATE traffic_event SET last_seen=? WHERE visitor=? AND user_id <=> ?
                    AND happened>=? ORDER BY id DESC LIMIT 1
                    """, time, view.visitor(), actor, time.minusDays(30));
        } else {
            String zone = ZoneId.getAvailableZoneIds().contains(view.zone()) ? view.zone() : "未知";
            db.update("""
                    INSERT INTO traffic_event(happened,kind,ip,user_id,action,result_code,visitor,
                                              source_name,device,zone_name,last_seen)
                    VALUES(?,'VIEW',?,?,?,0,?,?,?,?,?)
                    """, time, ip, actor, page, view.visitor(), view.source().isEmpty() ? "直接访问" : view.source(),
                    device(req.getHeader("User-Agent")), zone, time);
        }
        return Result.success();
    }

    static String device(String agent) {
        if (agent == null) return "未知";
        if (agent.contains("Android")) return "Android";
        if (agent.contains("iPhone") || agent.contains("iPad")) return "iOS";
        if (agent.contains("Windows")) return "Windows";
        if (agent.contains("Macintosh")) return "macOS";
        if (agent.contains("Linux")) return "Linux";
        return "其他";
    }
}
