package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius

/** Store the basis of the image analysis. A guessed weight means the model supplied totals. */
internal data class EstimateInput(
    val draft: Obj,
    val serving: Boolean,
    val values: Map<String,String>,
    val edited: Set<String> = emptySet()
) {
    val grams get() = values["grams"]?.positiveFoodValue()
    val guessed get() = draft.optBoolean("gramsGuessed")
    fun edit(key:String, value:String): EstimateInput {
        val next=copy(values=values+(key to value),edited=edited+key)
        if (key!="grams" || guessed==serving || next.grams==null) return next
        val basisWeight = grams ?: draft.optDouble("basisWeight",100.0)
        val factor = if (serving) next.grams!! / basisWeight else basisWeight / next.grams!!
        val snapshot=Obj(draft.toString()).put("basisWeight",next.grams)
        return next.scaled(factor).copy(draft=snapshot)
    }

    private fun scaled(factor:Double) = copy(values=values.mapValues { (k,v) ->
        if (k in nutrientLabels) v.foodValue()?.let { (it*factor).foodNumber(8) }.orEmpty() else v
    })

    fun flip(): EstimateInput {
        val g=grams ?: return this
        return scaled(if(serving) 100/g else g/100).copy(serving=!serving,
            draft=Obj(draft.toString()).put("basisWeight",g))
    }

    fun asPer100(): Obj {
        val data=if(serving) flip() else this
        val result=json("grams" to grams,"name" to values["name"].orEmpty().trim(),"unit" to draft.foodUnit())
        nutrientLabels.keys.forEach { k -> result.put(k,data.values[k]?.foodValue() ?: Obj.NULL) }
        return result
    }

    fun revise(reply: Obj): Pair<EstimateInput, Set<String>> {
        val before = asPer100()
        val merged = mergeMealEstimate(before, reply, edited).put("unit", draft.foodUnit())
        val changed = (nutrientLabels.keys + listOf("name", "grams")).filterTo(mutableSetOf()) { key ->
            if (key in edited) false
            else if (key == "name") before.str(key) != merged.str(key)
            else if (before.isNull(key) || merged.isNull(key)) before.isNull(key) != merged.isNull(key)
            else kotlin.math.abs(before.getDouble(key) - merged.getDouble(key)) >= 0.005
        }
        val next = fromDraft(merged).copy(edited = edited)
        return (if (next.serving != serving && next.grams != null) next.flip() else next) to changed
    }

    companion object {
        fun fromDraft(d:Obj): EstimateInput {
            val fields=(nutrientLabels.keys + listOf("grams","name")).associateWith { d.str(it) }
            val input=EstimateInput(d,false,fields)
            return if(input.grams==null) input else input.flip()
        }
    }
}

@Composable
internal fun MealEstimate(app: FitApp, enabled: Boolean, cancel: () -> Unit, save: (Obj, Double) -> Unit) =
    MealEstimate(app, enabled, cancel, remember { "meal-ai-${java.util.UUID.randomUUID()}" }, save = save)

