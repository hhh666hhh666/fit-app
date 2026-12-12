package com.example.fitapp.module.nutrition.controller;

import com.example.fitapp.common.PhotoUploadInfoReader;
import com.example.fitapp.common.PhotoDetailVO;
import com.example.fitapp.common.PhotoData;
import com.example.fitapp.common.Result;
import com.example.fitapp.module.nutrition.dto.MealBatchDTO;
import com.example.fitapp.module.nutrition.dto.MealCountDTO;
import com.example.fitapp.module.nutrition.dto.PickHideDTO;
import com.example.fitapp.module.nutrition.dto.MealCustomDTO;
import com.example.fitapp.module.nutrition.dto.MealLogDTO;
import com.example.fitapp.module.nutrition.dto.MealTimeDTO;
import com.example.fitapp.module.nutrition.dto.MealUpdateDTO;
import com.example.fitapp.module.nutrition.dto.WaterDTO;
import com.example.fitapp.module.nutrition.dto.WaterDrinkDTO;
import com.example.fitapp.module.nutrition.entity.MealPhoto;
import com.example.fitapp.module.nutrition.service.DietService;
import com.example.fitapp.module.nutrition.service.MealPickService;
import com.example.fitapp.module.nutrition.vo.MealPickVO;
import com.example.fitapp.module.nutrition.vo.SnackSuggestionVO;
import com.example.fitapp.module.nutrition.vo.DayOverviewVO;
import com.example.fitapp.module.nutrition.vo.MealItemVO;
import com.example.fitapp.module.nutrition.vo.StorageVO;
import com.example.fitapp.module.nutrition.vo.TrendVO;
import com.example.fitapp.module.nutrition.vo.WaterDrinkVO;
import com.example.fitapp.security.UserContext;
import jakarta.servlet.http.Part;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 饮食记录接口：当日总览 / 条目增改删 / 每餐照片（上传即替换、读取直出图片）/ 饮水 / 趋势。
 */
@RestController
@RequestMapping("/api/diet")
@RequiredArgsConstructor
public class DietController {

    private final DietService dietService;
    private final PhotoUploadInfoReader infoReader;
    private final MealPickService mealPickService;

    @GetMapping
    public Result<DayOverviewVO> day(@RequestParam String date) {
        return Result.success(dietService.day(UserContext.requireUserId(), date));
    }

    /**
     * 记一餐弹层的列表（scope #48）：食物库的食物和近 30 天吃过的临时条目排在一起。
     * 每行是 {type: food, food: {...}} 或 {type: temp, temp: {...}}。
     */
    @GetMapping("/picks")
    public Result<List<MealPickVO>> picks(@RequestParam(required = false) String q,
                                          @RequestParam(defaultValue = "200") int limit) {
        return Result.success(mealPickService.picks(UserContext.requireUserId(), q, limit));
    }

    @GetMapping("/snack-suggestion")
    public Result<SnackSuggestionVO> snackSuggestion() {
        return Result.success(mealPickService.snackSuggestion(UserContext.requireUserId()));
    }

    @PostMapping("/meals")
    public Result<MealItemVO> addMeal(@Valid @RequestBody MealLogDTO body) {
        return Result.success(dietService.addMeal(UserContext.requireUserId(), body));
    }

    /** 记一条临时条目（ADR 0052）：AI 识别后核对过的「临时食物」，不进食物库，只落这一条。 */
    /** 从记一餐列表里移除一种吃过的临时条目（已经记下的不动）。 */
    @PostMapping("/picks/hide")
    public Result<Void> hidePick(@Valid @RequestBody PickHideDTO body) {
        mealPickService.hide(UserContext.requireUserId(), body);
        return Result.success();
    }

    /** 边吃边数吃完了（ADR 0067）：数过的几种一次记进同一餐。 */
    @PostMapping("/meals/counted")
    public Result<List<MealItemVO>> addCounted(@Valid @RequestBody MealCountDTO body) {
        return Result.success(dietService.addCounted(UserContext.requireUserId(), body));
    }

    @PostMapping("/meals/custom")
    public Result<MealItemVO> addCustomMeal(@Valid @RequestBody MealCustomDTO body) {
        return Result.success(dietService.addCustomMeal(UserContext.requireUserId(), body));
    }

    /** 批量加条目（食物组合「整份加入」用）：一次事务落多条，返回新增的条目。 */
    @PostMapping("/meals/batch")
    public Result<List<MealItemVO>> addMealsBatch(@Valid @RequestBody MealBatchDTO body) {
        return Result.success(dietService.addMealsBatch(UserContext.requireUserId(), body));
    }

    @PutMapping("/meals/{id}")
    public Result<MealItemVO> updateMeal(@PathVariable Long id, @Valid @RequestBody MealUpdateDTO body) {
        return Result.success(dietService.updateMeal(UserContext.requireUserId(), id, body));
    }

