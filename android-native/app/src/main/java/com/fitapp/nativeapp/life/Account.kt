package com.fitapp.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import java.time.*

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException

private const val deletionNotice =
    "注销后立即删除账号、在线业务记录、已关联的访问记录和全部图片，不进回收站，无法恢复。匿名访问和登录失败记录可能含完整 IP，未关联访问与技术日志默认永久保留，管理员可清理。黑名单保留至解封。已有备份按原期限轮换。"

internal fun showAvatarHistory(rows: List<Obj>?, failed: Boolean): Boolean =
    failed || !rows.isNullOrEmpty()

internal fun avatarDeleteCaption(row: Obj): String = when {
    row.optBoolean("current") -> "当前使用的头像"
    row.str("usedAt").isNotBlank() -> "${row.str("usedAt").take(10)} 使用的头像"
    else -> "历史头像"
}

@Composable
internal fun AccountPage(app: FitApp) {
    var sheet by remember { mutableStateOf("") }
    var recrop by remember { mutableLongStateOf(0L) }
    var remove by remember { mutableStateOf<Obj?>(null) }
    var historyAvatars by remember(app.userId) { mutableStateOf<List<Obj>?>(null) }
    var historyFailed by remember(app.userId) { mutableStateOf(false) }
    var historyRetry by remember { mutableIntStateOf(0) }
    var deleting by remember { mutableStateOf(false) }
    val pending = app.queued("avatar")
    val owner = app.userId
    val revision = app.revision
    LaunchedEffect(owner, revision, historyRetry) {
        historyFailed = false
        try {
            val rows = (app.get("/account/avatars") as Arr).objects()
            if (app.userId == owner && revision == app.revision) historyAvatars = rows
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (app.userId == owner && revision == app.revision) historyFailed = true
        }
    }
    val pick = rememberPickImage(app, crop = true) { images ->
        images.firstOrNull()?.let { uri ->
            if (app.queued("avatar")) app.toast("请先完成或移除头像上传")
            else app.upload("/account/avatars", uri, "头像", group = "avatar") {
                app.toast("头像已更新")
            }
        }
    }
    Page(app, "账号") {
        LoadLife(app, "account", { app.get("/account") as Obj }) { user ->
            val current = user.optLong("avatarId")
            val username = user.str("username")
            val nickname = user.str("nickname")
            val name = nickname.ifEmpty { username }
            AccountHeaderCard(
                displayName = name,
                hasAvatar = current > 0,
                hasHistory = showAvatarHistory(historyAvatars, historyFailed),
                pendingUpload = pending,
                onChangeAvatar = { if (pending) app.toast("请先完成或移除上传") else pick() },
                onOpenHistory = { sheet = "历史头像" },
                onRecrop = { recrop = current },
                onClearAvatar = { sheet = "不用头像" }
            ) {
                if (current > 0) Photo(app, "/account/avatars/$current/image?kind=crop",
                    Modifier.fillMaxSize().clip(CircleShape))
                else DisplayNum(accountInitial(name), size = 34, color = Ink)
            }
            AccountProfileCard(nickname = nickname, username = username) { sheet = it }
            if (sheet=="历史头像") Sheet("历史头像",{sheet=""}) {
                if (historyFailed) {
                    Line {
                        Label("历史头像暂时无法读取", Modifier.weight(1f), color = Danger)
                        Chip("重试") { historyRetry++ }
                    }
                } else if (historyAvatars == null) LoadingListSection()
                else historyAvatars?.let { all ->
                    if (all.isEmpty()) Label("暂无历史头像",color=Muted)
                    all.forEach { row ->
                        val id = row.getLong("id")
                        Line {
                            Photo(app,"/account/avatars/$id/image?kind=thumb",Modifier.size(50.dp).clip(CircleShape))
                            Label(if (row.optBoolean("current")) "当前" else row.str("usedAt").take(10),
                                Modifier.weight(1f),size=12)
                            Chip("使用") {
                                if (deleting) app.toast("请稍候")
                                else if(pending) app.toast("头像正在上传")
                                else { sheet=""; recrop=id }
                            }
                            Chip("删除") {
                                if (pending) app.toast("头像正在上传")
                                else if (!deleting) remove = row
                            }
                        }
                    }
                }
            }
            if (sheet in setOf("昵称","用户名","密码","注销账号")) {
                AccountEdit(app,sheet,username,nickname) { sheet="" }
            }
        }
        AccountExitActions(
            onLogout = { sheet = "退出登录" },
            onDeleteRequest = { sheet = "注销账号" }
        )
    }
    remove?.let { row ->
        val id = row.getLong("id")
        val caption = avatarDeleteCaption(row)
        Sheet("删除头像？", { remove = null }, footer = {
            Line(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                Chip("取消") { remove = null }
                Button(
                    enabled = !deleting && !pending,
                    onClick = {
                        if (!deleting && !app.queued("avatar") && remove === row) {
                            remove = null
                            deleting = true
                            app.run {
                                try {
                                    app.delete("/account/avatars/$id")
                                    historyAvatars = historyAvatars?.filterNot { it.optLong("id") == id }
                                    if (historyAvatars.isNullOrEmpty()) sheet = ""
                                } finally { deleting = false }
                            }
                        }
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Danger, contentColor = Surface)
                ) {
                    Label("删除", color = Surface, bold = true)
                }
            }
        }) {
            Line(Modifier.fillMaxWidth()) {
                Photo(app, "/account/avatars/$id/image?kind=thumb", Modifier.size(64.dp).clip(CircleShape))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Label(caption, bold = true)
                    Label("确认删除这张头像吗？删除后可从回收站恢复。", color = Muted, size = 13)
                }
            }
        }
    }
    if (recrop > 0L) {
        val id=recrop
        CropRemote(app,"/account/avatars/$id/image?kind=original",{recrop=0}) { crop ->
            recrop=0
            app.run { app.put("/account/avatars/$id/crop",crop); app.toast("头像已更新") }
        }
    }
    if(sheet=="不用头像") Confirm("改用姓名首字？","原头像仍在历史中。",{sheet=""}) {
        sheet=""
        app.run { app.delete("/account/avatars/current") }
    }
    if(sheet=="退出登录") Confirm("退出登录？","上传将停止。未提交的本机草稿保留至下次登录同一账号。",{sheet=""}, "退出登录", true) {
        sheet=""
        app.logout()
    }
}

