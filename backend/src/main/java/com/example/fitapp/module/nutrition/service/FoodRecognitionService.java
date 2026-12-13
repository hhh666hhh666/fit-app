package com.example.fitapp.module.nutrition.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.fitapp.common.BusinessException;
import com.example.fitapp.common.ResultCode;
import com.example.fitapp.config.RecognitionProperties;
import com.example.fitapp.module.nutrition.dto.FoodSaveDTO;
import com.example.fitapp.module.nutrition.dto.RecognitionTurn;
import com.example.fitapp.module.nutrition.entity.Food;
import com.example.fitapp.module.nutrition.entity.FoodRecognition;
import com.example.fitapp.module.nutrition.mapper.FoodMapper;
import com.example.fitapp.module.nutrition.mapper.FoodRecognitionMapper;
import com.example.fitapp.module.nutrition.vo.FoodDraftVO;
import com.example.fitapp.module.nutrition.vo.MealDraftVO;
import com.example.fitapp.module.nutrition.vo.RecognitionLogDetailVO;
import com.example.fitapp.module.nutrition.vo.RecognitionStatsVO;
import com.example.fitapp.module.nutrition.vo.RecognitionUsageVO;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import jakarta.validation.groups.Default;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Base64;

/**
 * 营养成分表照片识别（ADR 0018）：照片 → DashScope 多模态 → **草稿（不落库）**。
 *
 * <p>三条铁律在这里落地：</p>
 * <ul>
 *   <li><b>Key 不出服务端</b>：前端只把照片发给本服务，由本服务转发（前端直连＝公开 Key）。</li>
 *   <li><b>模型只照抄</b>：kJ→kcal、NRV% 剔除、每份→每100 全在 {@link LabelDraftParser} 做。</li>
 *   <li><b>失败的调用也记账</b>：token 真实花了；{@code success=0} 与 tokens 一起落流水。</li>
 * </ul>
 * 保存由既有的 {@code POST /api/foods} 完成（用户在校对页确认后走原路径），
 * 所以本服务没有任何写 food 表的代码。
 */
@Service
@RequiredArgsConstructor
public class FoodRecognitionService {

    private static final Logger log = LoggerFactory.getLogger(FoodRecognitionService.class);

    /**
     * 单张图片上限（字节）：上传通用上限是 50MB（ADR 0051），识别这里单独收到 5MB——
     * base64 编码体积涨约 33%，别顶着上游限制传。
     */
    private static final long MAX_IMAGE_BYTES = 5L * 1024 * 1024;

    /** 用量明细分页的默认/最大页大小。 */
    private static final int LOG_DEFAULT_SIZE = 50;
    private static final int LOG_MAX_SIZE = 100;

