package com.example.fitapp.module.nutrition.service;

import com.example.fitapp.common.BusinessException;
import com.example.fitapp.common.ResultCode;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Map;

/**
 * 条目和饮水的「时刻」（ADR 0059）：几点几分吃喝的，只到分；接口里一律写 {@code HH:mm}。
 *
 * <p>默认时刻与记一餐弹层采用同一规则，服务端给未传时刻的调用兜底（ADR 0069）。</p>
 */
public final class EntryTime {

    /** DTO 校验用：00:00–23:59。 */
    public static final String PATTERN = "([01]\\d|2[0-3]):[0-5]\\d";

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");
    private static final long PREFILL_WINDOW_MINUTES = 120;
    private static final Map<String, LocalTime> MEAL_DEFAULT = Map.of(
            "breakfast", LocalTime.of(8, 0),
            "lunch", LocalTime.of(12, 0),
            "dinner", LocalTime.of(18, 0));

    private EntryTime() {
    }

    /** 给了就解析，没给就按默认规则；{@code meal} 为 null 表示饮水。 */
    public static LocalTime resolve(String time, LocalDate date, String meal) {
        return resolve(time, date, meal, LocalDateTime.now(ZONE));
    }

    static LocalTime resolve(String time, LocalDate date, String meal, LocalDateTime reference) {
        if (time != null && !time.isBlank()) {
            return parse(time);
        }
        LocalTime now = reference.toLocalTime().truncatedTo(ChronoUnit.MINUTES);
        LocalTime standard = meal == null ? null : MEAL_DEFAULT.get(meal);
        if (standard == null) {
            return now;
        }
        if (!date.equals(reference.toLocalDate())
                || Math.abs(ChronoUnit.MINUTES.between(standard, now)) > PREFILL_WINDOW_MINUTES) {
            return standard;
        }
        return now;
    }

    public static LocalTime parse(String time) {
        if (time == null || !time.matches(PATTERN)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "时刻格式不正确");
        }
        return LocalTime.parse(time, HH_MM);
    }

    /** {@code HH:mm}；null 原样返回（老条目没有时刻）。 */
    public static String format(LocalTime t) {
        return t == null ? null : t.format(HH_MM);
    }
}