    /** 改时刻（ADR 0062）：三餐整餐一起改，加餐按选中的条目改；time 为空＝清除。 */
    @PutMapping("/meals/time")
    public Result<List<MealItemVO>> retime(@Valid @RequestBody MealTimeDTO body) {
        return Result.success(dietService.retime(UserContext.requireUserId(), body));
    }

    @DeleteMapping("/meals/{id}")
    public Result<Void> deleteMeal(@PathVariable Long id) {
        dietService.deleteMeal(UserContext.requireUserId(), id);
        return Result.success();
    }

    /** 给某餐加一张照片（multipart；字段名 file），返回它的 id。 */
    @PostMapping("/photos")
    public Result<Long> uploadPhoto(@RequestParam String date,
                                    @RequestParam String meal,
                                    @RequestParam("file") MultipartFile file,
                                    @RequestPart(value = "info", required = false) Part info) {
        return Result.success(dietService.savePhoto(UserContext.requireUserId(), date, meal, file, infoReader.read(info)));
    }

    /** 相册列表（按日期倒序、同日早→晚；只出元数据，图片数据由前端逐个取）。 */
    @GetMapping("/photos")
    public Result<List<MealPhoto>> album(@RequestParam(required = false) Integer offset,
                                         @RequestParam(required = false) Integer limit) {
        return Result.success(dietService.album(UserContext.requireUserId(), offset, limit));
    }

    /** 某一餐的全部照片（只出元数据）。 */
    @GetMapping("/photos/of-meal")
    public Result<List<MealPhoto>> mealPhotos(@RequestParam String date, @RequestParam String meal) {
        return Result.success(dietService.mealPhotos(UserContext.requireUserId(), date, meal));
    }

    @GetMapping("/photos/{id}/details")
    public Result<PhotoDetailVO> details(@PathVariable Long id) {
        return Result.success(dietService.details(UserContext.requireUserId(), id));
    }

    /** 直出图片二进制（不走 Result 信封）；前端带 token fetch → blob 展示。 */
    @GetMapping("/photos/{id}")
    public ResponseEntity<Resource> photo(@PathVariable Long id) {
        return photoResponse(dietService.readPhoto(UserContext.requireUserId(), id, false));
    }

    /** 缩略图（相册与列表用；无缩略图的老数据回退原图）。 */
    @GetMapping("/photos/{id}/thumb")
    public ResponseEntity<Resource> photoThumb(@PathVariable Long id) {
        return photoResponse(dietService.readPhoto(UserContext.requireUserId(), id, true));
    }

    /** 删除一张餐照。 */
    @DeleteMapping("/photos/{id}")
    public Result<Void> deletePhoto(@PathVariable Long id) {
        dietService.deletePhoto(UserContext.requireUserId(), id);
        return Result.success();
    }

    private static ResponseEntity<Resource> photoResponse(PhotoData d) {
        return PhotoData.response(d);
    }

    /** 存储占用（ADR 0013）：目前只统计图片一类（已用 / 张数 / 上限）。 */
    @GetMapping("/storage")
    public Result<StorageVO> storage() {
        return Result.success(dietService.storage(UserContext.requireUserId()));
    }

    /** 饮水加减一笔，返回该日最新累计（ml）。 */
    /** 记一笔饮水（ADR 0059）；时刻不给就用现在的钟点。 */
    @PostMapping("/water/drinks")
    public Result<WaterDrinkVO> addDrink(@Valid @RequestBody WaterDrinkDTO body) {
        return Result.success(dietService.addDrink(UserContext.requireUserId(), body));
    }

    /** 改一笔饮水的毫升数或时刻。 */
    @PutMapping("/water/drinks/{id}")
    public Result<WaterDrinkVO> updateDrink(@PathVariable Long id, @Valid @RequestBody WaterDrinkDTO body) {
        return Result.success(dietService.updateDrink(UserContext.requireUserId(), id, body));
    }

    /** 删一笔饮水（不进回收站）。 */
    @DeleteMapping("/water/drinks/{id}")
    public Result<Void> deleteDrink(@PathVariable Long id) {
        dietService.deleteDrink(UserContext.requireUserId(), id);
        return Result.success();
    }

    @PostMapping("/water")
    public Result<Integer> water(@Valid @RequestBody WaterDTO body) {
        return Result.success(dietService.addWater(UserContext.requireUserId(), body));
    }

    /**
     * 趋势。给了 from/to 就按起止日期取；都没给则自动从**最早一条记录**起（ADR 0015，
     * 前端一次拉全量、在本地缩放平移）。兼容旧的 days 参数（无历史时按最近 days 天）。
     */
    @GetMapping("/trend")
    public Result<TrendVO> trend(@RequestParam(required = false) String from,
                                 @RequestParam(required = false) String to,
                                 @RequestParam(required = false) Integer days) {
        return Result.success(dietService.trend(UserContext.requireUserId(), from, to, days));
    }
}