    /**
     * 转录 prompt。要点：**只照抄不换算**（kJ、NRV%、每份数值原样输出）——
     * 转录是 VL 的强项，算术不是；换算与剔除的服务端实现在 LabelDraftParser。
     */
    static final String PROMPT = """
            你是食品营养标签转录器。用户发来一张食品包装照片，请把包装上的「营养成分表」逐字转写成 JSON。

            硬规则：
            1. 只转录照片里实际印出的内容。不做计算、不做估算、不补充。没印的字段一律 null。
            2. 数值原样给出（纯数字，不带单位）。「营养素参考值%」（NRV%）是比例不是绝对值——放进 nrv，严禁写进 nutrients。
            3. 表格按「每份」印时：serving_grams 填一份的克数，nutrients 填每份的数值；按「每100g/100ml」印时：serving_grams 给 null，nutrients 填每100的数值。两种都原样抄，不要换算。
            4. 能量：印 kJ 填 kj，印大卡/kcal 填 kcal，都印就都填。不要自己换算。
            5. name 取包装上的食品名称（最接近品名的一行；不要带品牌口号、广告语、净含量）。
            6. unit：饮品或按毫升计量的填 "ml"，其余填 "g"。
            7. 看不清或不确定的字段名加进 uncertain（如 ["sodium","sugar"]），数值仍给最佳辨认结果，完全没有就 null。
            8. 照片里没有营养成分表时，只输出 {"error":"no_label"}。

            营养行 → JSON 字段名对照（照这个映射，行名对不上就不填）：
            蛋白质→protein｜脂肪→fat｜碳水化合物→carb｜钠→sodium｜饱和脂肪酸→saturatedFat｜糖→sugar｜反式脂肪酸→transFat｜单不饱和脂肪酸→monoFat｜多不饱和脂肪酸→polyFat｜胆固醇→cholesterol｜膳食纤维→fiber｜可溶性膳食纤维→solubleFiber｜不溶性膳食纤维→insolubleFiber｜淀粉→starch｜乳糖→lactose｜维生素A→va｜维生素D→vd｜维生素E→ve｜维生素B1→vb1｜维生素B2→vb2｜维生素B6→vb6｜维生素B12→vb12｜维生素C→vc｜烟酸→niacin｜叶酸→folate｜泛酸→pantothenic｜生物素→biotin｜钙→calcium｜磷→phosphorus｜钾→potassium｜镁→magnesium｜铁→iron｜锌→zinc｜碘→iodine｜硒→selenium｜铜→copper｜锰→manganese｜氟→fluoride｜铬→chromium｜钼→molybdenum｜水分→water｜灰分→ash｜乙醇→alcohol｜有机酸→organicAcid

            只输出 JSON，不要任何解释文字。格式：
            {"name":"","unit":"g","kj":null,"kcal":null,"serving_grams":null,"nutrients":{"protein":null,"fat":null,"carb":null,"sodium":null,"saturatedFat":null,"sugar":null,"transFat":null,"monoFat":null,"polyFat":null,"cholesterol":null,"fiber":null,"solubleFiber":null,"insolubleFiber":null,"starch":null,"lactose":null,"va":null,"vd":null,"ve":null,"vb1":null,"vb2":null,"vb6":null,"vb12":null,"vc":null,"niacin":null,"folate":null,"pantothenic":null,"biotin":null,"calcium":null,"phosphorus":null,"potassium":null,"magnesium":null,"iron":null,"zinc":null,"iodine":null,"selenium":null,"copper":null,"manganese":null,"fluoride":null,"chromium":null,"molybdenum":null,"water":null,"ash":null,"alcohol":null,"organicAcid":null},"nrv":{},"uncertain":[]}
            """;

    /**
     * 餐次 AI 识别的 prompt（ADR 0052）：一张照片，可能是饭菜也可能是营养成分表。
     * 饭菜＝估算整份重量与整份营养（本服务再按重量换算成每 100）；营养成分表＝沿用「只照抄」口径。
     * 只要 4+1，不要其余几十项——临时条目只记这几项。
     */
    static final String MEAL_PROMPT = """
            你是饮食记录助手。用户发来一张照片，它可能是：
            A. 一份饭菜／食物／饮品的照片；
            B. 食品包装上的「营养成分表」。
            先判断是哪一种，填 kind："photo"（A）或 "label"（B）。

            A（photo）的规则：
            1. name 写简短的中文名称（如「番茄炒蛋盖饭」），不带品牌和形容词。
            2. 估算照片里这一整份的量填 serving_grams（克；饮品按毫升估，unit 填 "ml"，其余 unit 填 "g"）。必须给出估算值。
            3. 按这一整份估算 kcal（大卡）以及 nutrients 里的 protein、fat、carb（克）和 sodium（毫克）。按中国常见做法和用料给最合理的数。
            4. 实在判断不了的项给 null，不要瞎编；拿不准的字段名加进 uncertain（如 ["serving_grams","sodium"]）。
            5. kj 给 null。

            B（label）的规则：
            1. 只转录照片里实际印出的内容，不做计算、不做估算。没印的字段一律 null。
            2. 「营养素参考值%」（NRV%）是比例不是数值，一律不填。
            3. 表格按「每份」印时：serving_grams 填一份的克数，nutrients 填每份的数值；按「每100g/100ml」印时：serving_grams 给 null，nutrients 填每100的数值。都不要换算。
            4. 能量：印 kJ 填 kj，印大卡/kcal 填 kcal，都印就都填。不要自己换算。
            5. name 取包装上的食品名称；unit：饮品或按毫升计量的填 "ml"，其余填 "g"。
            6. 看不清的字段名加进 uncertain，数值仍给最佳辨认结果。

            两种都要做：把你拿不准、需要主人确认才能估得更准的地方，写成 1–3 个简短的大白话问题放进 questions
            （如「这碗米饭是平碗还是冒尖？」「肉是瘦肉还是五花？」），问题要具体到主人一句话就能答；没有就给 []。

            照片里既不是食物也没有营养成分表时，只输出 {"error":"not_food"}。

            只输出 JSON，不要任何解释文字。格式：
            {"kind":"photo","name":"","unit":"g","kj":null,"kcal":null,"serving_grams":null,"nutrients":{"protein":null,"fat":null,"carb":null,"sodium":null},"uncertain":[],"questions":[]}
            """;

