package com.fitapp.nativeapp

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import com.fitapp.nativeapp.update.UpdateEntry
import java.time.*

internal val targetNames = mapOf(
    "targetKcal" to "热量 · 大卡", "targetProtein" to "蛋白质 · g",
    "targetCarb" to "碳水 · g", "targetFat" to "脂肪 · g", "targetWater" to "饮水 · ml"
)
private val qualityOptions = mapOf(
    "lossless" to ("无损" to "原图直传，保留完整文件"),
    "high" to ("高" to "原始分辨率 · JPEG 90（默认）"),
    "medium" to ("中" to "原始分辨率 · JPEG 80"),
    "low" to ("低" to "长边 ≤ 1600 px · JPEG 70")
)

internal fun validThreshold(value: String): Boolean =
    value.matches(Regex("""\d{1,2}(\.\d{1,2})?""")) && value.toDouble() in 0.1..50.0

internal fun settingsPayload(base: Obj, quality: String, small: Boolean, threshold: String,
                             goals: Map<String,String>): Obj {
    val out = json("waterStepMl" to base.optInt("waterStepMl", 250),
        "photoQuality" to quality, "smallPhotoOriginal" to small)
    require(!small || quality == "lossless" || validThreshold(threshold.trim())) { "原图上限请填 0.1～50 MB，最多两位小数" }
    out.put("smallPhotoMb", threshold.trim().takeIf(::validThreshold)?.toDouble()
        ?: base.optDouble("smallPhotoMb", 2.0))
    for (key in targetNames.keys) {
        val raw = goals[key].orEmpty().trim()
        val value = when {
            raw.isEmpty() -> Obj.NULL
            key == "targetWater" -> raw.toIntOrNull()?.takeIf { it >= 0 } ?: error("饮水目标请填非负整数")
            else -> raw.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: error("请检查饮食目标")
        }
        out.put(key, value)
    }
    return out
}

