package com.example.fitapp.insights;

import com.example.fitapp.common.BusinessException;
import com.example.fitapp.common.ResultCode;
import com.example.fitapp.common.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static com.example.fitapp.insights.TrafficMonitor.now;

@RestController
@RequestMapping("/api/admin/analytics")
@RequiredArgsConstructor
class AnalyticsController {
    private final JdbcTemplate db;
    private final TrafficMonitor monitor;
    private final CountryIndex countries;

    static LocalDate start(LocalDate today, int days) {
        if (days != 7 && days != 30) throw new BusinessException(ResultCode.BAD_REQUEST, "请选择近 7 或 30 天");
        return today.minusDays(days - 1);
    }

    record Day(LocalDate day, int pv, int uv, int active, int added) {}
    record Item(String label, long total) {}
    record Retention(int offset, long eligible, long returned) {}
    record Summary(LocalDateTime measured, LocalDateTime firstEvent, int accounts, int online,
                   int visitors, int ips, int active, int newcomers, List<Day> trend,
                   List<Retention> retention, List<Item> pages, List<Item> sources, List<Item> devices,
                   List<Item> regions, List<Item> zones, List<Item> features, long dropped) {}

    @GetMapping
    Result<Summary> summary(@RequestParam(defaultValue = "30") int days) {
        LocalDateTime measured = now();
        LocalDate today = measured.toLocalDate();
        LocalDate from = start(today, days);
        LocalDateTime first = db.queryForObject("SELECT MIN(happened) FROM traffic_event", LocalDateTime.class);
        var daily = new TreeMap<LocalDate, Day>();
        for (var d = from; !d.isAfter(today); d = d.plusDays(1)) daily.put(d, new Day(d, 0, 0, 0, 0));
        db.query("""
                SELECT DATE(happened), COUNT(*), COUNT(DISTINCT visitor), COUNT(DISTINCT user_id)
                FROM traffic_event WHERE kind='VIEW' AND happened>=? AND happened<=? GROUP BY DATE(happened)
                """, rs -> {
            var date = rs.getObject(1, LocalDate.class);
            daily.put(date, new Day(date, rs.getInt(2), rs.getInt(3), rs.getInt(4), 0));
        }, from, measured);
        db.query("""
                SELECT DATE(created_at),COUNT(*) FROM user WHERE created_at>=? AND created_at<=?
                GROUP BY DATE(created_at)
                """, rs -> {
            var date = rs.getObject(1, LocalDate.class);
            Day d = daily.get(date);
            daily.put(date, new Day(date, d.pv, d.uv, d.active, rs.getInt(2)));
        }, from, measured);
        int[] totals = db.queryForObject("""
                SELECT COUNT(DISTINCT visitor), COUNT(DISTINCT NULLIF(ip,'')), COUNT(DISTINCT user_id),
                       COUNT(DISTINCT IF(u.created_at>=?,user_id,NULL))
                FROM traffic_event e LEFT JOIN user u ON u.id=e.user_id
                WHERE kind='VIEW' AND happened>=? AND happened<=?
                """, (rs, n) -> new int[]{rs.getInt(1),rs.getInt(2),rs.getInt(3),rs.getInt(4)}, from, from, measured);
        var features = new ArrayList<>(items("""
                SELECT feature,COUNT(*) FROM (
                    SELECT CASE
                        WHEN action IN ('POST /api/diet/meals','POST /api/diet/meals/custom',
                            'POST /api/diet/meals/batch','POST /api/diet/meals/counted') THEN '饮食记录'
                        WHEN action='POST /api/workouts' THEN '训练记录'
                        WHEN action='POST /api/body' THEN '身体记录'
                        WHEN action='POST /api/plans' THEN '新建计划'
                        WHEN action='POST /api/diary' THEN '写日记'
                    END feature FROM traffic_event
                    WHERE happened>=? AND kind='API' AND result_code=0
                ) f WHERE feature IS NOT NULL GROUP BY feature
                """, from));
        features.add(new Item("按计划训练", count(
                "SELECT COUNT(*) FROM workout WHERE plan_id IS NOT NULL AND created_at>=?", from)));
        for (String feature : List.of("饮食记录", "训练记录", "身体记录", "新建计划", "写日记")) {
            if (features.stream().noneMatch(item -> item.label().equals(feature))) features.add(new Item(feature, 0));
        }
        features.sort(Comparator.comparingLong(Item::total).reversed());
        return Result.success(new Summary(measured, first, count("SELECT COUNT(*) FROM user"),
                count("SELECT COUNT(DISTINCT visitor) FROM traffic_event WHERE last_seen>=?", measured.minusMinutes(5)),
                totals[0], totals[1], totals[2], totals[3], List.copyOf(daily.values()),
                retention(first, from, today),
                distribution("action", from), distribution("source_name", from), distribution("device", from),
                regions(from), distribution("zone_name", from), features, monitor.lost()));
    }