    /** 拍照前的提示词接在 prompt 后面（ADR 0060）。 */
    static final String HINT_PREFIX = "\n\n主人拍照前补充的说明（以它为准，和照片矛盾时按它来）：\n";

    /** 主人回复的那一轮，跟在回复后面的要求（ADR 0060）。 */
    static final String FOLLOW_UP = "\n\n请结合主人的回复重新估算，输出完整的 JSON（格式同上）；questions 里只留还没弄清的问题。";

    /** 提示词、单条回复的长度上限（和用量流水的 note 列一致）。 */
    public static final int NOTE_MAX = 500;
    /** 对话最多多少段：轮数不限（ADR 0060），这里只防一次请求大得离谱。 */
    static final int TURNS_MAX = 200;
    /** 一段对话的长度上限（模型一轮的输出通常几百字）。 */
    static final int TURN_CONTENT_MAX = 16000;

    /** 餐次识别：照片判断不了整份重量时的兜底（按 100 当这一份，标「待核对」让用户改）。 */
    private static final BigDecimal FALLBACK_PORTION = new BigDecimal("100");

    private final FoodRecognitionMapper recognitionMapper;
    private final FoodMapper foodMapper;
    private final ObjectMapper objectMapper;
    private final Validator validator;
    private final RecognitionProperties props;
    private final RestClient restClient;

    /**
     * 调用的结果：文本内容 ＋ usage ＋ 详情页要看的几项（思考 token、结束原因、上游请求 ID、
     * 发出去的请求体与收到的完整响应）。短构造给单测用——那几项服务商不一定给，缺了就是 null。
     */
    record DashScopeResponse(String content, int promptTokens, int completionTokens, int cachedTokens,
                             Integer reasoningTokens, String finishReason, String upstreamId,
                             String requestJson, String responseJson) {
        DashScopeResponse(String content, int promptTokens, int completionTokens, int cachedTokens) {
            this(content, promptTokens, completionTokens, cachedTokens, null, null, null);
        }

        DashScopeResponse(String content, int promptTokens, int completionTokens, int cachedTokens,
                          Integer reasoningTokens, String finishReason, String upstreamId) {
            this(content, promptTokens, completionTokens, cachedTokens, reasoningTokens, finishReason, upstreamId,
                    null, null);
        }
    }

    /** 服务商返回了错误：给用户的那句话照旧，请求体与报错正文留给识别明细（ADR 0053）。 */
    static final class UpstreamFailure extends BusinessException {
        private final String requestJson;
        private final String body;

        UpstreamFailure(String message, String requestJson, String body) {
            super(ResultCode.BUSINESS_ERROR, message);
            this.requestJson = requestJson;
            this.body = body;
        }
    }

    /** 一次识别调用里要落进流水的东西，边走边填（ADR 0053）。 */
    private static final class Trace {
        String kind;
        DashScopeResponse resp;
        String rawOutput;
        String requestJson;
        String responseJson;
        String resultName;
        String errorMessage;
        Integer round;
        String note;
        Integer imageBytes;
        String imageMime;
        boolean success;
    }

    /**
     * 识别一张照片 → 草稿（不落库）。无论成败都记一条用量流水。
     */
    public FoodDraftVO recognize(Long userId, MultipartFile file) {
        return recognize(userId, file, null);
    }

    /** 同上，带拍照前的提示词（ADR 0060）；标签识别只有一轮。 */
    public FoodDraftVO recognize(Long userId, MultipartFile file, String hint) {
        String h = cleanNote(hint);
        return run(userId, file, "label", withHint(PROMPT, h), List.of(), 1, h,
                "识别失败，请重试或手动录入", (content, trace) -> {
            LabelDraftParser.Draft draft = LabelDraftParser.parse(content);
            // 名字或 4+1 某项没认出时照常出草稿（用户回确认页补）——校验只拦「有值但不合法」，
            // 空值放过；保存时前端与 POST /api/foods 还有双重非空闸。
            validate(draft.dto());

            // 撞名预检：只看自有（与导入/新建同口径——允许与预置同名）
            Food dup = findDuplicateOwn(userId, draft.dto().getName());

            FoodDraftVO vo = new FoodDraftVO();
            vo.setDraft(draft.dto());
            vo.setUncertain(new ArrayList<>(draft.uncertain()));
            vo.setMissing(new ArrayList<>(draft.missing()));
            if (dup != null) {
                vo.setDuplicateFoodId(dup.getId());
                vo.setDuplicateFoodName(dup.getName());
            }
            trace.resultName = draft.dto().getName();
            return vo;
        });
    }

