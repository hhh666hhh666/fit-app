package com.fitapp.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal fun profileStatDetail(failed: Boolean, hasData: Boolean, valueText: String): String = when {
    failed && hasData -> "$valueText · 更新失败"
    failed -> "读取失败"
    else -> valueText
}

private class ProfileRead<T : Any>(
    val data: T?,
    val failed: Boolean,
    val loading: Boolean,
    val retry: () -> Unit
)

@Composable
private fun <T : Any> rememberProfileRead(
    app: FitApp,
    key: String,
    loader: suspend () -> T
): ProfileRead<T> {
    // Isolate the retry counter for this row while retaining dashboard cancellation and account guards.
    val state = dashboard(app)
    val data = state.read(app, key, loader)
    return ProfileRead(data, key in state.failures, key in state.loading) { state.attempt++ }
}

@Composable
fun Profile(app:FitApp) {
    val account=rememberProfileRead(app,"account") { app.get("/account") as Obj }
    val totals=rememberProfileRead(app,"totals") { app.get("/workouts/totals") as Obj }
    val plans=rememberProfileRead(app,"plans") { (app.get("/plans") as Arr).length() }
    val slots=rememberProfileRead(app,"week") {
        (app.get("/schedule") as Arr).objects().count { it.optBoolean("isRest") || it.optLong("planId")>0 }
    }
    val exercises=rememberProfileRead(app,"exercises") { (app.get("/exercises/count") as Number).toLong() }
    val foods=rememberProfileRead(app,"foods") { (app.get("/foods/count") as Obj).getLong("total") }
    val body=rememberProfileRead(app,"weight") { (app.get("/body") as Obj).obj("latest").str("weight") }
    val storage=rememberProfileRead(app,"storage") { app.get("/diet/storage") as Obj }
    val usage=rememberProfileRead(app,"usage") { app.get("/food-recognition/usage") as Obj }
    val token=rememberProfileRead(app,"token") { app.get("/agent/token") as Obj }
    val anyLoading = listOf(account, totals, plans, slots, exercises, foods, body, storage, usage, token)
        .any { it.loading }
    val jin=app.pref("weightUnit","jin")=="jin"
    val weight=displayMass(body.data.orEmpty(),jin)
    val used=storage.data?.optLong("photoBytes")
    val quota=storage.data?.optLong("photoQuotaBytes")
    val trash=storage.data?.optLong("trashBytes") ?: 0L

    Refreshable(app) {
        Column(Modifier.fillMaxSize().tabScroll(rememberScrollState())
            .padding(horizontal=PageGutter,vertical=24.dp),Arrangement.spacedBy(14.dp)) {
            ProfileHeader(app,account.data)
            if (account.failed) ProfileItemRetry(account.data != null, account.retry)
            if (anyLoading) LinearProgressIndicator(Modifier.fillMaxWidth(),color=Accent,trackColor=Wash)
            Glass {
                ProfileTotals(totals.data.countLabel("count"), volumeLabel(totals.data?.optDouble("totalVolume")))
                if (totals.failed) ProfileItemRetry(totals.data != null, totals.retry)
            }
            ProfileRows {
                val plansText = plans.data?.let { if(it>0) "$it 个计划" else "还没有计划" } ?: "—"
                val weekText = slots.data?.let { if(it>0) "$it 天已安排" else "未安排" } ?: "—"
                val exercisesText = exercises.data?.let { "${it.countLabel()} 项已记录" } ?: "—"
                ProfileRow(app,"plans","训练计划",
                    profileStatDetail(plans.failed, plans.data != null, plansText),
                    onRetry = if (plans.failed) plans.retry else null)
                ProfileRow(app,"week","训练安排",
                    profileStatDetail(slots.failed, slots.data != null, weekText),
                    onRetry = if (slots.failed) slots.retry else null)
                ProfileRow(app,"library","动作库",
                    profileStatDetail(exercises.failed, exercises.data != null, exercisesText),
                    last = true,
                    onRetry = if (exercises.failed) exercises.retry else null)
            }
            ProfileRows {
                val weightText = if(weight.isBlank()) "—" else "$weight "+if(jin)"斤" else "kg"
                val foodsText = foods.data?.let { "${it.countLabel()} 种食物" } ?: "—"
                val photosText = storage.data?.let { "共 ${it.countLabel("photoCount")} 张" } ?: "—"
                ProfileRow(app,"body","身体档案",
                    profileStatDetail(body.failed, body.data != null, weightText),
                    onRetry = if (body.failed) body.retry else null)
                ProfileRow(app,"foods","食物库",
                    profileStatDetail(foods.failed, foods.data != null, foodsText),
                    onRetry = if (foods.failed) foods.retry else null)
                ProfileRow(app,"album","照片",
                    profileStatDetail(storage.failed, storage.data != null, photosText),
                    onRetry = if (storage.failed) storage.retry else null)
                ProfileRow(app,"trash","回收站","")
                ProfileRow(app,"settings","设置","首页样式 · 饮食目标 · 图片压缩",true)
            }
            ProfileStorage(used, quota, trash, if (storage.failed) storage.retry else null)
            ProfileInfo(app,"recognition-log","识别用量",
                "${usage.data.countLabel("totalTokens")} token · 共 ${usage.data.countLabel("totalRequests")} 次",
                "识别累计 token，不含费用。点开查看每次调用明细。",
                failed = usage.failed, hasData = usage.data != null, onRetry = usage.retry)
            ProfileInfo(app,"agent","外部 agent",tokenLabel(token.data),
                "让自己的 agent 只读查询数据。点开管理令牌、查看接口文档。",
                failed = token.failed, hasData = token.data != null, onRetry = token.retry)
            ProfileRows {
                ProfileRow(app,"changelog","更新日志","v${BuildConfig.VERSION_NAME}"+if(BuildConfig.BUILD_TYPE!="release")" · 测试版" else "",true)
            }
        }
    }
}