internal fun accountInitial(name: String): String {
    if (name.isEmpty()) return "L"
    val codePoint = name.codePointAt(0)
    return String(Character.toChars(codePoint)).uppercase()
}

@Composable
private fun AccountPill(text: String, color: Color, raised: Boolean = false, onClick: () -> Unit) {
    val surface = if (raised) Modifier
        .shadow(3.dp, CircleShape, clip = false, ambientColor = FrostShadow, spotColor = FrostShadow)
        .background(FloatFrost, CircleShape)
    else Modifier.border(.5.dp, LineColor, CircleShape)
    Box(Modifier.fitClick(PressStyle.Scale, role = Role.Button, onClick = onClick)
        .then(surface).clip(CircleShape)
        .heightIn(min = 34.dp).padding(horizontal = 14.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center) {
        Label(text, size = 14, color = color, bold = true)
    }
}

@Composable
internal fun AccountExitActions(onLogout: () -> Unit, onDeleteRequest: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(vertical = 2.dp), contentAlignment = Alignment.Center) {
        AccountPill("退出登录", Muted, onClick = onLogout)
    }
    Glass {
        Label("注销账号", color = Ink, bold = true)
        Label(deletionNotice, color = Muted, size = 13)
        Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
            AccountPill("永久注销账号", Danger, onClick = onDeleteRequest)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AccountHeaderCard(
    displayName: String,
    hasAvatar: Boolean,
    pendingUpload: Boolean,
    onChangeAvatar: () -> Unit,
    onOpenHistory: () -> Unit,
    onRecrop: () -> Unit,
    onClearAvatar: () -> Unit,
    hasHistory: Boolean = true,
    avatar: @Composable BoxScope.() -> Unit
) {
    Box(Modifier.fillMaxWidth().glassFrame()) {
        Column(
            Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                Modifier
                    .size(92.dp)
                    .semantics { contentDescription = "更换头像" }
                    .fitClick(PressStyle.Scale, role = Role.Button, onClickLabel = "更换头像", onClick = onChangeAvatar)
                    .glassFrame(CircleShape, FloatFrost),
                contentAlignment = Alignment.Center,
                content = avatar
            )
            Text(
                text = displayName,
                modifier = Modifier.padding(horizontal = CardInset),
                color = Ink,
                fontSize = 19.sp,
                lineHeight = (19 * 1.36f).sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AccountPill("换新头像", Ink, raised = true, onClick = onChangeAvatar)
                if (hasHistory) Chip("历史头像", onClick = onOpenHistory)
                if (hasAvatar && !pendingUpload) {
                    Chip("重新裁剪", onClick = onRecrop)
                    Chip("不用头像", onClick = onClearAvatar)
                }
            }
        }
    }
}

@Composable
internal fun AccountProfileCard(
    nickname: String,
    username: String,
    onOpen: (String) -> Unit
) {
    Glass(verticalInset = 4.dp) {
        Column(Modifier.fillMaxWidth()) {
            val entries = listOf(
                "昵称" to nickname.ifEmpty { "未设置" },
                "用户名" to username,
                "密码" to "修改"
            )
            entries.forEachIndexed { index, (key, value) ->
                if (index > 0) HorizontalDivider(Modifier.testTag("account-row-rule"), thickness = .5.dp, color = LineColor)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .fitClick { onOpen(key) }
                        .heightIn(min = 48.5.dp)
                        .padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Label(key, bold = true)
                    Text(
                        text = value,
                        modifier = Modifier.weight(1f),
                        color = Muted,
                        fontSize = 13.sp,
                        lineHeight = (13 * 1.36f).sp,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Icon(Icons.Rounded.ChevronRight, null, Modifier.size(22.dp).testTag("account-chevron"),
                        tint = Muted.copy(alpha = .8f))
                }
            }
        }
    }
}

@Composable
private fun Secret(value:String,hint:String,onChange:(String)->Unit) {
    OutlinedTextField(value,onChange,Modifier.fillMaxWidth(),label={ Label(hint,color=Muted,size=13) },
        singleLine=true, visualTransformation=PasswordVisualTransformation(),
        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password))
}

