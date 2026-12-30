package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val RecognizedFood = "recognize:"

// 同一账号的编辑页共享写入进度。每份详情保留发起读取时的版本，
// 退场页读到新数据，不代表当前表单也已经用上了它。
internal class FoodUpdates(
    private val get: suspend (String) -> Any?,
    private val put: suspend (String, Obj) -> Any?
) {
    enum class Phase { Saving, Reading, Unconfirmed }
    class Detail(val food: Obj, val version: Long = 0) {
        val id = food.optLong("id")
    }
    private class Write(val version: Long, val phase: Phase)
    private val writes = mutableStateMapOf<Long, Write>()

    fun phase(detail: Detail): Phase? {
        val latest = writes[detail.id] ?: return null
        return latest.phase.takeIf { it == Phase.Saving || detail.version != latest.version }
    }

    suspend fun save(detail: Detail, body: Obj): Obj {
        check(phase(detail) == null) { "请先核对上次保存的结果" }
        val id = detail.id
        val previous = writes[id]
        writes[id] = Write(detail.version, Phase.Saving)
        try {
            val result = put("/foods/$id", body) as Obj
            writes[id] = Write(detail.version + 1, Phase.Reading)
            return result
        } catch (e: Exception) {
            when {
                e is ApiError && e.code == -1 -> writes[id] = Write(detail.version + 1, Phase.Unconfirmed)
                previous != null -> writes[id] = previous
                else -> writes.remove(id)
            }
            throw e
        }
    }

    suspend fun read(id: Long): Detail {
        val started = writes[id]
        try {
            val food = get("/foods/$id") as Obj
            currentCoroutineContext().ensureActive()
            check(food.optLong("id") == id) { "食物编号不匹配，请重新读取" }
            return Detail(food, started?.version ?: 0)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (started?.phase == Phase.Reading && writes[id] === started) {
                writes[id] = Write(started.version, Phase.Unconfirmed)
            }
            throw e
        }
    }
}

internal fun FitApp.openRecognizedFood(owner: Destination, result: Obj) {
    // 从列表离开到旧页面真正释放之间还有过渡帧，迟到的结果不能盖住新页面。
    if (owner.route != "foods" || stack.lastOrNull() != owner) return
    val draft = result.optJSONObject("draft")
    if (draft == null || draft.length() == 0) {
        toast("未收到营养成分表草稿，请重新选图")
        return
    }
    // 只随当前编辑页在内存中传递草稿和核对信息，不传图片地址、提示词或原始输出。
    val data = json(
        "draft" to draft, "missing" to result.arr("missing"), "uncertain" to result.arr("uncertain"),
        "duplicateFoodId" to result.optLong("duplicateFoodId"), "duplicateFoodName" to result.str("duplicateFoodName")
    )
    go("food-edit", arg = RecognizedFood + data)
}

@Composable
internal fun rememberFoodEditorClose(app: FitApp): () -> Unit {
    // 页面退场时仍可能收到响应。即使重新编辑同一食物，也只能关闭提交时的页面实例。
    val owner = remember(app) { app.stack.lastOrNull() }
    var active by remember(app) { mutableStateOf(true) }
    DisposableEffect(app) { onDispose { active = false } }
    return {
        if (active && owner?.route == "food-edit" && app.stack.lastOrNull() === owner) app.back()
    }
}