@Composable
internal fun MealEstimate(
    app: FitApp, enabled: Boolean, cancel: () -> Unit,
    group: String,
    mealName: String = "餐次",
    save: (Obj, Double) -> Unit
) {
    var source by remember { mutableStateOf<Uri?>(null) }
    var hint by remember { mutableStateOf("") }
    var history by remember { mutableStateOf(emptyList<Obj>()) }
    var reply by remember { mutableStateOf("") }
    var form by remember { mutableStateOf(EstimateInput.fromDraft(Obj())) }
    var changed by remember { mutableStateOf(emptySet<String>()) }
    val highlight = remember { Animatable(0f) }
    val motion = LocalMotionEnabled.current
    LaunchedEffect(form.draft.optInt("round"), changed, motion) {
        if (changed.isNotEmpty()) {
            highlight.snapTo(0.27f)
            if (motion) highlight.animateTo(0f, tween(FitMotion.Correction))
            else {
                kotlinx.coroutines.delay(FitMotion.Correction.toLong())
                highlight.snapTo(0f)
            }
        }
    }
    fun highlightField(key: String): Modifier =
        if (key in changed && key !in form.edited) Modifier.drawBehind {
            if (highlight.value > 0f) drawRoundRect(Accent, cornerRadius = CornerRadius(10.dp.toPx()), alpha = highlight.value)
        } else Modifier
    val waiting=app.queued(group)
    DisposableEffect(group) { onDispose { app.cancelUploads(group) } }
    fun leave() {
        app.cancelUploads(group)
        cancel()
    }

    if (source == null) {
        RecognitionPicker(app, group, meal = true, cancel = ::leave, enabled = enabled, mealName = mealName) { uri, prompt, draft ->
            changed=emptySet()
            source=uri
            hint=prompt
            history=listOf(json("role" to "assistant","content" to draft.str("output")))
            form=EstimateInput.fromDraft(draft)
        }
        return
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Line {
            Label("识别草稿 · 第 ${form.draft.optInt("round",1)} 轮", Modifier.weight(1f),bold=true)
            if (enabled) Chip("取消") { leave() }
            if (enabled) Chip("换图") {
                app.cancelUploads(group)
                source=null
                reply=""
                history=emptyList()
            }
        }
        form.draft.arr("questions").texts().forEach { Label(it,size=13,color=Accent) }
        Field(reply,{ reply=it.take(1000) },"补充重量、食材或纠正识别结果",singleLine=false)
        Action("重新估算",enabled=enabled && reply.isNotBlank() && !waiting) {
            if (app.queued(group)) return@Action
            val previous=history
            val answer=reply.trim()
            val fields=buildMap {
                if (hint.isNotBlank()) put("hint",hint)
                put("history",Arr(previous).toString())
                put("reply",answer)
            }
            app.upload("/food-recognition/meal",source ?: return@Action,"重新估算",fields,group,true) { result ->
                if (result is Obj) {
                    history=previous + listOf(json("role" to "user","content" to answer),
                        json("role" to "assistant","content" to result.str("output")))
                    val (updated, fieldsChanged) = form.revise(result)
                    changed = fieldsChanged
                    form = updated
                    if (reply.trim()==answer) reply=""
                }
            }
        }
        Label("每轮会重发照片。手动修改的字段会保留。",size=12,color=Muted)
    }
    val unit=form.draft.foodUnit()
    val uncertain=form.draft.arr("uncertain").texts()
    val missing=form.draft.arr("missing").texts()
    fun status(key:String) = when {
        key in form.edited -> ""
        key in missing -> " · 待补"
        key in uncertain -> " · 待核对"
        else -> ""
    }
    Label(if (form.draft.str("kind") == "photo") "饭菜估算 · 请核对份量和营养" else "营养标签 · 请核对换算", color = Muted, size = 13)
    Line(highlightField("name")) {
        Label("名称${status("name")}", Modifier.weight(1f), size = 14)
        Field(form.values["name"].orEmpty(), { form = form.edit("name", it.take(64)) }, "名称", Modifier.weight(2f))
    }
    Line(highlightField("grams")) {
        Label("份量 $unit${status("grams")}", Modifier.weight(1f))
        Field(form.values["grams"].orEmpty(),{ form=form.edit("grams",it) },"输入份量",Modifier.width(118.dp),numeric=true)
    }
    if (form.guessed) Label("照片未提供可靠重量，修改份量时整份营养总量保持不变。",color=Accent,size=13)
    Line {
        Chip("这一份",form.serving) {
            if (form.grams==null) app.toast("请先填写份量") else if (!form.serving) form=form.flip()
        }
        Chip("每 100$unit",!form.serving) {
            if (form.grams==null && form.serving) app.toast("请先填写份量") else if (form.serving) form=form.flip()
        }
    }
    nutrientLabels.forEach { (key,label) ->
        Line(highlightField(key)) {
            Label(label+status(key),Modifier.weight(1f),size=14)
            Field(form.values[key].orEmpty(),{form=form.edit(key,it)},if(key=="sodium") "选填" else "必填",
                Modifier.width(118.dp),numeric=true)
        }
    }
    Label("确认后记入本餐，不加入食物库。", size = 13, color = Muted)
    Action("记进这一餐",Modifier.fillMaxWidth(),enabled && !waiting) {
        if (app.queued(group)) return@Action
        val grams=form.grams
        val normalized=form.asPer100()
        when {
            grams==null || grams !in 0.01..9999.99 -> app.toast("请核对份量")
            normalized.str("name").isBlank() -> app.toast("请填写名称")
            nutrientLabels.keys.any { normalized.isNull(it) && (it!="sodium" || !form.values[it].isNullOrBlank()) } ->
                app.toast("请补全或核对营养信息")
            else -> save(normalized, grams)
        }
    }
}