@Composable
private fun AccountEdit(app:FitApp,kind:String,user:String,nickname:String,close:()->Unit) {
    // Sensitive fields are never persisted to a saved-state bundle.
    var name by remember(kind) { mutableStateOf(when(kind) {
        "用户名" -> user
        "昵称" -> nickname
        else -> ""
    }) }
    var old by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    val deleting=remember { AtomicBoolean(false) }
    Sheet(kind,close) {
        when(kind) {
            "昵称" -> Field(name,{name=it},"留空显示用户名，最多 20 字")
            "用户名" -> {
                Label("改名后原用户名立即释放，下次用新名字登录。",size=13,color=Muted)
                Field(name,{name=it},"新的用户名")
            }
            "注销账号" -> {
                Label(deletionNotice,size=13,color=Danger)
                Field(name,{name=it},"请手动输入 $user")
            }
        }
        if(kind!="昵称") Secret(old,"当前密码") {old=it}
        if(kind=="密码") {
            Label("修改后其他设备需要重新登录。",size=13,color=Muted)
            Secret(password,"新密码（6～64 位）") {password=it}
            Secret(again,"确认新密码") {again=it}
        }
        SaveAction(app,if(kind=="注销账号") "下一步" else "保存") {
            val v=name.trim()
            if(kind!="昵称" && old.isBlank()) { app.toast("请输入当前密码"); return@SaveAction }
            when(kind) {
                "昵称" -> {
                    if(v.codePointCount(0,v.length)>20) { app.toast("昵称最多 20 字"); return@SaveAction }
                    app.put("/account/nickname",json("nickname" to v))
                }
                "用户名" -> {
                    if(!v.matches(Regex("[a-zA-Z0-9_]{3,32}"))) {
                        app.toast("用户名限 3～32 位字母、数字、下划线"); return@SaveAction
                    }
                    val account=app.put("/account/username",json("username" to v,"password" to old)) as Obj
                    app.rename(account.getString("username"))
                }
                "密码" -> {
                    if(password.length !in 6..64 || password!=again) {
                        app.toast("请确认两次密码一致，长度 6～64 位"); return@SaveAction
                    }
                    app.login(app.put("/account/password",json("oldPassword" to old,"newPassword" to password)) as Obj)
                }
                "注销账号" -> {
                    if(v!=user) { app.toast("用户名不匹配"); return@SaveAction }
                    confirm=true
                    return@SaveAction
                }
            }
            close()
            app.toast("已更新")
        }
    }
    if(confirm) Confirm("确认永久注销？",deletionNotice,{confirm=false}, "永久注销", true) {
        confirm=false
        if(deleting.compareAndSet(false,true)) app.run {
            try {
                app.post("/account/delete",json("username" to user,"password" to old))
                app.logout(erase=true)
            } catch (e:ApiError) {
                if(e.code == -1) {
                    app.toast("注销结果未确认，请重新登录核实")
                    app.logout()
                } else throw e
            } finally { deleting.set(false) }
        }
    }
}