    /**
     * 餐次 AI 识别（ADR 0052）：饭菜照片估算 / 营养成分表换算 → 临时食物草稿（不落库）。
     * 与入库识别共用模型、配置与用量流水；无论成败都记一条。
     */
    public MealDraftVO recognizeMeal(Long userId, MultipartFile file) {
        return recognizeMeal(userId, file, null, List.of(), null);
    }

    /**
     * 多轮版（ADR 0060）：第 1 轮可带拍照前的提示词；之后每一轮，前端把前面的对话（模型原样输出与主人的回复交替）
     * 和这一轮的回复连同照片一起发回来，服务端不存照片也不存对话。每一轮单独记一条用量。
     */
    public MealDraftVO recognizeMeal(Long userId, MultipartFile file, String hint, List<RecognitionTurn> history,
                                     String reply) {
        String h = cleanNote(hint);
        List<RecognitionTurn> turns = conversation(history, reply);
        int round = 1 + (int) turns.stream().filter(t -> "assistant".equals(t.role())).count();
        String note = round == 1 ? h : cleanNote(reply);
        return run(userId, file, "meal", withHint(MEAL_PROMPT, h), turns, round, note,
                "识别失败，请重试或手动记录", (content, trace) -> {
            MealDraftVO vo = toMealDraft(content);
            vo.setOutput(content);
            vo.setRound(round);
            trace.resultName = vo.getName();
            return vo;
        });
    }

    /** 提示词接在 prompt 后面；没给就是原 prompt。 */
    static String withHint(String prompt, String hint) {
        return hint == null ? prompt : prompt + HINT_PREFIX + hint;
    }

    /** 去掉首尾空白，空串当没给；超长截断（和流水的 note 列一致）。 */
    private static String cleanNote(String s) {
        if (s == null || s.isBlank()) return null;
        String t = s.strip();
        return t.length() <= NOTE_MAX ? t : t.substring(0, NOTE_MAX);
    }