@Composable
internal fun FoodEditor(app: FitApp, id: Long, arg: String, updates: FoodUpdates = app.foodUpdates) {
    val closeIfCurrent = rememberFoodEditorClose(app)
    val copy = arg == "copy"
    val initialDraft = remember(id, arg) {
        if (id <= 0 && arg.startsWith(RecognizedFood)) Obj(arg.removePrefix(RecognizedFood)) else null
    }
    var hasDraft by rememberSaveable(id, arg) { mutableStateOf(initialDraft != null) }
    val title = foodEditorTitle(id, if (initialDraft != null) "recognize" else arg, hasDraft)
    Page(app, title) {
        if (id <= 0) FoodForm(app, FoodUpdates.Detail(Obj()), false, closeIfCurrent, updates, recognizeFirst = arg == "recognize",
            initialDraft = initialDraft, onDraftLoaded = { hasDraft = true })
        else NutritionLoad(app, id, request = {
            if (copy) FoodUpdates.Detail(app.get("/foods/$id") as Obj)
            else updates.read(id)
        }) { detail ->
            if (detail.food.optBoolean("preset") && !copy) Label("预置食物只能复制后修改")
            else FoodForm(app, detail, copy, closeIfCurrent, updates)
        }
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun FoodEditorField(
    value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier,
    numeric: Boolean = false, style: EditorFieldStyle = EditorFieldStyle.Standard
) {
    val requester = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    var bounds by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val tracked = modifier
        .bringIntoViewRequester(requester)
        .onGloballyPositioned { bounds = it }
        .onFocusChanged { focused = it.isFocused }
    if (style == EditorFieldStyle.Standard) Field(value, onChange, hint, tracked, numeric = numeric)
    else StyledEditorField(value, onChange, hint, tracked, style)

    // 默认避让只保证光标可见。等键盘和表单重新布局后，按需露出含内边距的整个输入框。
    if (focused) {
        val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
        var previousBottom by remember { mutableIntStateOf(0) }
        LaunchedEffect(value, imeBottom) {
            val closing = imeBottom < previousBottom
            previousBottom = imeBottom
            if (closing) return@LaunchedEffect
            withFrameNanos { }
            val field = bounds ?: return@LaunchedEffect
            if (focused && field.isAttached && field.boundsInRoot().height + 1f < field.size.height) {
                requester.bringIntoView()
            }
        }
    }
}

@Composable
private fun ServingChoice(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier.heightIn(min = 34.dp)
            .clip(CircleShape)
            .then(if (selected) Modifier.background(Tint) else Modifier.border(1.dp, LineColor, CircleShape))
            .fitSelectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        Label(text, size = 14, color = if (selected) Ink else Muted, bold = selected)
    }
}

@Composable
internal fun ServingChoices(value: String, change: (String) -> Unit) {
    var custom by rememberSaveable { mutableStateOf(false) }
    val editing = custom || (value.isNotBlank() && value !in foodUnits)
    val columns = if (compactForm()) 4 else 5
    Column(Modifier.widthIn(max = 289.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        foodUnits.chunked(columns).forEach { choices ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                choices.forEach { item ->
                    val selected = !editing && value == item
                    ServingChoice(item, selected, Modifier.weight(1f)) {
                        custom = false
                        change(if (selected) "" else item)
                    }
                }
                repeat(columns - choices.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        // 单字单位保持等宽，较长的标签按实际字宽排版，不占用单字网格。
        ServingChoice("自定义", editing) {
            if (!editing) change("")
            custom = true
        }
    }
    if (editing) FoodEditorField(value, { change(it.take(4)) }, "自己填单位，如：只", Modifier.fillMaxWidth())
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FoodForm(
    app: FitApp,
    detail: FoodUpdates.Detail,
    copy: Boolean,
    closeIfCurrent: () -> Unit,
    updates: FoodUpdates,
    recognizeFirst: Boolean = false,
    initialDraft: Obj? = null,
    onDraftLoaded: () -> Unit = {}
) {
    val existing = detail.food
    val existingId = detail.id
    val creating = existingId == 0L || copy
    val phase = if (creating) null else updates.phase(detail)
    // 新增和复制保存整份初值。编辑已有食物只记主动修改的字段，空串也表示一次修改。
    var raw by rememberSaveable {
        mutableStateOf(if (creating) Obj((initialDraft?.obj("draft") ?: existing).foodFields()).toString() else "{}")
    }
    val fields = remember(existing, raw) {
        val edits = Obj(raw).foodFieldsFromStrings()
        if (creating) edits else existing.foodFields() + edits
    }
    var checkedFields by rememberSaveable { mutableStateOf(listOf<String>()) }
    fun edit(key: String, value: String) {
        raw = Obj(raw).put(key, value).toString()
        if (value.isBlank()) checkedFields = checkedFields - key
        else if (key !in checkedFields) checkedFields = checkedFields + key
    }
    var image by rememberSaveable { mutableStateOf<String?>(null) }
    var removeImage by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var review by rememberSaveable { mutableStateOf("") }
    var draftRaw by rememberSaveable { mutableStateOf(initialDraft?.toString().orEmpty()) }
    var kj by rememberSaveable { mutableStateOf(false) }
    var kjInput by rememberSaveable { mutableStateOf<String?>(null) }
    val draft = remember(draftRaw) { if (draftRaw.isBlank()) Obj() else Obj(draftRaw) }
    val uncertain = remember(draft) { draft.arr("uncertain").texts() }
    val uncertainSet = remember(uncertain, checkedFields) { uncertain.toSet() - checkedFields.toSet() }
    val missing = remember(draft) { draft.arr("missing").texts() }
    val summary = remember(draft, fields, checkedFields) { recognitionSummary(draft, fields, checkedFields.toSet()) }
    val dupId = draft.optLong("duplicateFoodId")
    val dupName = draft.str("duplicateFoodName")
    // FoodRecognitionService.findDuplicateOwn 只报告用户自建条目，允许与预置项同名。
    // 不为猜测预置重名再做全库检索。实际编辑仍按读取到的食物所有权校验。
    val dupAction = duplicateFoodAction(dupId, dupName, fields["name"].orEmpty(), preset = false)
    val serving = fields["portionGrams"]?.positiveFoodValue()
    val portionLabel = fields["portionLabel"].orEmpty().ifBlank { "份" }
    val unit = fields["unit"] ?: "g"
    val cover = existing.str("imageKey")
    val chooseCover = rememberPickImage(app, crop = true) { uris ->
        image = uris.firstOrNull()?.toString() ?: return@rememberPickImage
        removeImage = false
    }
    val aiGroup = remember { "food-label-${java.util.UUID.randomUUID()}" }
    val pending = app.queued(aiGroup)
    var suggest by remember { mutableStateOf<Obj?>(null) }
    var discard by remember { mutableStateOf(false) }
    val hasChanges = fields != existing.foodFields() || image != null || removeImage
    DisposableEffect(aiGroup) { onDispose { app.cancelUploads(aiGroup) } }
    LaunchedEffect(draftRaw) { if (draftRaw.isNotEmpty()) onDraftLoaded() }
    fun updateFromDraft(source: Obj) {
        val fresh = source.obj("draft").foodFields()
        raw = Obj(fields + fresh.filterValues { it.isNotBlank() }).toString()
        draftRaw = source.toString()
        checkedFields = emptyList()
        kj = false
        kjInput = null
        suggest = null
        onDraftLoaded()
    }
    fun cancelRecognition() {
        if (leaving) return
        leaving = true
        app.cancelUploads(aiGroup)
        closeIfCurrent()
    }
    if (discard) Confirm("放弃本次填写？", "返回食物库后，未保存的内容会丢失。",
        { discard = false }, "放弃", true) {
        discard = false
        cancelRecognition()
    }
    @Composable fun recognitionSummaryCard() {
        if (draftRaw.isEmpty()) return
        Glass {
            Label("已填入识别草稿，请核对换算、份量和标记项。", color = Ink, size = 13, bold = true)
            if (summary.missingLabels.isNotEmpty()) {
                Label("待补充 · " + summary.missingLabels.joinToString("、"), color = Danger, size = 13)
            }
            if (summary.uncertainLabels.isNotEmpty()) {
                Label("待核对 · " + summary.uncertainLabels.joinToString("、"), color = Accent, size = 13)
            }
            dupAction?.let { dup ->
                FoodRule()
                Label(dup.message, color = Danger, size = 13)
                Line {
                    Chip("查看已有食物") { app.go("food-detail", dup.id) }
                    if (dup.preset != null) {
                        Chip(dup.primaryLabel) { app.go(dup.primaryRoute, dup.id, dup.primaryArg) }
                    }
                }
            }
        }
    }
    @Composable fun recognition() {
        if (creating) Glass {
            Label("拍营养成分表，自动填写", bold = true)
            if (!saving) RecognitionPicker(app, aiGroup, false, onPickCancelled = { hasHint ->
                if (recognizeFirst && !hasChanges && !hasHint && draftRaw.isEmpty() &&
                    suggest == null && !app.queued(aiGroup)) cancelRecognition()
            }) { _, _, response ->
                if (!hasChanges && !copy && draftRaw.isEmpty()) updateFromDraft(response) else suggest = response
            }
            if (recognizeFirst && draftRaw.isEmpty() && !saving) {
                Chip("取消并返回食物库") { if (hasChanges) discard = true else cancelRecognition() }
            }
            suggest?.let { proposed ->
                Confirm("使用识别结果", "识别到的数值将替换已填写的同名字段，请核对后再保存。",
                    { suggest = null }) { updateFromDraft(proposed) }
            }
        }
    }
    recognitionSummaryCard()
    if (recognizeFirst) recognition()
    Glass {
        Line {
            Label("食物名称", Modifier.weight(1f), color = Muted, size = 14)
            if ("name" in uncertainSet) Label("待核对", color = Accent, size = 12)
        }
        FoodEditorField(fields["name"].orEmpty(), { edit("name", it.take(64)) }, "如：鸡胸肉（生）",
            Modifier.fillMaxWidth(), style = EditorFieldStyle.Name)
        Label("别名（选填）", color = Muted, size = 14)
        FoodEditorField(fields["aliases"].orEmpty(), { edit("aliases", it) }, "别名，逗号分隔 · 最多 10 个",
            Modifier.fillMaxWidth(), style = EditorFieldStyle.Alias)
        val bases = listOf("g", "ml")
        FoodEditorOptions("数值基准", bases.map { "每 100$it" }, bases.indexOf(unit)) { edit("unit", bases[it]) }
        val states = listOf("", "raw", "cooked")
        FoodEditorOptions("生熟", listOf("未标", "生重", "熟重"), states.indexOf(fields["cookState"].orEmpty())) {
            edit("cookState", states[it])
        }
        Label("营养一律按每 100$unit 填，包装只印了每份的，先换算成每 100 再填。", size = 13, color = Muted)
    }
    Glass {
        Label("常用份（可选）", bold = true)
        Label("按什么算一份", size = 14, color = Muted)
        ServingChoices(fields["portionLabel"].orEmpty()) { edit("portionLabel", it) }
        FoodRule()
        Line {
            Label("一${portionLabel}多少（$unit）", Modifier.weight(1f), size = 14, color = Muted)
            FoodEditorField(fields["portionGrams"].orEmpty(), { edit("portionGrams", it) },
                "如：50", Modifier.weight(1f), numeric = true)
        }
    }
    Glass {
        Label("图片（选填）", bold = true)
        if (image == null && (removeImage || cover.isBlank())) EmptyFoodCover(chooseCover)
        else Line {
            val preview = Modifier.size(64.dp).clip(RoundedCornerShape(14.dp))
            if (image != null) coil.compose.AsyncImage(Uri.parse(image), "封面", preview,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            else Photo(app, "/foods/$existingId/image?kind=thumb&v=${Uri.encode(cover)}", preview)
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip("选封面") { chooseCover() }
                Chip("移除") {
                    image = null
                    removeImage = true
                }
            }
        }
    }
    if (!recognizeFirst) recognition()
    @Composable fun Nutrient(key: String, title: String) {
        val energy = key == "kcal"
        val input = fields[key].orEmpty()
        val annotation = when {
            input.isBlank() && key in missing -> "待补"
            key in uncertainSet -> "待核对"
            else -> ""
        }
        val hintLine = nutrientHintLine(key, input, serving, portionLabel, energy && kj)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (energy) {
                FoodEnergyRow(input, kj, kjInput, annotation, editKcal = { edit(key, it) }) { next, text ->
                    kj = next
                    kjInput = text
                }
            } else Line {
                Label(title, Modifier.weight(1f), size = 14)
                if (annotation.isNotBlank()) Label(annotation, color = Accent, size = 12)
                FoodEditorField(input, { edit(key, it) }, "—", Modifier.width(108.dp), numeric = true)
            }
            if (hintLine.isNotBlank()) {
                androidx.compose.material3.Text(
                    hintLine,
                    Modifier.fillMaxWidth(),
                    color = Muted,
                    fontSize = 12.sp,
                    textAlign = TextAlign.End
                )
            }
        }
    }
    Glass {
        Label("主要营养（每 100$unit，必填）", bold = true)
        FoodRule()
        nutrientLabels.forEach { (key, label) -> Nutrient(key, label) }
    }
    (nutrientGroups + ("升糖指数" to mapOf("gi" to "GI"))).forEach { (group, entries) ->
        val used = entries.keys.count { !fields[it].isNullOrBlank() }
        val hasUncertain = entries.keys.any { it in uncertainSet }
        val isGi = group == "升糖指数"
        var expanded by rememberSaveable(group) {
            mutableStateOf(shouldExpandNutrientGroup(group, entries, fields, uncertainSet))
        }
        LaunchedEffect(draftRaw) {
            if (draftRaw.isNotEmpty() && shouldExpandNutrientGroup(group, entries, fields, uncertainSet)) {
                expanded = true
            }
        }
        val stateText = when {
            isGi && used > 0 -> "已填 ${fields["gi"].orEmpty()}"
            isGi -> "选填 · 未填"
            hasUncertain && !expanded -> "选填 · $used · 待核对"
            else -> "选填 · $used"
        }
        Glass {
            Line(Modifier.fillMaxWidth().fitClick { expanded = !expanded }) {
                Label(group, Modifier.weight(1f), bold = true)
                Label("$stateText  ${if (expanded) "⌃" else "⌄"}", color = if (hasUncertain && !expanded) Accent else Muted)
            }
            if (expanded) entries.forEach { (key, title) -> Nutrient(key, title) }
        }
    }
    fun save(body: Obj) {
        if (saving || !creating && updates.phase(detail) != null) return
        saving = true
        val next = image?.let(Uri::parse)
        val shouldDelete = removeImage && !creating && cover.isNotBlank()
        app.run {
            try {
                val result = if (creating) app.post("/foods", body) else updates.save(detail, body)
                val newId = (result as Obj).getLong("id")
                // The food is committed already. A failed image operation must not resend the create.
                closeIfCurrent()
                if (next != null) app.upload("/foods/$newId/image", next, "食物封面", group = "cover-$newId") {}
                else if (shouldDelete) app.delete("/foods/$newId/image")
                app.toast("食物已保存")
            } finally { saving = false }
        }
    }
    val action = when {
        saving -> "保存中…"
        phase == FoodUpdates.Phase.Saving -> "等待上次保存…"
        phase == FoodUpdates.Phase.Reading -> "等待更新食物信息…"
        phase == FoodUpdates.Phase.Unconfirmed -> "重新读取"
        else -> "保存"
    }
    PageAction(action, !saving && !pending && (phase == null || phase == FoodUpdates.Phase.Unconfirmed)) {
        if (phase == FoodUpdates.Phase.Unconfirmed) {
            app.refresh()
            return@PageAction
        }
        val from = existingId.takeIf { copy && image == null && !removeImage && cover.isNotBlank() }
        val body = runCatching { foodWritePayload(fields, from) }.getOrElse {
            app.toast(it.message ?: "请检查输入")
            return@PageAction
        }
        if (unit == "g" && body.getDouble("kcal") > 900) review = body.toString()
        else save(body)
    }
    if (review.isNotEmpty()) Confirm("确认每百克热量", "每 100g 超过 900 大卡。确定没有误填整份热量吗？",
        { review = "" }) { val body = Obj(review); review = ""; save(body) }
}

private fun Obj.foodFieldsFromStrings() = keys().asSequence().associateWith { str(it) }
