package com.fitapp.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import java.time.*

internal val targetNames = mapOf(
    "targetKcal" to "热量 · 大卡", "targetProtein" to "蛋白质 · g",
    "targetCarb" to "碳水 · g", "targetFat" to "脂肪 · g", "targetWater" to "饮水 · ml"
)
internal val qualityNames = mapOf(
    "lossless" to "无损 · 原图直传", "high" to "高 · 原始分辨率，JPEG 90",
    "medium" to "中 · 原始分辨率，JPEG 80", "low" to "低 · 长边 1600 px，JPEG 70"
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
    Column(Modifier.fillMaxSize()) {
        LoadLife(app, "settings", { app.get("/settings") as Obj }) { base ->
            var quality by rememberSaveable { mutableStateOf(base.str("photoQuality","high")) }
            var small by rememberSaveable { mutableStateOf(base.optBoolean("smallPhotoOriginal",true)) }
            var threshold by rememberSaveable { mutableStateOf(base.str("smallPhotoMb","2")) }
            val goals = remember { mutableStateMapOf<String,String>().apply {
                for (k in targetNames.keys) put(k,base.str(k))
            } }
            Page(app, "设置",footer={
                SaveAction(app) {
                    val payload = try { settingsPayload(base, quality, small, threshold, goals) }
                    catch (e: RuntimeException) { app.toast(e.message ?: "请检查目标数值"); return@SaveAction }
                    app.put("/settings",payload)
                    app.toast("已保存")
                    app.back()
                }
            }) {
                Glass {
                    Label("图片上传压缩", bold = true)
                    Label("仅影响之后上传的餐照和日记图片。实况只压缩封面，保留视频和声音。原图可能含位置。", size = 13, color = Muted)
                    qualityNames.forEach { (key, name) ->
                        Line(Modifier.fillMaxWidth().clickable { quality = key }) {
                            RadioButton(quality == key, { quality = key })
                            Label(name)
                        }
                    }
                    if (quality != "lossless") {
                        Line {
                            Label("小图片原图上传",Modifier.weight(1f),bold = true)
                            Switch(small, { small = it })
                        }
                        if (small) Line {
                            Field(threshold,{ threshold = it },"原图上限（MB）", Modifier.weight(1f),numeric = true)
                            Chip("恢复默认") { threshold = "2" }
                        }
                    }
                }
                Glass {
                    Label("饮食目标", bold = true)
                    Label("每日完成度按这些值算，留空表示不设",size = 13,color = Muted)
                    targetNames.forEach { (key, title) ->
                        Line {
                            Label(title,Modifier.weight(1f))
                            Field(goals[key].orEmpty(),{ goals[key] = it },"不设",Modifier.weight(1f),numeric = true)
                        }
                    }
                }
                Glass {
                    Label("首页样式", bold = true)
                    Label("仅本机生效，点选即存", size = 13, color = Muted)
                    Column {
                        for ((k,n) in mapOf("overview" to "数据概览", "classic" to "经典简洁")) {
                            PreferenceOption(n, app.pref("homeStyle", "overview") == k) { app.setPref("homeStyle",k) }
                        }
                    }
                }
                Glass {
                    Label("训练进行中动效", bold = true)
                    Label("底栏中间圆钮外圈的动效，仅本机生效", size = 13, color = Muted)
                    Column {
                        for ((k,n) in mapOf("meteor" to "流星","glow" to "流光","off" to "关闭")) {
                            PreferenceOption(n,app.pref("resumeFx","meteor")==k) { app.setPref("resumeFx",k) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreferenceOption(name: String, selected: Boolean, change: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp)
        .selectable(selected, role = Role.RadioButton, onClick = change),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RadioButton(selected, onClick = null)
        Label(name, bold = selected)
    }
}