@Composable
internal fun ProfileTotals(count: String, volume: String) {
    val measurer = rememberTextMeasurer()
    val volumeUnit = if (volume != "—") "kg" else ""
    @Composable fun total(label: String, value: String, unit: String, size: Int, modifier: Modifier) {
        Column(modifier) {
            Label(label, size = 13, color = Muted)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                DisplayNum(value, Modifier.weight(1f, fill = false).alignBy(LastBaseline), size)
                if (unit.isNotEmpty()) Label(unit, Modifier.alignBy(LastBaseline), size = 12, color = Muted)
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 3.dp)) {
        // 分隔线两边各有一处行间距，数字与单位再留一个小间隙。
        val cell = with(LocalDensity.current) { ((maxWidth - 17.dp) / 2f - 3.dp).roundToPx() }
        fun fits(value: String, unit: String, size: Int) =
            measurer.measure(value, FitType.metric.copy(fontSize = size.sp)).size.width +
                measurer.measure(unit, FitType.caption).size.width <= cell
        val size = listOf(27, 24, 21).firstOrNull { fits(count, "次", it) && fits(volume, volumeUnit, it) }
        if (size == null) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            total("累计训练", count, "次", 21, Modifier.fillMaxWidth())
            total("总容量", volume, volumeUnit, 21, Modifier.fillMaxWidth())
        } else Line {
            total("累计训练", count, "次", size, Modifier.weight(1f))
            Box(Modifier.width(1.dp).height(44.dp).background(LineColor))
            total("总容量", volume, volumeUnit, size, Modifier.weight(1f))
        }
    }
}

@Composable
internal fun ProfileStorage(used: Long?, quota: Long?, trash: Long, onRetry: (() -> Unit)? = null) {
    val fraction = if (quota != null && quota > 0 && used != null) (used.toFloat() / quota).coerceIn(0f, 1f) else null
    val amount = "${byteLabel(used)} / ${byteLabel(quota)}"
    Glass(verticalInset = 18.dp) {
        if (compactForm()) {
            Label("存储占用", size = 16, bold = true)
            Text(amount, style = FitType.smallNumber, color = Ink)
        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Label("存储占用", Modifier.alignByBaseline(), size = 16, bold = true)
            Text(amount, Modifier.weight(1f).alignByBaseline(), style = FitType.smallNumber, color = Ink,
                textAlign = TextAlign.End)
        }
        Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(6.dp)
            .then(if (fraction == null) Modifier else Modifier.progressSemantics(fraction))
            .clip(CircleShape).background(Tint)) {
            if (fraction != null) Box(Modifier.fillMaxHeight().fillMaxWidth(fraction)
                .background(if (fraction >= .9f) Danger else Accent, CircleShape))
        }
        val hint = if (trash > 0) "含回收站 ${byteLabel(trash)}" else "餐照、日记图片和头像共用容量"
        Text("$hint，满后无法再上传新照片", color = Muted, style = FitType.caption.copy(
            lineHeight = 20.sp, lineBreak = LineBreak.Heading))
        if (onRetry != null) ProfileItemRetry(used != null, onRetry)
    }
}