@Composable
internal fun SettingsPage(app: FitApp) {
    var dirty by rememberSaveable { mutableStateOf(false) }
    if (BuildConfig.NATIVE_UPDATES_ENABLED && dirty) {
        DisposableEffect(app) {
            app.updates.dirtySettings++
            onDispose { app.updates.dirtySettings-- }
        }
    }
    Column(Modifier.fillMaxSize()) {
        LoadLife(app, "settings", { app.get("/settings") as Obj }, fallback = {
            if (BuildConfig.NATIVE_UPDATES_ENABLED) Page(app, "设置") { UpdateEntry(app) }
        }) { base ->
            var quality by rememberSaveable { mutableStateOf(base.str("photoQuality","high")) }
            var small by rememberSaveable { mutableStateOf(base.optBoolean("smallPhotoOriginal",true)) }
            var threshold by rememberSaveable { mutableStateOf(base.str("smallPhotoMb","2").removeSuffix(".0")) }
            var goals by rememberSaveable { mutableStateOf(targetNames.keys.associateWith { base.str(it) }) }
            var saved by remember { mutableStateOf(false) }
            fun changed() { saved = false; dirty = true }
            Page(app, "设置", actions = {
                SaveAction(app, title = if (saved) "已保存" else "保存", enabled = !saved, inHeader = true) {
                    val payload = try { settingsPayload(base, quality, small, threshold, goals) }
                    catch (e: RuntimeException) { app.toast(e.message ?: "请检查目标数值"); return@SaveAction }
                    val submitted = listOf(quality, small, threshold, goals.toMap())
                    app.put("/settings",payload)
                    // Do not label a newer edit as saved when a slow PUT finishes.
                    saved = submitted == listOf(quality, small, threshold, goals.toMap())
                    dirty = !saved
                    app.toast(if (saved) "已保存，可继续调整" else "上次修改已保存，最新调整仍需保存")
                }
            }) {
                UpdateEntry(app)
                Glass {
                    Label("图片上传压缩", bold = true)
                    Label("仅影响之后上传的餐照和日记图片。实况照片只压缩封面，保留视频和现场声音。无法安全压缩时会上传原图，可能包含位置。", size = 13, color = Muted)
                    Column {
                        qualityOptions.forEach { (key, option) ->
                            HorizontalDivider(color = LineColor, thickness = .5.dp)
                            PreferenceOption(option.first, quality == key, option.second, verticalInset = 13.dp) {
                                if (quality == key) return@PreferenceOption
                                quality = key
                                changed()
                            }
                        }
                    }
                }
                if (quality != "lossless") Glass {
                    OriginalUploadSwitch(small) {
                        small = it
                        changed()
                    }
                    Label("不超过设定大小的 JPEG、PNG、WebP 直接上传，低画质也不缩小。原图可能包含拍摄位置。",size=13,color=Muted)
                    if (small) OriginalThreshold(threshold) {
                        threshold = it
                        changed()
                    }
                }
                Glass {
                    Label("饮食目标", bold = true)
                    Label("每日完成度按这些值算，留空表示不设",size = 13,color = Muted)
                    targetNames.forEach { (key, title) ->
                        Line {
                            Label(title,Modifier.weight(1f))
                            Field(goals[key].orEmpty(),{ goals = goals + (key to it); changed() },"不设",Modifier.weight(1f),numeric = true)
                        }
                    }
                }
                Glass {
                    Label("首页样式", bold = true)
                    Label("仅本机生效，点选即存", size = 13, color = Muted)
                    Column {
                        val style = app.pref("homeStyle", "overview")
                        PreferenceOption("数据概览（默认）", style == "overview", "本周训练分布、体重趋势和个人纪录（PR）") {
                            app.setPref("homeStyle", "overview")
                        }
                        PreferenceOption("经典简洁", style == "classic", "保留本周和本月训练次数，隐藏 PR 标记") {
                            app.setPref("homeStyle", "classic")
                        }
                    }
                }
                Glass {
                    Label("训练进行中动效", bold = true)
                    Label("训练没结束时，底栏中间圆钮外圈的动效。仅本机生效，点选即存", size = 13, color = Muted)
                    Column(Modifier.padding(vertical = 3.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val effect = app.pref("resumeFx", "meteor")
                        PreferenceOption("流星", effect == "meteor", "一颗流星绕着圆钮匀速跑（默认）") {
                            app.setPref("resumeFx", "meteor")
                        }
                        PreferenceOption("流光", effect == "glow", "两段柔光绕着圆钮流动") {
                            app.setPref("resumeFx", "glow")
                        }
                        PreferenceOption("关闭", effect == "off", "只换成「继续」图标，最省电") {
                            app.setPref("resumeFx", "off")
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun OriginalUploadSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    val target = if (checked) 1f else 0f
    val progress = if (LocalMotionEnabled.current) {
        animateFloatAsState(target, tween(FitMotion.State, easing = TabEase), label = "小图片原图上传")
    } else rememberUpdatedState(target)
    Line(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .fitToggleable(checked, role = Role.Switch, onValueChange = onChange)) {
        Label("小图片原图上传", Modifier.weight(1f), bold = true)
        Canvas(Modifier.size(44.dp, 26.dp)) {
            val amount = progress.value
            val radius = size.height / 2f
            val travel = if (layoutDirection == LayoutDirection.Rtl) 1f - amount else amount
            drawRoundRect(lerp(Muted.copy(alpha = .36f), Ink, amount), cornerRadius = CornerRadius(radius))
            drawCircle(Surface, 10.dp.toPx(), Offset(radius + (size.width - size.height) * travel, radius))
        }
    }
}

@Composable
internal fun OriginalThreshold(value: String, onChange: (String) -> Unit) {
    HorizontalDivider(color = LineColor, thickness = .5.dp)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val fieldWidth = with(density) { 16.sp.toDp() * 3.5f } + 32.dp
        val inline = maxWidth >= fieldWidth + with(density) { 14.sp.toDp() * 10 } + 32.dp
        Column {
            if (!inline) Label("原图上限", size = 14, color = Muted)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (inline) Label("原图上限", Modifier.weight(1f), size = 14, color = Muted)
                Field(value, onChange, "0.1～50",
                    (if (inline) Modifier.width(fieldWidth) else Modifier.weight(1f))
                        .semantics { contentDescription = "原图上限，单位 MB" },
                    numeric = true)
                Label("MB", size = 14, color = Muted, bold = true)
                Box(Modifier.heightIn(min = 48.dp).fitClick(press = PressStyle.Text, role = Role.Button) { onChange("2") }
                    .padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                    Label("恢复默认", size = 14, color = Deep)
                }
            }
            Label("范围 0.1～50 MB，默认 2 MB", size = 12, color = Muted)
        }
    }
}

@Composable
private fun PreferenceOption(
    name: String, selected: Boolean, description: String? = null,
    verticalInset: androidx.compose.ui.unit.Dp = 11.dp, change: () -> Unit
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp)
        .fitSelectable(selected, role = Role.RadioButton, onClick = change),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f).padding(vertical = verticalInset), Arrangement.spacedBy(3.dp)) {
            Label(name, bold = true)
            if (description != null) Label(description,size=13,color=Muted)
        }
        Box(Modifier.size(21.dp).clip(CircleShape)
            .then(if (selected) Modifier.background(Ink) else Modifier.border(1.dp, Muted.copy(alpha = .4f), CircleShape)),
            contentAlignment = Alignment.Center) {
            if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(15.dp), tint = Surface)
        }
    }
}
