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
import androidx.compose.ui.unit.dp

@Composable
fun Profile(app:FitApp) {
    val state=dashboard(app)
    val account=state.read(app,"account") { app.get("/account") as Obj }
    val totals=state.read(app,"totals") { app.get("/workouts/totals") as Obj }
    val plans=state.read(app,"plans") { (app.get("/plans") as Arr).length() }
    val slots=state.read(app,"week") {
        (app.get("/schedule") as Arr).objects().count { it.optBoolean("isRest") || it.optLong("planId")>0 }
    }
    val exercises=state.read(app,"exercises") { (app.get("/exercises/count") as Number).toLong() }
    val foods=state.read(app,"foods") { (app.get("/foods/count") as Obj).getLong("total") }
    val body=state.read(app,"weight") { (app.get("/body") as Obj).obj("latest").str("weight") }
    val storage=state.read(app,"storage") { app.get("/diet/storage") as Obj }
    val usage=state.read(app,"usage") { app.get("/food-recognition/usage") as Obj }
    val token=state.read(app,"token") { app.get("/agent/token") as Obj }
    val jin=app.pref("weightUnit","jin")=="jin"
    val weight=displayMass(body.orEmpty(),jin)
    val used=storage?.optLong("photoBytes")
    val quota=storage?.optLong("photoQuotaBytes")
    val trash=storage?.optLong("trashBytes") ?: 0L
    val fraction=if(quota!=null && quota>0 && used!=null) (used.toFloat()/quota).coerceIn(0f,1f) else 0f

    Refreshable(app) {
        Column(Modifier.fillMaxSize().tabScroll(rememberScrollState())
            .padding(horizontal=PageGutter,vertical=24.dp),Arrangement.spacedBy(14.dp)) {
            ProfileHeader(app,account)
            state.Feedback()
            Glass {
                Line(Modifier.padding(top = 3.dp)) {
                    Column(Modifier.weight(1f)) {
                        Label("累计训练",size=13,color=Muted)
                        Line {
                            DisplayNum(totals.countLabel("count"),size=27)
                            Label("次",size=14,color=Muted)
                        }
                    }
                    Box(Modifier.width(1.dp).height(44.dp).background(LineColor))
                    Column(Modifier.weight(1f)) {
                        Label("总容量",size=13,color=Muted)
                        Line {
                            val volume=volumeLabel(totals?.optDouble("totalVolume"))
                            DisplayNum(volume,size=if(volume.length>7) 21 else 27)
                            if(volume!="—") Label("kg",size=14,color=Muted)
                        }
                    }
                }
            }
            ProfileRows {
                ProfileRow(app,"plans","训练计划",plans?.let { if(it>0) "$it 个计划" else "还没有计划" } ?: "—")
                ProfileRow(app,"week","训练安排",slots?.let { if(it>0) "$it 天已安排" else "未安排" } ?: "—")
                ProfileRow(app,"library","动作库",exercises?.let { "${it.countLabel()} 项已记录" } ?: "—",true)
            }
            ProfileRows {
                ProfileRow(app,"body","身体档案",if(weight.isBlank()) "—" else "$weight "+if(jin)"斤" else "kg")
                ProfileRow(app,"foods","食物库",foods?.let { "${it.countLabel()} 种食物" } ?: "—")
                ProfileRow(app,"album","照片",storage?.let { "共 ${it.countLabel("photoCount")} 张" } ?: "—")
                ProfileRow(app,"trash","回收站","")
                ProfileRow(app,"settings","设置","首页样式 · 饮食目标 · 图片压缩",true)
            }
            Glass {
                Line {
                    Label("存储占用",Modifier.weight(1f),bold=true)
                    Num("${byteLabel(used)} / ${byteLabel(quota)}",size=14)
                }
                Box(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(Tint)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(fraction)
                        .background(if(fraction>=.9f) Danger else Accent,CircleShape))
                }
                val hint=if(trash>0) "含回收站 ${byteLabel(trash)}" else "餐照、日记图片和头像合计"
                Label("$hint，达到上限后将无法再上传新照片",size=12,color=Muted)
            }
            ProfileInfo(app,"recognition-log","识别用量",
                "${usage.countLabel("totalTokens")} token · 共 ${usage.countLabel("totalRequests")} 次",
                "识别累计 token，不含费用。点开查看每次调用明细。")
            ProfileInfo(app,"agent","外部 agent",tokenLabel(token),
                "让自己的 agent 只读查询数据。点开管理令牌、查看接口文档。")
            ProfileRows {
                ProfileRow(app,"changelog","更新日志","v${BuildConfig.VERSION_NAME}"+if(BuildConfig.BUILD_TYPE!="release")" · 测试版" else "",true)
            }
        }
    }
}

@Composable
private fun ProfileHeader(app:FitApp,account:Obj?) {
    val id=account?.optLong("avatarId") ?: 0
    val name=account?.str("nickname").orEmpty().ifBlank { account?.str("username").orEmpty().ifBlank { app.username } }
    Line(Modifier.fillMaxWidth().clickable { app.go("account") }.padding(vertical=4.dp)) {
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
private fun ProfileRow(app:FitApp,route:String,label:String,detail:String,last:Boolean=false) {
    Line(Modifier.fillMaxWidth().clickable { app.go(route) }.padding(vertical=14.dp)) {
        Label(label,bold=true)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            Label(detail, size = 13, color = Muted)
        }
        Icon(Icons.Rounded.ChevronRight,null,Modifier.size(17.dp),tint=Muted)
    }
    if(!last) HorizontalDivider(thickness = 0.5.dp, color = LineColor)
}

@Composable
private fun ProfileInfo(app:FitApp,route:String,label:String,value:String,hint:String) {
    Glass(onClick={ app.go(route) }) {
        Line {
            Label(label,Modifier.weight(1f),bold=true)
            Label(value,size=13)
            Icon(Icons.Rounded.ChevronRight,null,Modifier.size(17.dp),tint=Muted)
        }
        Label(hint,size=12,color=Muted)
    }
}