    /**
     * 前面的对话 ＋ 这一轮的回复，检查形状：模型输出与主人回复交替、由模型输出开头、以主人回复结尾。
     * 没有对话也没有回复就是第 1 轮（空列表）。
     */
    static List<RecognitionTurn> conversation(List<RecognitionTurn> history, String reply) {
        List<RecognitionTurn> turns = new ArrayList<>(history == null ? List.of() : history);
        String r = cleanNote(reply);
        if (turns.isEmpty() && r == null) {
            return List.of();
        }
        if (r == null) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "回复不能为空");
        }
        turns.add(new RecognitionTurn("user", r));
        if (turns.size() > TURNS_MAX) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "对话太长了，请关掉重新识别");
        }
        for (int i = 0; i < turns.size(); i++) {
            RecognitionTurn t = turns.get(i);
            String want = i % 2 == 0 ? "assistant" : "user";
            if (t == null || !want.equals(t.role()) || t.content() == null || t.content().isBlank()
                    || t.content().length() > TURN_CONTENT_MAX) {
                throw new BusinessException(ResultCode.BAD_REQUEST, "对话记录不完整，请关掉重新识别");
            }
        }
        return turns;
    }

    /** 把模型输出变成草稿；可以顺手往 trace 里填识别出的名称。 */
    @FunctionalInterface
    private interface DraftMaker<T> {
        T make(String content, Trace trace);
    }

    /**
     * 两个识别入口共用的骨架：没 Key 先降级（不记账）→ 调模型 → 解析 → 无论成败都记一条流水。
     * 业务性失败（没标签、脏数据、服务不可用）原样抛给前端，其余异常换成一句通用提示。
     */
    private <T> T run(Long userId, MultipartFile file, String kind, String prompt, List<RecognitionTurn> turns,
                      int round, String note, String genericError, DraftMaker<T> maker) {
        if (!StringUtils.hasText(props.getApiKey())) {
            // 没配 Key：明确降级（不记账——根本没花 token）
            throw new BusinessException(ResultCode.BUSINESS_ERROR,
                    "识别服务未配置（缺少 API Key），请" + ("meal".equals(kind) ? "手动记录" : "手动录入"));
        }
        long t0 = System.currentTimeMillis();
        Trace trace = new Trace();
        trace.kind = kind;
        trace.round = round;
        trace.note = note;
        trace.imageBytes = file.getSize() > 0 ? (int) Math.min(file.getSize(), Integer.MAX_VALUE) : null;
        trace.imageMime = file.getContentType();
        try {
            DashScopeResponse resp = !turns.isEmpty() ? callVision(file, prompt, turns)
                    : "label".equals(kind) && PROMPT.equals(prompt) ? callVision(file) : callVision(file, prompt);
            trace.resp = resp;
            trace.rawOutput = resp.content();
            trace.requestJson = resp.requestJson();
            trace.responseJson = resp.responseJson();
            T vo = maker.make(resp.content(), trace);
            trace.success = true;
            return vo;
        } catch (UpstreamFailure e) {
            com.example.fitapp.diagnostics.Trace.upstream();
            trace.errorMessage = e.getMessage();
            trace.requestJson = e.requestJson;
            trace.responseJson = e.body;
            throw e;
        } catch (BusinessException e) {
            trace.errorMessage = e.getMessage();
            throw e;
        } catch (Exception e) {
            if (e instanceof org.springframework.web.client.RestClientException) com.example.fitapp.diagnostics.Trace.upstream();
            log.warn("RECOGNITION_FAILED");
            trace.errorMessage = genericError + "（" + e.getClass().getSimpleName() + "）";
            throw new BusinessException(ResultCode.BUSINESS_ERROR, genericError);
        } finally {
            logUsage(userId, trace, (int) (System.currentTimeMillis() - t0));
        }
    }

    /**
     * 模型输出 → 临时食物草稿。换算复用 {@link LabelDraftParser}（kJ→kcal、每份→每100 同一口径）：
     * 饭菜照片的「整份数值 ＋ 整份重量」正好就是「每份数值 ＋ serving_grams」。
     */
    MealDraftVO toMealDraft(String content) {
        JsonNode root = LabelDraftParser.readTree(content);
        boolean photo = !"label".equals(root.path("kind").asText(""));
        JsonNode serving = root.path("serving_grams");
        boolean hasServing = serving.isNumber() && serving.decimalValue().signum() > 0;

        List<String> extraUncertain = new ArrayList<>();
        String normalized = content;
        if (photo && !hasServing && root.isObject() && !root.path("error").isTextual()) {
            // 照片的数是「整份」的，没有整份重量就没法换算：按 100 当这一份，标「待核对」让用户改
            ((ObjectNode) root).put("serving_grams", FALLBACK_PORTION);
            normalized = root.toString();
            extraUncertain.add("grams");
        }

        LabelDraftParser.Draft draft = LabelDraftParser.parse(normalized,
                "照片里没认出食物或营养成分表，请手动记录",
                "照片里没能估算出营养，请手动记录");
        validate(draft.dto());

        FoodSaveDTO d = draft.dto();
        MealDraftVO vo = new MealDraftVO();
        vo.setKind(photo ? "photo" : "label");
        vo.setName(d.getName() == null ? "" : d.getName());
        vo.setUnit(d.getUnit());
        if (photo) {
            vo.setGrams(hasServing ? serving.decimalValue() : FALLBACK_PORTION);
            vo.setGramsGuessed(!hasServing);
        } else if (hasServing) {
            vo.setGrams(serving.decimalValue());
        }
        vo.setKcal(d.getKcal());
        vo.setProtein(d.getProtein());
        vo.setFat(d.getFat());
        vo.setCarb(d.getCarb());
        vo.setSodium(d.getSodium());

        List<String> uncertain = new ArrayList<>();
        for (String k : draft.uncertain()) {
            if (MEAL_FIELDS.contains(k)) uncertain.add(k);
        }
        // 解析器只认营养行的 key：整份重量（serving_grams）与能量（kcal / kj）在这里补认，对外叫 grams / kcal
        JsonNode rawUncertain = root.path("uncertain");
        if (rawUncertain.isArray()) {
            rawUncertain.forEach(n -> {
                String k = switch (n.asText("")) {
                    case "serving_grams" -> "grams";
                    case "kcal", "kj" -> "kcal";
                    default -> null;
                };
                if (k != null && !uncertain.contains(k)) uncertain.add(k);
            });
        }
        for (String k : extraUncertain) {
            if (!uncertain.contains(k)) uncertain.add(k);
        }
        vo.setUncertain(uncertain);
        vo.setMissing(new ArrayList<>(draft.missing()));
        // AI 拿不准、想问主人的地方（ADR 0060）：最多 5 条，每条最多 100 字
        JsonNode qs = root.path("questions");
        if (qs.isArray()) {
            for (JsonNode q : qs) {
                String text = q.asText("").strip();
                if (!text.isEmpty() && vo.getQuestions().size() < 5) {
                    vo.getQuestions().add(text.length() <= 100 ? text : text.substring(0, 100));
                }
            }
        }
        return vo;
    }

    /** 临时条目只认这几项（名字、份量、4+1）。 */
    private static final Set<String> MEAL_FIELDS =
            Set.of("name", "grams", "kcal", "protein", "fat", "carb", "sodium");

    /** 用量汇总：「我的」页外卡两值——累计 token（入＋出）＋ 请求次数（含失败）。 */
    public RecognitionUsageVO usage(Long userId) {
        List<Map<String, Object>> rows = recognitionMapper.selectMaps(Wrappers.<FoodRecognition>query()
                .select("COALESCE(SUM(tokens_in + tokens_out), 0) AS total_tokens", "COUNT(*) AS total_requests")
                .eq("user_id", userId));
        Map<String, Object> row = rows.isEmpty() ? Map.of() : rows.get(0);
        RecognitionUsageVO vo = new RecognitionUsageVO();
        vo.setTotalTokens(longOf(row.get("total_tokens")));
        vo.setTotalRequests(longOf(row.get("total_requests")));
        return vo;
    }

    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");

    /**
     * 用量统计（「用量统计」页，ADR 0054 后续注记）：范围内的合计、平均、按模型／入口拆分与逐日序列。
     * 峰谷逐条判断，金额只能取出来逐条算再累加；只查轻量列，自用数据量小，不缓存、不建汇总表。
     */
    public RecognitionStatsVO stats(Long userId, String range) {
        RecognitionStats.Range r = RecognitionStats.Range.of(range);
        LocalDate today = LocalDate.now(BEIJING);
        LocalDate start = r.start(today);
        List<FoodRecognition> rows = recognitionMapper.selectList(Wrappers.<FoodRecognition>lambdaQuery()
                .select(FoodRecognition::getId, FoodRecognition::getKind, FoodRecognition::getModel,
                        FoodRecognition::getTokensIn, FoodRecognition::getTokensOut,
                        FoodRecognition::getCachedTokens, FoodRecognition::getReasoningTokens,
                        FoodRecognition::getDurationMs, FoodRecognition::getSuccess, FoodRecognition::getCreatedAt)
                .eq(FoodRecognition::getUserId, userId)
                // 调用时刻 ≤ 记录时刻，按记录时刻粗筛不会漏；精确的边界在 RecognitionStats 里按调用时刻判
                .ge(start != null, FoodRecognition::getCreatedAt, start == null ? null : start.atStartOfDay())
                .orderByAsc(FoodRecognition::getId));
        return RecognitionStats.compute(rows, r, today);
    }

    /** 用量明细分页（新的在前）。 */
    public List<FoodRecognition> logs(Long userId, Integer limit, Integer offset) {
        int size = Math.min(Math.max(limit == null ? LOG_DEFAULT_SIZE : limit, 1), LOG_MAX_SIZE);
        int start = Math.max(offset == null ? 0 : offset, 0);
        return recognitionMapper.selectList(Wrappers.<FoodRecognition>lambdaQuery()
                // 原始输出可能有十几 KB，列表用不上，不查
                .select(FoodRecognition.class, f -> !HEAVY_COLUMNS.contains(f.getColumn()))
                .eq(FoodRecognition::getUserId, userId)
                .orderByDesc(FoodRecognition::getId)
                .last("LIMIT " + start + ", " + size));
    }

    /** 列表用不上、又可能很大的列（详情才查）。 */
    private static final Set<String> HEAVY_COLUMNS = Set.of("raw_output", "request_json", "response_json");

    /** 一条流水的全部信息（识别明细的详情页，ADR 0053）；不是自己的当不存在。 */
    public RecognitionLogDetailVO logDetail(Long userId, Long id) {
        FoodRecognition row = recognitionMapper.selectById(id);
        if (row == null || !userId.equals(row.getUserId())) {
            throw new BusinessException(ResultCode.NOT_FOUND, "这条识别记录不存在");
        }
        RecognitionLogDetailVO vo = new RecognitionLogDetailVO();
        vo.setLog(row);
        // 计费时刻取请求发出的时刻：记录是调用结束后写的，往回减掉耗时
        LocalDateTime callTime = RecognitionStats.callTime(row);
        if (callTime != null) {
            vo.setPrice(DeepSeekPricing.estimate(row.getModel(), callTime,
                    nz(row.getTokensIn()), nz(row.getCachedTokens()), nz(row.getTokensOut())));
        }
        return vo;
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }

    // ── 内部 ──

    /**
     * 调 DashScope（OpenAI 兼容模式）。包成 package-private 是为单测可 spy 掉——
     * 真实 HTTP 不在单元测试里跑（Key 也没有，见 ADR 0018 阻塞项）。
     */
    DashScopeResponse callVision(MultipartFile file) {
        return callVision(file, PROMPT);
    }

    /** 同上，prompt 由调用方给（餐次识别用 {@link #MEAL_PROMPT}）。 */
    DashScopeResponse callVision(MultipartFile file, String prompt) {
        return callVision(file, prompt, List.of());
    }

    /** 同上，带前面几轮的对话（ADR 0060）：照片和 prompt 永远是第一段，之后模型输出与主人回复交替。 */
    DashScopeResponse callVision(MultipartFile file, String prompt, List<RecognitionTurn> turns) {
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "照片读取失败");
        }
        if (bytes.length == 0) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "照片是空的");
        }
        if (bytes.length > MAX_IMAGE_BYTES) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "照片超过 5MB，请换一张更小的");
        }
        String mime = file.getContentType() == null ? "image/jpeg" : file.getContentType();
        String dataUri = "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes);
        // 留给识别明细的请求体：与实发完全一样，只把图片的 base64 换成占位（几 MB 的图不进库）
        String requestJson = toJson(buildRequestBody(
                "data:" + mime + ";base64,<图片已省略：" + bytes.length + " 字节>", prompt, turns));

        JsonNode resp;
        try {
            resp = restClient.post()
                    .uri("/chat/completions")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + props.getApiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(buildRequestBody(dataUri, prompt, turns))
                    .retrieve()
                    .body(JsonNode.class);
        } catch (RestClientResponseException e) {
            log.warn("UPSTREAM_FAILED");
            throw new UpstreamFailure("识别服务暂时不可用，请稍后重试或手动录入", requestJson,
                    "HTTP " + e.getStatusCode().value() + "\n" + e.getResponseBodyAsString());
        }
        if (resp == null) {
            throw new UpstreamFailure("识别服务返回为空", requestJson, null);
        }
        JsonNode usage = resp.path("usage");
        String content = resp.path("choices").path(0).path("message").path("content").asText(null);
        if (content == null || content.isBlank()) {
            // 没有正文：把整个响应留给识别明细，方便看服务商到底回了什么
            throw new UpstreamFailure("识别服务没有返回内容，请重试或手动录入", requestJson, resp.toString());
        }
        JsonNode reasoning = usage.path("completion_tokens_details").path("reasoning_tokens");
        return new DashScopeResponse(content,
                usage.path("prompt_tokens").asInt(0),
                usage.path("completion_tokens").asInt(0),
                usage.path("prompt_tokens_details").path("cached_tokens").asInt(0),
                reasoning.isNumber() ? reasoning.asInt() : null,
                textOrNull(resp.path("choices").path(0).path("finish_reason")),
                textOrNull(resp.path("id")),
                requestJson,
                resp.toString());
    }

    private String toJson(Object o) {
        try {
            return objectMapper.writeValueAsString(o);
        } catch (Exception e) {
            return null; // 只是留档用，序列化不了就不留，不影响识别本身
        }
    }

    /**
     * 组装请求体。拆成 package-private 方法是为单测——「请求长相」（尤其 thinking 开关）
     * 不该靠真调用验证（Key 也没有，见 ADR 0018 阻塞项）。
     *
     * <p>thinking 参数按 {@code fitapp.recognition.thinking-mode} 三态处理：
     * disabled/enabled 显式传（智谱认；换不认此参数的服务商时配 auto 即可不传），
     * auto 或空值按 disabled 保守处理——本项目场景要的就是「别深思」。</p>
     */
    Map<String, Object> buildRequestBody(String dataUri) {
        return buildRequestBody(dataUri, PROMPT);
    }

    Map<String, Object> buildRequestBody(String dataUri, String prompt) {
        return buildRequestBody(dataUri, prompt, List.of());
    }

    Map<String, Object> buildRequestBody(String dataUri, String prompt, List<RecognitionTurn> turns) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", props.getModel());
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.<String, Object>of("role", "user",
                "content", List.of(
                        Map.<String, Object>of("type", "image_url", "image_url", Map.of("url", dataUri)),
                        Map.<String, Object>of("type", "text", "text", prompt))));
        for (RecognitionTurn t : turns) {
            messages.add(Map.<String, Object>of("role", t.role(),
                    "content", "user".equals(t.role()) ? "主人的回复：" + t.content() + FOLLOW_UP : t.content()));
        }
        body.put("messages", messages);
        String mode = StringUtils.hasText(props.getThinkingMode())
                ? props.getThinkingMode().trim() : "disabled";
        if ("enabled".equals(mode) || "disabled".equals(mode)) {
            body.put("thinking", Map.of("type", mode));
        }
        // 思考等级：配了才传（DeepSeek 认 none/low/high/max；智谱、通义不认，所以默认不传）
        if (StringUtils.hasText(props.getReasoningEffort())) {
            body.put("reasoning_effort", props.getReasoningEffort().trim());
        }
        return body;
    }

    /** 复用 DTO 上的 Bean Validation（与 JSON 导入同一道闸）。 */
    /**
     * 草稿校验：只拦「有值但不合法」（超长、越界之类）。空值（名字空、4+1 缺项）放过——
     * 那是确认页让用户补的，补不上保存接口的 @NotNull / @NotBlank 会拦。
     */
    private void validate(FoodSaveDTO dto) {
        Set<ConstraintViolation<FoodSaveDTO>> violations =
                validator.validate(dto, Default.class, FoodSaveDTO.OwnFood.class);
        violations.stream()
                .filter(v -> !isEmptyValue(v.getInvalidValue()))
                .findFirst()
                .ifPresent(v -> {
                    throw new BusinessException(ResultCode.BUSINESS_ERROR, "识别结果不完整：" + v.getMessage());
                });
    }

    private static boolean isEmptyValue(Object v) {
        return v == null || (v instanceof CharSequence s && s.toString().isBlank());
    }

    private Food findDuplicateOwn(Long userId, String name) {
        List<Food> hits = foodMapper.selectList(Wrappers.<Food>lambdaQuery()
                .eq(Food::getUserId, userId)
                .eq(Food::getName, name)
                .last("LIMIT 1"));
        return hits.isEmpty() ? null : hits.get(0);
    }

    /** 原始输出最多留这么多字（TEXT 列放得下；一次识别的正文通常几百字）。 */
    private static final int RAW_OUTPUT_MAX = 16000;

    /** 请求体上限：TEXT 是 64KB 字节，prompt 带中文按 3 字节算，留足余量。 */
    private static final int REQUEST_JSON_MAX = 20000;

    /** 响应上限（MEDIUMTEXT）：开着思考时响应里会带整段思考过程，给到 20 万字。 */
    private static final int RESPONSE_JSON_MAX = 200000;

    private void logUsage(Long userId, Trace t, int durationMs) {
        DashScopeResponse r = t.resp;
        FoodRecognition row = new FoodRecognition();
        row.setUserId(userId);
        row.setKind(t.kind);
        row.setRound(t.round);
        row.setNote(clip(t.note, NOTE_MAX));
        row.setModel(props.getModel());
        row.setEndpoint(props.getEndpoint());
        row.setThinkingMode(StringUtils.hasText(props.getThinkingMode()) ? props.getThinkingMode().trim() : "disabled");
        row.setReasoningEffort(StringUtils.hasText(props.getReasoningEffort()) ? props.getReasoningEffort().trim() : null);
        row.setTokensIn(r == null ? 0 : r.promptTokens());
        row.setTokensOut(r == null ? 0 : r.completionTokens());
        row.setCachedTokens(r == null ? 0 : r.cachedTokens());
        row.setReasoningTokens(r == null ? null : r.reasoningTokens());
        row.setDurationMs(durationMs);
        row.setImageBytes(t.imageBytes);
        row.setImageMime(clip(t.imageMime, 32));
        row.setFinishReason(r == null ? null : clip(r.finishReason(), 32));
        row.setUpstreamId(r == null ? null : clip(r.upstreamId(), 128));
        row.setSuccess(t.success);
        row.setResultName(t.success ? clip(t.resultName, 64) : null);
        row.setErrorMessage(clip(t.errorMessage, 500));
        row.setRawOutput(clip(t.rawOutput, RAW_OUTPUT_MAX));
        row.setRequestJson(clip(t.requestJson, REQUEST_JSON_MAX));
        row.setResponseJson(clip(t.responseJson, RESPONSE_JSON_MAX));
        recognitionMapper.insert(row);
    }

    private static String clip(String s, int max) {
        if (s == null || s.isEmpty()) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static String textOrNull(JsonNode n) {
        return n.isTextual() && !n.asText().isBlank() ? n.asText() : null;
    }

    private static long longOf(Object v) {
        return v instanceof Number n ? n.longValue() : 0L;
    }
}