@Composable
private fun ProfileItemRetry(hasData: Boolean, onRetry: () -> Unit) {
    Line(Modifier.fillMaxWidth()) {
        Label(if (hasData) "更新失败，保留上次结果" else "读取失败", Modifier.weight(1f), size = 12, color = Danger)
        Chip("重试", onClick = onRetry)
    }
}

@Composable
private fun ProfileHeader(app:FitApp,account:Obj?) {
    val id=account?.optLong("avatarId") ?: 0
    val name=account?.str("nickname").orEmpty().ifBlank { account?.str("username").orEmpty().ifBlank { app.username } }
    Line(Modifier.fillMaxWidth().fitClick { app.go("account") }.padding(vertical=4.dp)) {
        val avatar=Modifier.size(58.dp).clip(CircleShape)
        if(id>0) Photo(app,"/account/avatars/$id/image?kind=crop",avatar)
        else Box(avatar.glassFrame(CircleShape),contentAlignment=Alignment.Center) {
            val initial=if(name.isEmpty()) "F" else String(Character.toChars(name.codePointAt(0))).uppercase()
            Label(initial,size=26,color=Ink,bold=true)
        }
        Column(Modifier.weight(1f).padding(start=4.dp)) {
            Label("我的",size=13,color=Muted)
            androidx.compose.material3.Text(name,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                style=androidx.compose.material3.MaterialTheme.typography.headlineMedium,
                fontWeight=androidx.compose.ui.text.font.FontWeight.Bold,color=Ink)
        }
        Icon(Icons.Rounded.ChevronRight,null,Modifier.size(22.dp),tint=Muted)
    }
}

@Composable
private fun ProfileRows(rows:@Composable ColumnScope.()->Unit) {
    Column(Modifier.fillMaxWidth().glassFrame().padding(horizontal = if (compactForm()) 16.dp else 20.dp, vertical = 5.dp),content=rows)
}

@Composable
private fun ProfileRow(
    app:FitApp,
    route:String,
    label:String,
    detail:String,
    last:Boolean=false,
    onRetry:(()->Unit)?=null
) {
    Line(Modifier.fillMaxWidth().fitClick { app.go(route) }.heightIn(min = 49.dp).padding(vertical = 14.dp)) {
        Label(label,bold=true)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            if (route == "settings") Text(detail, style = FitType.smallNumber, color = Muted, textAlign = TextAlign.End)
            else Label(detail, size = 13, color = if (onRetry != null) Danger else Muted)
        }
        if (onRetry != null) {
            Label("重试",
                Modifier.fitClick(press = PressStyle.Text, role = Role.Button, onClick = onRetry)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                size = 13, color = Deep, bold = true)
        }
        Icon(Icons.Rounded.ChevronRight,null,Modifier.size(17.dp),tint=Muted)
    }
    if(!last) HorizontalDivider(thickness = 0.5.dp, color = LineColor)
}

@Composable
private fun ProfileInfo(
    app:FitApp,
    route:String,
    label:String,
    value:String,
    hint:String,
    failed:Boolean=false,
    hasData:Boolean=false,
    onRetry:(()->Unit)?=null
) {
    Glass(onClick={ app.go(route) }) {
        Line {
            if (route == "agent") {
                Text(label, style = FitType.sectionTitle, fontSize = 16.sp, color = Ink, fontWeight = FontWeight.ExtraBold)
                Text(value, Modifier.weight(1f), style = FitType.smallNumber, color = Ink, textAlign = TextAlign.End)
            } else {
                Label(label,Modifier.weight(1f),bold=true)
                Label(value,size=13)
            }
            Icon(Icons.Rounded.ChevronRight,null,Modifier.size(17.dp),tint=Muted)
        }
        Label(hint,size=12,color=Muted)
        if (failed && onRetry != null) ProfileItemRetry(hasData, onRetry)
    }
}