    private List<Item> regions(LocalDate from) {
        Map<String, Long> totals = new HashMap<>();
        db.query("SELECT ip,COUNT(*) FROM traffic_event WHERE kind='VIEW' AND happened>=? GROUP BY ip",
                rs -> { totals.merge(countries.region(rs.getString(1)), rs.getLong(2), Long::sum); }, from);
        return totals.entrySet().stream().map(e -> new Item(e.getKey(), e.getValue()))
                .sorted(Comparator.comparingLong(Item::total).reversed().thenComparing(Item::label))
                .limit(50).toList();
    }

    private int count(String sql, Object... args) {
        return db.queryForObject(sql, Integer.class, args);
    }

    // 列名仅由上面的固定调用提供。
    private List<Item> distribution(String column, LocalDate from) {
        return items("SELECT " + column + ",COUNT(*) FROM traffic_event WHERE kind='VIEW' AND happened>=? "
                + "GROUP BY 1 ORDER BY 2 DESC,1 LIMIT 50", from);
    }

    private List<Item> items(String sql, LocalDate from) {
        return db.query(sql, (r, n) -> new Item(r.getString(1), r.getLong(2)), from);
    }

    private List<Retention> retention(LocalDateTime first, LocalDate from, LocalDate today) {
        if (first == null) return List.of(new Retention(1, 0, 0), new Retention(7, 0, 0));
        LocalDate cohort = first.toLocalDate().isBefore(from) ? from : first.toLocalDate();
        return List.of(retention(cohort, today, 1), retention(cohort, today, 7));
    }

    private Retention retention(LocalDate from, LocalDate today, int offset) {
        return db.queryForObject("""
                SELECT COUNT(*), COUNT(DISTINCT CASE WHEN v.user_id IS NOT NULL THEN u.id END)
                FROM user u LEFT JOIN (
                    SELECT DISTINCT user_id,DATE(happened) d FROM traffic_event
                    WHERE kind='VIEW' AND happened>=? AND user_id IS NOT NULL
                ) v ON v.user_id=u.id AND DATEDIFF(v.d,u.created_at)=?
                WHERE u.created_at>=? AND u.created_at<?
                """, (r, n) -> new Retention(offset, r.getLong(1), r.getLong(2)),
                from, offset, from, today.minusDays(offset));
    }

    record Performance(String action, long calls, long failures, long average, long peak, long slow) {}

    @GetMapping("/performance")
    Result<List<Performance>> performance(@RequestParam(defaultValue = "7") int days) {
        return Result.success(db.query("""
                SELECT action,COUNT(*),SUM(result_code<>0),ROUND(AVG(elapsed_ms)),MAX(elapsed_ms),
                       SUM(elapsed_ms>=1000) FROM traffic_event
                WHERE kind='API' AND happened>=? AND action NOT LIKE '% /api/admin/analytics%'
                AND action NOT LIKE '% /api/admin/security/%' AND action NOT LIKE '% /api/admin/logs/%'
                AND action NOT LIKE '% /api/admin/space' AND action NOT LIKE '% /api/admin/space/%'
                GROUP BY action ORDER BY 4 DESC,2 DESC
                """, (r, n) -> new Performance(r.getString(1), r.getLong(2), r.getLong(3),
                r.getLong(4), r.getLong(5), r.getLong(6)), start(now().toLocalDate(), days)));
    }
}
