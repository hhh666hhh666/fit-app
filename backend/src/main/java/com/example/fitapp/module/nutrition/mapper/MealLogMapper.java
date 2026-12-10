package com.example.fitapp.module.nutrition.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.fitapp.module.nutrition.entity.MealLog;
import com.example.fitapp.module.nutrition.vo.DailyNutritionRow;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;
import java.util.List;

public interface MealLogMapper extends BaseMapper<MealLog> {

    /**
     * 逐日营养合计（趋势用）：实际摄入 = per100 × grams ÷ 100，按日聚合。
     * 只返回有记录的日期；缺日在服务端补零。
     */
    @Select("""
            SELECT log_date,
                   SUM(kcal_per100 * grams / 100)    AS kcal,
                   SUM(protein_per100 * grams / 100) AS protein,
                   SUM(carb_per100 * grams / 100)    AS carb,
                   SUM(fat_per100 * grams / 100)     AS fat
            FROM meal_log
            WHERE user_id = #{userId} AND log_date BETWEEN #{from} AND #{to}
            GROUP BY log_date
            """)
    List<DailyNutritionRow> selectDailyTotals(@Param("userId") Long userId,
                                              @Param("from") LocalDate from,
                                              @Param("to") LocalDate to);

    /**
     * 该用户最早有数据的一天（`meal_log` 与 `diet_daily` 取更早者；都没有则 null）。
     * 用作趋势的默认起点——前端的「数据窗口＝全部历史」（ADR 0015）。
     */
    @Select("""
            SELECT MIN(d) FROM (
                SELECT MIN(log_date) AS d FROM meal_log WHERE user_id = #{userId}
                UNION ALL
                SELECT MIN(log_date) AS d FROM diet_daily WHERE user_id = #{userId}
            ) t
            """)
    LocalDate selectEarliestDate(@Param("userId") Long userId);

    /** 取最新两个仍有条目的加餐批次，批次内按写入顺序倒排。 */
    @Select("""
            SELECT ml.id, ml.snack_batch_id, ml.food_id, ml.grams, ml.portion_unit, ml.portion_grams
            FROM meal_log ml
            JOIN (
                SELECT snack_batch_id
                FROM meal_log
                WHERE user_id = #{userId} AND meal = 'snack' AND snack_batch_id IS NOT NULL
                GROUP BY snack_batch_id
                ORDER BY snack_batch_id DESC
                LIMIT 2
            ) recent ON recent.snack_batch_id = ml.snack_batch_id
            WHERE ml.user_id = #{userId} AND ml.meal = 'snack'
            ORDER BY ml.snack_batch_id DESC, ml.id DESC
            """)
    List<MealLog> selectRecentSnackBatches(@Param("userId") Long userId);

    /** 这些食物各被这个用户最后一次记进餐里是什么时候（保存那一刻；记一餐列表排序用，和 FoodMapper.search 同口径，ADR 0064）。 */
    @Select("""
            <script>
            SELECT food_id AS fid, MAX(created_at) AS last FROM meal_log
            WHERE user_id = #{userId}
              AND food_id IN <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            GROUP BY food_id
            </script>
            """)
    List<java.util.Map<String, Object>> lastUsedByFood(@Param("userId") Long userId,
                                                        @Param("ids") List<Long> ids);
}
