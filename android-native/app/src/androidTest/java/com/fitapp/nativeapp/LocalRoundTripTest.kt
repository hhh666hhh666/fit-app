package com.fitapp.nativeapp

import android.graphics.Bitmap
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.*
import java.io.File
import java.time.LocalDateTime
import java.util.UUID

class LocalRoundTripTest : LocalAccountFixture() {
    private val screenshots get()=InstrumentationRegistry.getArguments().getString("snapshots")=="true"

    private fun capture(route:String) {
        if(!screenshots) return
        ui.waitForIdle()
        Thread.sleep(800)
        val screen=InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        try {
            val run = InstrumentationRegistry.getArguments().getString("sampleRun").orEmpty()
            val prefix = if (run.matches(Regex("T[0-9]+[a-z]?"))) "$run-" else ""
            val file=File(app.context.cacheDir,"sample-"+prefix+route.replace('/','-')+".png")
            file.outputStream().use { screen.compress(Bitmap.CompressFormat.PNG,100,it) }
        } finally { screen.recycle() }
    }

    private enum class ListVisit { READ, QUICK, DIRECT }

    private fun checkListReturn(route: String, url: String, detail: String, visit: ListVisit = ListVisit.READ) {
        val item = main { (get(url) as Arr).objects()[20] }
        val name = item.getString("name")
        val entry = if (route == "library") "动作库" else "食物库"
        val title = if (detail == "exercise-detail") "动作详情" else "食物详情"
        val content = if (route == "library") "练到哪里" else "主要营养"
        if (visit == ListVisit.DIRECT) main { go(route) } else {
            waitForLabel("我的")
            ui.onNodeWithText("我的").assertIsDisplayed().performClick()
            waitForLabel(entry)
            ui.onNode(hasText(entry) and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
        }
        val row = hasText(name) and hasClickAction()
        if (route == "foods") {
            val count = hasText(" 种", substring = true) and hasAnyAncestor(hasScrollToIndexAction())
            ui.waitUntil(15000) { ui.onAllNodes(count).fetchSemanticsNodes().isNotEmpty() }
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(row)
        } else {
            waitForLabel(name)
            ui.onNode(row).performScrollTo()
        }
        val before = ui.onNode(row).assertIsDisplayed().getUnclippedBoundsInRoot().top
        val list = main { stack.last() }
        check(list.route == route)
        repeat(if (visit == ListVisit.QUICK) 3 else 1) { round ->
            if (visit == ListVisit.DIRECT) {
                // 保留原先通过路由进入、只等标题就返回的时序，独立于真实点击路径。
                main { go(detail, item.getLong("id")) }
                ui.waitForIdle()
                waitForLabel(title)
                ui.waitForIdle()
                main { back() }
            } else {
                ui.onNode(row).assertIsDisplayed().performClick()
                if (route == "library" && item.optBoolean("archived")) {
                    waitForLabel("查看动作详情")
                    ui.onNodeWithText("查看动作详情").performClick()
                }
                val opened = main { stack.last() }
                check(opened.route == detail && opened.id == item.getLong("id"))
                if (visit == ListVisit.READ) waitForLabel(content)
                // 快速返回不等正文。转场时两页可能同时有返回键。
                ui.waitUntil(15000) {
                    ui.onAllNodesWithText(title).fetchSemanticsNodes().size == 1 &&
                        ui.onAllNodesWithContentDescription("返回").fetchSemanticsNodes().size == 1
                }
                ui.onNodeWithContentDescription("返回").assertIsDisplayed().performClick()
            }
            ui.waitUntil(15000) { ui.onAllNodesWithText(title).fetchSemanticsNodes().isEmpty() }
            // 食物库标题跟随列表滚动。两条路径都不再滚动，直接核对同一条目。
            if (route == "library") waitForLabel(entry)
            waitForLabel(name)
            ui.waitForIdle()
            check(main { stack.last().instance } == list.instance)
            ui.onNodeWithText(content).assertDoesNotExist()
            val after = ui.onNode(row).assertIsDisplayed().getUnclippedBoundsInRoot().top
            check(kotlin.math.abs((before - after).value) <= 1f) { "$route 第 ${round + 1} 轮 $before -> $after" }
        }
    }

    @Test fun exerciseListKeepsPositionAfterDetails() = fixture {
        checkListReturn("library", "/exercises", "exercise-detail")
    }

    @Test fun exerciseListKeepsPositionAfterDirectNavigation() = fixture {
        checkListReturn("library", "/exercises", "exercise-detail", ListVisit.DIRECT)
    }

    @Test fun exerciseListKeepsPositionOnRepeatedQuickReturns() = fixture {
        checkListReturn("library", "/exercises", "exercise-detail", ListVisit.QUICK)
    }

    @Test fun foodListKeepsPositionAfterDetails() = fixture {
        checkListReturn("foods", "/foods?lite=1&limit=100&offset=0&q=", "food-detail")
    }

    @Test fun previewCancellationLeavesThePlanIntact()=fixture {
        val hint = "点开计划先看编排，再决定开始"
        main { go("plans") }
        waitForLabel("还没有训练计划")
        ui.onNodeWithText(hint).assertDoesNotExist()
        main {
            val moves = (get("/exercises") as Arr).objects().map(Move::exercise)
                .filterNot { it.cardio }.take(4).map { it.copy(sets = listOf(Lift("20", "5"))) }
            post("/plans", planRequest("预览测试计划", moves))
        }
        waitForLabel("预览测试计划")
        val card = ui.onNodeWithText("预览测试计划").assertIsDisplayed()
        val note = ui.onNodeWithText(hint).assertIsDisplayed()
        check(note.getUnclippedBoundsInRoot().top >= card.getUnclippedBoundsInRoot().bottom)
        card.performClick()
        waitForLabel("开始训练")
        ui.onNodeWithText("4 个动作 · 开始前先看清练什么").assertIsDisplayed()
        ui.onNodeWithText("删除计划").assertDoesNotExist()
        capture("plan-preview")
        ui.onNodeWithText("开始训练").assertIsDisplayed().assertIsEnabled()
        ui.onNodeWithText("先不练").assertIsDisplayed().performClick()
        ui.onNodeWithText("先不练").assertDoesNotExist()
        ui.onNodeWithText("预览测试计划").assertIsDisplayed()
        main {
            check(readWorkout().active == null)
            check((get("/plans") as Arr).objects().single().str("name") == "预览测试计划")
            go("start")
        }
        waitForLabel("选择训练计划")
        ui.waitUntil(15000) { ui.onAllNodesWithText("训练计划").fetchSemanticsNodes().isEmpty() }
        waitForLabel("预览测试计划")
        ui.onNodeWithText(hint).assertDoesNotExist()
        main { back() }
        waitForLabel(hint)
    }

    @Test fun singleReadsSurviveConcurrentRefresh()=fixture {
        main {
            // Start on Main and invalidate before the suspended response can return to Main.
            suspend fun <T> duringRefresh(action:suspend ()->T):T = coroutineScope {
                val pending=async(start=CoroutineStart.UNDISPATCHED) { action() }
                check(!pending.isCompleted)
                refresh()
                pending.await()
            }
            val expectedAdmin=(request("GET","/account") as Obj).optBoolean("admin")
            check(duringRefresh { readChangesAdmin() }==expectedAdmin)
            duringRefresh { saveWaterStep(375) }
            check(actionSettings().getInt("waterStepMl")==375)
            val date=day.toString()
            check(duringRefresh { quickDrink(date) }==375)
            check((get("/diet?date=$date") as Obj).getJSONObject("water").getInt("ml")==375)
        }
    }

    @Test fun trainingBodyDiaryAndTabs()=fixture {
        var exerciseId=0L
        var foodId=0L
        var diaryId=0L
        val record=main {
            val now=System.currentTimeMillis()
            val ex=(get("/exercises") as Arr).objects().first { it.str("muscle")=="chest" }
            exerciseId=ex.getLong("id")
            foodId=(get("/foods?lite=1&limit=1&offset=0") as Arr).getJSONObject(0).getLong("id")
            val prior=revision
            post("/foods/$foodId/view")
            check(revision==prior)
            val move=Move(ex.getLong("id"),ex.getString("name"),"chest",sets=listOf(
                Lift("20","5",done=true,at=now-30000,seconds=30),Lift("20","5",done=true,at=now,seconds=30)))
            val session=Workout("晨间训练",now-60000,listOf(move))
            val state=changeTraining(starting=true) { it.start(session,now,null) }
            check(readWorkout().active!!.volume==200.0)
            val id=checkNotNull(finishTraining(state.version,now))
            check(readWorkout().active==null)
            check((get("/workouts/$id") as Obj).getString("title")==session.title)
            val time=LocalDateTime.now()
            post("/body",measurement(mapOf("weight" to "70"),false,time.minusMinutes(2)))
            post("/body",measurement(mapOf("weight" to "69"),false,time))
            check((get("/body") as Obj).getJSONObject("latest").getDouble("weight")==69.0)
            val entry=post("/diary",json("title" to "训练笔记","content" to "记录第一组",
                "writtenAt" to time.format(minuteFormat))) as Obj
            diaryId=entry.getLong("id")
            check((get("/diary/$diaryId") as Obj).str("content")=="记录第一组")
            post("/bowel",json("kind" to "stool"))
            post("/diet/water/drinks",json("date" to day.toString(),"ml" to 200,"time" to mealClock()))
            check((get("/diet?date=$day") as Obj).has("totals"))
            id
        }
        if(screenshots) {
            for(route in listOf("home","profile","stats","log","detail","library","plans","week",
                "diet","foods","recognition-log","body","bowel","diary","album","account","settings","trash",
                "agent","changelog","summary","exercise-detail","plan-edit","food-edit","food-detail",
                "recognition-log/stats","recognition-log/detail","diary-entry","eat-count","session")) {
                if(route=="session") main {
                    val now=System.currentTimeMillis()
                    val move=Move(exerciseId,"杠铃卧推","chest",sets=listOf(Lift("20","5"),Lift("20","5")))
                    changeTraining(starting=true) { it.start(Workout("晨间训练",now,listOf(move)),now,null) }
                }
                ui.runOnUiThread {
                    if(route in listOf("home","profile","stats","log")) app.tab(route)
                    else {
                        while(app.stack.size>1) app.back()
                        app.go(route, when(route) {
                            "detail","summary" -> record
                            "exercise-detail" -> exerciseId
                            "food-detail" -> foodId
                            "diary-entry" -> diaryId
                            "recognition-log/detail" -> 1L
                            else -> 0L
                        })
                    }
                }
                capture(route)
            }
        }
    }

    @Test fun rejectedLoginCanBeCorrectedAndLeavesNoPasswordAfterLogout() {
        Assume.assumeTrue(BuildConfig.API == "http://10.0.2.2:8083/api")
        ui.waitUntil(15000) { app.ready }
        Assume.assumeTrue(app.userId == 0L)
        val name = "login_" + UUID.randomUUID().toString().take(8)
        val password = UUID.randomUUID().toString().take(16)
        main { post("/auth/register", json("username" to name, "password" to password)) }
        val field = ui.onNodeWithContentDescription("密码")
        fun submit() = ui.onAllNodesWithText("登录").onLast().performScrollTo().performClick()
        try {
            waitForLabel(AccessNotice)
            ui.onNodeWithContentDescription("用户名").performScrollTo().performTextInput(name)
            field.performScrollTo().performTextInput("ab")
            submit()
            waitForLabel("请检查用户名格式，密码需为 6–64 位")
            field.performScrollTo().performTextReplacement("invalid-test-input")
            submit()
            waitForLabel("用户名或密码不正确")
            ui.onNodeWithText("用户名或密码不正确").performScrollTo().assertIsDisplayed()
            check(app.userId == 0L)
            ui.onNodeWithText("注册").performScrollTo().performClick()
            ui.onNodeWithText("至少 6 位").assertExists()
            ui.onNodeWithText("用户名或密码不正确").assertDoesNotExist()
            ui.onNodeWithText("登录").performClick()
            field.performScrollTo().performTextInput(password)
            submit()
            ui.waitUntil(15000) { app.userId != 0L && ui.onAllNodesWithText(AccessNotice).fetchSemanticsNodes().isEmpty() }
            ui.runOnUiThread { app.logout() }
            waitForLabel(AccessNotice)
            ui.onNodeWithText("至少 6 位").assertExists()
            ui.onNodeWithText(name).assertDoesNotExist()
        } finally {
            ui.runOnUiThread { if (app.userId != 0L) app.logout() }
        }
    }

    @Test fun sessionAndDraftIsolation()=fixture {
        val owner=app.userId
        main {
            store("draft-test","first")
            setPref("homeStyle","classic")
            logout()
            val other=post("/auth/register",json("username" to "next_"+UUID.randomUUID().toString().take(8),
                "password" to UUID.randomUUID().toString().take(16))) as Obj
            login(other)
            check(userId!=owner && load("draft-test")==null && pref("homeStyle").isEmpty())
            login(other.put("token","expired-test-session"))
            val error=runCatching { request("GET","/account") }.exceptionOrNull()
            check(error is ApiError && error.code==401 && userId==0L)
        }
    }

    @Test fun weeklyPlanRestAndClearFollowTodayWithoutStartingTraining() = fixture {
        val weekday = main {
            val exercise = (get("/exercises") as Arr).objects().first { it.str("muscle") == "chest" }
            val move = Move.exercise(exercise).copy(sets = listOf(Lift("20", "5")))
            post("/plans", planRequest("今日模板", listOf(move)))
            go("week")
            "周" + "一二三四五六日"[day.dayOfWeek.value - 1]
        }
        fun select(option: String, expected: String, recommendation: String) {
            waitForLabel(weekday)
            ui.onNodeWithText(weekday).performScrollTo().performClick()
            waitForLabel("清空安排")
            ui.onAllNodesWithText(option).onLast().performClick()
            ui.waitUntil(15000) { ui.onAllNodesWithText("清空安排").fetchSemanticsNodes().isEmpty() }
            main { back(); go("week") }
            waitForLabel(weekday)
            ui.onNodeWithText(weekday).assert(hasText(expected))
            main {
                val days = (get("/schedule") as Arr).objects()
                val plans = (get("/plans") as Arr).objects()
                check(todayPlan(day, days, plans) == "$weekday · $recommendation")
                check(readWorkout().active == null)
            }
        }
        select("今日模板", "今日模板", "今天 · 今日模板")
        select("休息", "休息", "今天休息")
        select("清空安排", "未安排", "今天没有安排")
    }

    @Test fun reversedPhotoCallbacksFollowTheEditedDraftAndStayDiscarded() = fixture {
        val original = main {
            val existing = post("/diary", json("title" to "另一篇", "content" to "原文",
                "writtenAt" to LocalDateTime.now().minusMinutes(1).format(minuteFormat))) as Obj
            val first = draftFor(app, 0L)
            first.edit(androidx.compose.ui.text.input.TextFieldValue("正文"))
            val marks = List(4) { first.positions.track(2) }
            first.edit(androidx.compose.ui.text.input.TextFieldValue("新增正文"))
            val second = draftFor(app, existing.getLong("id"))
            for (index in 2 downTo 0) first.insert(marks[index], photoMarkdown("diary", index + 1L))
            check(first.value.text.lines().filter { it.startsWith("![") } ==
                (1L..3L).map { photoMarkdown("diary", it) })
            check(first.value.text.startsWith("新增正文\n") && second.value.text == "原文" && !second.dirty)
            check(draftFor(app, 0L) === first)
            first.at = LocalDateTime.now().plusDays(1)
            first.save()
            check(!first.saving && first.current)
            first.at = LocalDateTime.now().minusMinutes(1)
            first.title = "长".repeat(51)
            first.save()
            check(!first.saving && first.current)
            first.discard()
            first to marks.last()
        }
        ui.waitUntil(15000) { !original.first.current }
        main {
            original.first.insert(original.second, photoMarkdown("diary", 4L))
            check(load(draftKey(0L)) == null)
            check(draftFor(app, 0L).value.text.isEmpty())
        }
    }

    @Test fun deletedWorkoutReferenceLeavesMealsAndEditableDiaryIntact() = fixture {
        val (id, refs) = main {
            val food = (get("/foods?lite=1&limit=1&offset=0") as Arr).getJSONObject(0)
            post("/diet/meals", mealPayload(food, 50.0, day.toString(), "breakfast", "", false))
            val exercise = (get("/exercises") as Arr).objects().first { it.str("muscle") == "chest" }
            val now = System.currentTimeMillis()
            val move = Move.exercise(exercise).copy(sets = listOf(Lift("20", "5")))
            val workout = Workout("引用样本", now - 60000, listOf(move)).complete(0, now)
            val state = changeTraining(starting = true) { it.start(workout, now, null) }
            val record = checkNotNull(finishTraining(state.version, now))
            val candidates = (get("/diary/refs/candidates?date=$day") as Arr).objects()
            val selected = listOf("workout", "meal", "day").map { kind ->
                candidates.single { it.str("kind") == kind }
            }
            go("diary-entry")
            record to selected
        }
        waitForLabel("写日记")
        for (ref in refs) {
            ui.onNodeWithText("引用记录").performScrollTo().performClick()
            waitForLabel(refTitle(ref))
            ui.onNodeWithText(refTitle(ref)).performScrollTo().performClick()
            ui.waitUntil(15000) { memoryDraft(app, 0L)?.value?.text?.contains(refMarkdown(ref)) == true }
        }
        ui.onNodeWithText("预览").performClick()
        waitForLabel(refDescription(refs.first()))
        main { delete("/workouts/$id") }
        val missing = refTitle(refs.first()) + " · 记录已删除"
        waitForLabel(missing)
        refs.drop(1).forEach { ui.onNodeWithText(refTitle(it)).assertHasClickAction() }
        ui.onNodeWithText(missing).assertHasNoClickAction()
        ui.onNodeWithText("编辑").performClick()
        val body = main { draftFor(app, 0L).value.text + "继续记录" }
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement(body)
        main {
            val draft = draftFor(app, 0L)
            check(draft.value.text == body && refs.all { refMarkdown(it) in body })
            draft.save()
        }
        ui.waitUntil(15000) { app.stack.last().id > 0L && app.stack.last().route == "diary-entry" }
        waitForLabel(missing)
        waitForLabel("继续记录")
        main { check((get("/diary/${stack.last().id}") as Obj).str("content") == body) }
    }

    @Test fun diaryLengthLimitsPreserveDraftAndAllowCorrectionAtTheBoundary() = fixture {
        val title = "题".repeat(50)
        val content = "正文".repeat(10000)
        main { go("diary-entry") }
        waitForLabel("写日记")
        val fields = ui.onAllNodes(hasSetTextAction())
        fields[0].performTextReplacement(title)
        fields[0].performTextReplacement(title + "超")
        main { check(draftFor(app, 0L).title == title) }
        fields[1].performTextReplacement(content + "超")
        waitForLabel("20001 / 20000")
        main {
            val draft = draftFor(app, 0L)
            draft.save()
            check(draft.current && !draft.saving && draft.value.text == content + "超")
        }
        fields[1].performTextReplacement(content)
        waitForLabel("20000 / 20000")
        main {
            val draft = draftFor(app, 0L)
            val time = draft.at
            draft.at = time.plusDays(1)
            draft.save()
            check(!draft.saving && draft.current && draft.title == title && draft.value.text == content)
            draft.at = time
            draft.save()
        }
        ui.waitUntil(30000) { app.stack.last().id > 0L && app.stack.last().route == "diary-entry" }
        main {
            val entry = get("/diary/${stack.last().id}") as Obj
            check(entry.str("title") == title && entry.str("content") == content)
            check(load(draftKey(0L)) == null)
        }
    }

    @Test fun diaryAppendsAtBottomAndPreservesSelectionUntilFilterChanges() = fixture {
        main {
            repeat(21) { i ->
                post("/diary", json("title" to "分页日记$i", "content" to "合成样本",
                    "writtenAt" to LocalDateTime.now().format(minuteFormat)))
            }
            go("diary")
        }
        waitForLabel("加载更多")
        val titles = ui.onAllNodesWithText("分页日记", substring = true)
        titles.onFirst().performTouchInput { longClick() }
        waitForLabel("已选 1 项")
        ui.onNodeWithText("全选").performClick()
        waitForLabel("已选 20 项")
        ui.onNodeWithText("加载更多").performScrollTo()
        ui.waitUntil(15000) { titles.fetchSemanticsNodes().size == 21 }
        ui.onNodeWithText("已选 20 项").assertIsDisplayed()
        ui.onNodeWithText("全选").performClick()
        waitForLabel("已选 21 项")
        ui.onNodeWithText("取消全选").performClick()
        waitForLabel("已选 0 项")
        ui.onNodeWithText("全选").performClick()
        ui.onNode(hasSetTextAction()).assertIsDisplayed().performTextReplacement("分页日记20")
        waitForLabel("分页日记20")
        ui.onNodeWithText("已选 21 项").assertDoesNotExist()
        ui.onNodeWithText("写一篇").assertIsDisplayed()
    }

    @Test fun diarySearchAndBatchDeleteCancellationPreserveBothEntries() = fixture {
        val ids = main {
            val created = listOf("山间", "湖边").map { title ->
                val row = post("/diary", json("title" to title, "content" to "合成样本",
                    "writtenAt" to LocalDateTime.now().minusMinutes(1).format(minuteFormat))) as Obj
                row.getLong("id")
            }
            go("diary")
            created
        }
        waitForLabel("山间")
        ui.onNode(hasSetTextAction()).performTextReplacement("不存在的样本")
        waitForLabel("没有搜到相关日记")
        ui.onNode(hasSetTextAction()).performTextReplacement("湖边")
        waitForLabel("湖边")
        ui.onNodeWithText("山间").assertDoesNotExist()
        ui.onNode(hasSetTextAction()).performTextClearance()
        waitForLabel("山间")
        ui.onNodeWithText("山间").performScrollTo().performTouchInput { longClick() }
        ui.onNodeWithText("全选").performClick()
        ui.onNodeWithText("删除").performClick()
        waitForLabel("删除 2 篇日记？")
        ui.onNode(isToggleable() and hasText("同时删除仅由这些日记引用的日记图片"))
            .assertIsOff().performClick().assertIsOn()
        ui.onAllNodesWithContentDescription("关闭").onLast().performClick()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithContentDescription("上个月").performClick()
        waitForLabel("这个月还没有写日记")
        ui.onNodeWithContentDescription("下个月").performClick()
        waitForLabel("湖边")
        main { ids.forEach { check((get("/diary/$it") as Obj).str("content") == "合成样本") } }
    }

    @Test fun recognitionMissingDetailIsTerminalAndUsageRangesRemainEmpty() = fixture {
        main { go("recognition-log/detail", 999999L) }
        waitForLabel("找不到这条识别记录")
        ui.onNodeWithText("重试").assertDoesNotExist()
        main { back(); go("recognition-log/stats") }
        for (range in listOf("本月", "近 7 天", "全部")) {
            waitForLabel(range)
            ui.onNodeWithText(range).performClick().assertIsSelected()
            waitForLabel("这段时间暂无识别记录")
        }
    }

    @Test fun libraryBulkSelectionOnlyTogglesEligibleMatches() = fixture {
        main {
            for (name in listOf("合成甲一", "合成甲二", "合成乙")) {
                post("/exercises", json("name" to name, "muscle" to "chest"))
            }
            go("library")
        }
        waitForLabel("搜索动作（中英文都行）")
        val search = ui.onNode(hasSetTextAction())
        search.performTextReplacement("合成甲")
        waitForLabel("合成甲一")
        ui.onNodeWithText("合成甲一").performTouchInput { longClick() }
        waitForLabel("已选 1 项")
        ui.onNodeWithText("＋ 新增").assertDoesNotExist()
        ui.onNodeWithText("合成甲一").assertIsOn()
        ui.onNodeWithText("合成甲二").assertIsOff()
        ui.onNodeWithText("全选").performClick()
        waitForLabel("已选 2 项")
        search.performTextReplacement("合成乙")
        ui.onNodeWithText("全选").performClick()
        waitForLabel("已选 3 项")
        ui.onNodeWithText("取消全选").performClick()
        waitForLabel("已选 2 项")
        ui.onNodeWithText("清空").performClick()
        ui.onNodeWithText("全选").performClick()
        waitForLabel("已选 3 项")
        // Open the keyboard before deletion. Dismissing the dialog must not move the
        // selection bar back above the IME or take a second tap to clear all three.
        search.performTouchInput { click() }
        val decor = ui.activity.window.decorView
        fun imeVisible() = ViewCompat.getRootWindowInsets(decor)?.isVisible(WindowInsetsCompat.Type.ime())
        ui.waitUntil(5000) { imeVisible() == true }
        ui.onNodeWithText("删除").assertIsDisplayed().performClick()
        waitForLabel("删除 3 个动作？")
        ui.onNode(hasText("取消") and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(5000) {
            ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() &&
                ui.activity.hasWindowFocus() && imeVisible() == false
        }
        search.assertIsNotFocused()
        ui.onNodeWithText("已选 3 项").assertIsDisplayed()
        ui.onNodeWithText("取消全选").assertIsDisplayed().performClick()
        ui.waitForIdle()
        check(ui.onAllNodesWithText("已选 3 项").fetchSemanticsNodes().isEmpty()) { "Selection still includes all three" }
        ui.onNodeWithText("已选 0 项").assertIsDisplayed()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("＋ 新增").assertIsDisplayed()
        main { check((get("/exercises") as Arr).objects().count { it.str("name").startsWith("合成") } == 3) }
    }

    @Test fun planEditorCommitsOrderedSelectionAndKeepsReplacementSingle() = fixture {
        val names = listOf("有序甲", "有序乙", "有序丙")
        main {
            names.forEach { post("/exercises", json("name" to it, "muscle" to "chest")) }
            go("plan-edit")
        }
        waitForLabel("计划名称")
        // 先用真实点击展开输入法，避免在键盘挤压视口的过程中按旧坐标点添加。
        val decor = ui.activity.window.decorView
        fun imeVisible() = ViewCompat.getRootWindowInsets(decor)?.isVisible(WindowInsetsCompat.Type.ime())
        val title = ui.onNode(hasSetTextAction() and hasText("计划名称"))
        title.assertIsDisplayed().performTouchInput { click() }
        ui.waitUntil(5_000) { ui.activity.hasWindowFocus() && imeVisible() == true }
        title.assertIsFocused().performTextReplacement("顺序测试")
        ui.onNodeWithText("从动作库添加第一个动作").performScrollTo().assertIsDisplayed().performClick()
        try {
            waitForLabel("搜索动作（中英文都行）")
        } catch (failure: ComposeTimeoutException) {
            val picker = ui.onAllNodesWithText("选择动作").fetchSemanticsNodes().isNotEmpty()
            throw AssertionError("picker=$picker ime=${imeVisible()} focus=${ui.activity.hasWindowFocus()}", failure)
        }
        ui.onNode(hasSetTextAction() and hasText("搜索动作（中英文都行）")).performTextReplacement("有序")
        waitForLabel("有序丙")
        ui.onNodeWithText("多选").performClick()
        ui.onNodeWithText("有序乙").performScrollTo().performClick()
        ui.onNodeWithText("取消多选").performClick()
        waitForLabel("点选动作后返回")
        ui.onNodeWithText("多选").performClick()
        ui.onNodeWithText("按顺序添加 0 个动作").assertIsNotEnabled()
        for (i in listOf(2, 1, 1, 0, 1)) {
            ui.onNodeWithText(names[i]).performScrollTo().performClick()
        }
        ui.onNodeWithText("按顺序添加 3 个动作").performClick()
        // The editor can recompose before the modal window has released input focus.
        fun waitForEditor() {
            ui.waitUntil(5000) {
                ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() && ui.activity.hasWindowFocus()
            }
        }
        waitForEditor()
        waitForLabel("替换")
        ui.onNode(hasSetTextAction() and hasText("顺序测试")).assertIsNotFocused()
        ui.waitUntil(5_000) { imeVisible() == false }
        ui.onNodeWithText("替换").assertIsDisplayed().performClick()
        waitForLabel("选择动作")
        ui.onNodeWithText("多选").assertDoesNotExist()
        ui.onAllNodesWithContentDescription("关闭").onLast().performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("选择动作").fetchSemanticsNodes().isEmpty() }
        waitForEditor()
        ui.onNodeWithText("保存计划").assertIsDisplayed().performClick()
        ui.waitUntil(15000) { ui.onAllNodesWithText("保存计划").fetchSemanticsNodes().isEmpty() }
        main {
            val saved = (get("/plans") as Arr).objects().single()
            val details = get("/plans/${saved.getLong("id")}") as Obj
            check(details.arr("exercises").objects().map { it.str("name") } == listOf("有序丙", "有序甲", "有序乙"))
        }
    }

    @Test fun exerciseLibrarySearchAndPickerCancellationDoNotChangeThePlan() = fixture {
        main {
            // A clean service need not have the optional bilingual catalogue installed.
            post("/exercises", json("name" to "Fixture Bench Press", "muscle" to "chest"))
            go("library")
        }
        waitForLabel("搜索动作（中英文都行）")
        ui.onNode(hasSetTextAction()).performTextReplacement("nosuchaction123")
        waitForLabel("没有匹配的动作")
        ui.onNodeWithText("清空").performClick()
        waitForLabel("搜索动作（中英文都行）")
        ui.onNodeWithText("清空").assertDoesNotExist()
        ui.onNodeWithText("没有匹配的动作").assertDoesNotExist()
        ui.onNode(hasSetTextAction()).performTextReplacement("BENCH press")
        waitForLabel("Fixture Bench Press")
        main { back(); go("plan-edit") }
        waitForLabel("从动作库添加第一个动作")
        ui.onNodeWithText("从动作库添加第一个动作").performScrollTo().performClick()
        waitForLabel("点选动作后返回")
        ui.onAllNodesWithContentDescription("关闭").onLast().performClick()
        ui.onNodeWithText("从动作库添加第一个动作").assertExists()
        main { check((get("/plans") as Arr).length() == 0) }
    }

    @Test fun bowelDistributionKeepsTypesAndHourlyTotalsSeparate() = fixture {
        main {
            for ((kind, field) in listOf("stool" to "bristol", "urine" to "color")) {
                for (n in 1..7) {
                    val time = LocalDateTime.now().minusMinutes(n * 2L).format(minuteFormat)
                    val entry = post("/bowel", json("kind" to kind, "occurredAt" to time,
                        field to n, "note" to "样本$n")) as Obj
                    check(entry.optInt(field) == n)
                }
            }
            val stats = get("/bowel/stats?days=7") as Obj
            for (kind in listOf("stool", "urine")) {
                val info = stats.obj(kind)
                check(info.getInt("count") == 7)
                check((0..23).sumOf { info.arr("hours").getInt(it) } == 7)
            }
            for (field in listOf("color", "bristol")) {
                val values = stats.arr(field)
                check(values.length() == 7 && (0..6).all { values.getInt(it) == 1 })
            }
            go("bowel")
        }
        waitForLabel("一天里的钟点")
        ui.onNodeWithText("30 天").assertIsSelected()
        ui.onNodeWithText("7 天").performScrollTo().performClick().assertIsSelected()
        waitForLabel("一天里的钟点")
        ui.onNodeWithText("大便形态").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("小便颜色").performScrollTo().assertIsDisplayed()
    }

    @Test fun counterRequiresWeightBeforeConfirmingALongUnit() = fixture {
        main {
            val food = CountFood(json("name" to "合成零食"), count = 123, unit = "独立包装")
            store("meal-counter", Eating(day.toString(), "08:00", "breakfast", listOf(food)).draft())
            go("eat-count")
        }
        waitForLabel("123独立包装")
        ui.onNodeWithContentDescription("合成零食加一").performScrollTo().assertIsDisplayed().performClick()
        waitForLabel("124独立包装")
        ui.onNodeWithText("吃完了").performClick()
        waitForLabel("一独立包装多少 g")
        ui.onNodeWithText("确认记下").assertDoesNotExist()
        main { check(loadCounter()?.counted?.single()?.count == 124) }
    }

    @Test fun counterKeepsTotalsBesideFinishWhileScrolling() = fixture {
        main {
            val foods = List(8) { i ->
                CountFood(json("name" to "合成食物$i", "kcal" to 100), count = 1, piece = 10.0)
            }
            store("meal-counter", Eating(day.toString(), "08:00", "breakfast", foods).draft())
            go("eat-count")
        }
        waitForLabel("80 大卡")
        val finish = ui.onNodeWithText("吃完了")
        val bounds = finish.assertIsDisplayed().getUnclippedBoundsInRoot()
        ui.onNodeWithText("合成食物7").performScrollTo()
        ui.onNodeWithText("80 大卡").assertIsDisplayed()
        check(bounds == finish.getUnclippedBoundsInRoot())
        ui.onNodeWithContentDescription("合成食物7加一").performScrollTo().performClick()
        waitForLabel("90 大卡")
        ui.onNodeWithText("撤销").assertDoesNotExist()
        ui.onNodeWithText("合成食物7").performScrollTo().performTouchInput { longClick() }
        ui.onNodeWithText("撤销").performScrollTo().performClick()
        waitForLabel("80 大卡")
        finish.performClick()
        waitForLabel("记进早餐")
        ui.onNodeWithText("确认记下").performScrollTo().assertIsDisplayed()
        main { check(loadCounter()?.counted?.map { it.count } == List(8) { 1 }) }
    }

    @Test fun manualFoodKeepsPortionsAheadOfCoverAndRecognition() = fixture {
        main { go("food-edit") }
        waitForLabel("常用份（可选）")
        fun top(label: String) = ui.onNodeWithText(label).getUnclippedBoundsInRoot().top
        check(top("常用份（可选）") < top("图片（选填）"))
        check(top("图片（选填）") < top("拍营养成分表，自动填写"))
        ui.onNodeWithText("每 100ml").performScrollTo().performClick().assertIsSelected()
        ui.onNodeWithText("瓶").performScrollTo().performClick().assertIsSelected()
        ui.onNodeWithText("一瓶多少（ml）").assertExists()
        ui.onNodeWithText("自定义").performScrollTo().performClick()
        ui.onNode(hasSetTextAction() and hasText("自己填单位，如：只")).performTextReplacement("小罐")
        ui.onNodeWithText("一小罐多少（ml）").assertExists()
        ui.onNodeWithText("每 100g").performScrollTo().performClick()
        ui.onNodeWithText("一小罐多少（g）").assertExists()
        ui.onNodeWithText("保存").assertIsDisplayed()
        main { check((get("/foods/count") as Obj).optInt("mine", -1) == 0) }
    }

    @Test fun cancellingHighEnergyWarningKeepsNameAliasesAndNutrition() = fixture {
        main { go("food-edit") }
        waitForLabel("食物名称")
        ui.onNode(hasSetTextAction() and hasText("如：鸡胸肉（生）")).performTextReplacement("热量校验")
        ui.onNode(hasSetTextAction() and hasText("别名，逗号分隔 · 最多 10 个")).performTextReplacement("样本甲,样本乙")
        for (state in listOf("生重", "熟重")) {
            ui.onNodeWithText(state).performScrollTo().assertIsDisplayed().performClick().assertIsSelected()
        }
        for (value in listOf("901", "5", "2", "3", "0")) {
            ui.onAllNodes(hasSetTextAction() and hasText("—")).onFirst().performScrollTo().performTextReplacement(value)
            ui.onNode(hasSetTextAction() and hasText(value)).assertExists()
        }
        ui.onNodeWithText("保存").performClick()
        waitForLabel("确认每百克热量")
        ui.onNodeWithText("取消").performClick()
        listOf("热量校验", "样本甲,样本乙", "901").forEach { value ->
            ui.onNode(hasSetTextAction() and hasText(value)).assertExists()
        }
        main { check((get("/foods/count") as Obj).optInt("mine", -1) == 0) }
    }

    @Test fun agentGuideRemainsReachableWithoutGeneratingACredential() = fixture {
        main { go("agent") }
        waitForLabel("还没有令牌")
        ui.onNodeWithText("刷新").assertDoesNotExist()
        waitForLabel("接口文档")
        ui.onNodeWithText("复制全文").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("鉴权").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("食物营养字段").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("复制基址").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("生成令牌").performScrollTo().performClick()
        waitForLabel("生成令牌？")
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("复制令牌").assertDoesNotExist()
        main { check(!(get("/agent/token") as Obj).optBoolean("exists", true)) }
    }

    @Test fun agentAccessIsShownOnceAndRevokedOnTheDisposableAccount() = fixture {
        main { go("agent") }
        waitForLabel("还没有令牌")
        waitForLabel("接口文档")
        ui.onNodeWithText("接口文档").performScrollTo().assertIsDisplayed()
        try {
            ui.onNodeWithText("生成令牌").performScrollTo().performClick()
            waitForLabel("生成令牌？")
            ui.onNodeWithText("生成").performClick()
            // Check controls only. Never copy, log or capture the generated credential.
            waitForLabel("复制令牌")
            waitForLabel("已生成，尚未使用")
            main { back() }
            ui.waitUntil(15000) { ui.onAllNodesWithText("外部 agent").fetchSemanticsNodes().isEmpty() }
            main { go("agent") }
            waitForLabel("吊销")
            ui.onNodeWithText("刷新").performScrollTo().performClick()
            waitForLabel("吊销")
            ui.onNodeWithText("复制令牌").assertDoesNotExist()
            ui.onNodeWithText("吊销").performScrollTo().performClick()
            waitForLabel("吊销令牌？")
            ui.onNodeWithText("吊销令牌").performClick()
            waitForLabel("还没有令牌")
            main { check(!(get("/agent/token") as Obj).optBoolean("exists", true)) }
        } finally {
            main {
                if ((get("/agent/token") as Obj).optBoolean("exists")) delete("/agent/token")
            }
        }
    }

    private fun startFromHome(done: Int, pending: Boolean = false) {
        main {
            val exercise = (get("/exercises") as Arr).objects().first { it.str("muscle") == "chest" }
            val now = System.currentTimeMillis()
            val move = Move.exercise(exercise).copy(sets = List(2) { Lift("20", "5") })
            var work = Workout("中钮测试", now - 60000, listOf(move), kcal = "55")
            repeat(done) { work = work.complete(it, now - 30000 + it * 15000) }
            changeTraining(starting = true) {
                val state = it.start(work, now, null)
                if (pending) state.freeze(now) else state
            }
        }
    }

    private fun longPressResume() {
        ui.waitUntil(15000) { ui.onAllNodesWithContentDescription("继续训练").fetchSemanticsNodes().size == 1 }
        ui.waitUntil(5000) { ui.activity.hasWindowFocus() }
        ui.waitForIdle()
        ui.onNodeWithContentDescription("继续训练").assertIsDisplayed()
            .performTouchInput { longClick(durationMillis = 900L) }
        waitForLabel("训练进行中")
        ui.onNodeWithText("开新训练").assertDoesNotExist()
    }

    private fun requestEndFromTab(title: String, route: String = "home") {
        ui.onNodeWithText("结束训练").performClick()
        waitForLabel(title)
        main { check(stack.single().route == route) }
        ui.onNodeWithText("加一组").assertDoesNotExist()
    }

    private fun cancelEndFromHome() {
        ui.onNodeWithText("取消").performClick()
        ui.waitUntil(5000) { ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() && ui.activity.hasWindowFocus() }
        main { check(stack.single().route == "home") }
        ui.onNodeWithContentDescription("继续训练").assertIsDisplayed()
    }

    @Test fun longPressWithNoSetsRequiresConfirmationAndKeepsProgressOnContinue() = fixture {
        startFromHome(0)
        val before = main { readWorkout().encode() }
        longPressResume()
        ui.onNodeWithText("中钮测试 · 已完成 0/2 组").assertIsDisplayed()
        capture("resume-choice")
        ui.onNodeWithText("继续上次").performClick()
        waitForLabel("加一组")
        ui.onNodeWithText("结束本次训练？").assertDoesNotExist()
        main {
            check(stack.last().route == "session")
            back()
        }
        longPressResume()
        requestEndFromTab("结束本次训练？")
        ui.onNodeWithText("还没完成任何一组。\n本次不记训练，也不计消耗。").assertExists()
        capture("resume-end")
        cancelEndFromHome()
        main { check(readWorkout().encode() == before) }

        ui.onNodeWithText("我的").performClick()
        waitForLabel("动作库")
        ui.onNode(hasText("我的") and isSelected()).assertIsDisplayed()
        ui.waitForIdle()
        longPressResume()
        requestEndFromTab("结束本次训练？", "profile")
        ui.onNodeWithText("确认结束").performClick()
        ui.waitUntil(15000) { app.pref("activeWorkout").isEmpty() }
        ui.onNodeWithContentDescription("开始训练").assertIsDisplayed()
        main {
            check(stack.single().route == "profile")
            val after = readWorkout()
            check(after.active == null && after.abandoned.isEmpty() && after.result == null)
            check((get("/workouts?offset=0&limit=20") as Arr).length() == 0)
        }
    }

    @Test fun longPressSavesOnlyCompletedSetsAfterConfirmation() = fixture {
        startFromHome(1)
        longPressResume()
        ui.onNodeWithText("中钮测试 · 已完成 1/2 组").assertIsDisplayed()
        requestEndFromTab("提前结束训练？")
        ui.onNodeWithText("还有 1 组未完成。\n只保存已完成的 1 组。").assertExists()
        ui.onNodeWithText("取消").assertIsDisplayed()
        capture("resume-partial")
        ui.onNodeWithText("保存并结束").performClick()
        ui.waitUntil(15000) {
            val route = app.stack.last().route
            check(route != "session")
            route == "summary"
        }
        main {
            check(stack.map { it.route } == listOf("home", "summary"))
            val id = (get("/workouts?offset=0&limit=20") as Arr).objects().single().getLong("id")
            check(stack.last().id == id)
            val record = get("/workouts/$id") as Obj
            check(record.arr("blocks").objects().single().arr("sets").length() == 1)
            val after = readWorkout()
            check(after.active == null && after.abandoned.isEmpty() && after.result == id)
        }
    }

    @Test fun longPressStillAsksWhenAllSetsDone() = fixture {
        startFromHome(2)
        val before = main { readWorkout().encode() }
        longPressResume()
        requestEndFromTab("结束本次训练？")
        ui.onNodeWithText("已完成全部 2 组。\n结束后将保存到训练日志。").assertExists()
        ui.onNodeWithText("保存并结束").assertIsDisplayed()
        capture("resume-all")
        cancelEndFromHome()
        main {
            val after = readWorkout()
            check(after.active?.doneCount == 2 && after.encode() == before)
        }
    }

    @Test fun longPressNeverResubmitsAnUnverifiedWorkout() = fixture {
        startFromHome(1, pending = true)
        val before = main { readWorkout().encode() }
        longPressResume()
        requestEndFromTab("结果待核实")
        ui.onNodeWithText("结束").assertDoesNotExist()
        ui.onNodeWithText("保存并结束").assertDoesNotExist()
        ui.onNodeWithText("确认结束").assertDoesNotExist()
        ui.onNodeWithText("刷新记录").assertDoesNotExist()
        ui.onNodeWithText("去核对").assertIsDisplayed().performClick()
        waitForLabel("刷新记录")
        main {
            check(stack.last().route == "session")
            val after = readWorkout()
            check(after.pending != null && after.encode() == before)
            check((get("/workouts?offset=0&limit=20") as Arr).length() == 0)
        }
    }

    @Test fun cancellingConflictingPlanAndReturningFromExerciseKeepTheActiveSession() = fixture {
        val started = main {
            val exercise = (get("/exercises") as Arr).objects().first { it.str("muscle") == "chest" }
            val move = Move.exercise(exercise).copy(sets = listOf(Lift("22.5", "6")))
            val plan = post("/plans", planRequest("冲突样本", listOf(move))) as Obj
            val id = plan.getLong("id")
            put("/schedule/0", scheduleRequest(id))
            val time = System.currentTimeMillis()
            changeTraining(starting = true) { it.start(Workout("保留本次", time, listOf(move)), time, null) }
            go("plans")
            time
        }
        waitForLabel("冲突样本")
        ui.onNodeWithText("冲突样本").performClick()
        waitForLabel("开始训练")
        ui.onNodeWithText("开始训练").assertIsDisplayed().performClick()
        waitForLabel("已有训练进行中")
        ui.onNodeWithText("已完成 0 组 · 已练", substring = true).assertExists()
        ui.onNodeWithText("开新训练").performScrollTo().performClick()
        waitForLabel("移入回收站并开新训练？")
        ui.onNodeWithText("取消").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("移入回收站并开新训练？").fetchSemanticsNodes().isEmpty() }
        main { check(readWorkout().active?.startedAt == started) }
        ui.onAllNodesWithContentDescription("关闭").onLast().performClick()
        main {
            val before = requireNotNull(readWorkout().active)
            check(before.startedAt == started && before.title == "保留本次")
            val plan = (get("/plans") as Arr).objects().single().getLong("id")
            delete("/plans/$plan")
            check((get("/schedule") as Arr).objects().none { it.optLong("planId") == plan })
            back()
            go("session")
        }
        waitForLabel("要领")
        ui.onNodeWithText("结束训练").performClick()
        waitForLabel("结束本次训练？")
        ui.onNodeWithText("结束").assertIsDisplayed()
        ui.onNodeWithText("继续").performClick()
        ui.waitUntil(5000) { ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() && ui.activity.hasWindowFocus() }
        ui.onNodeWithText("要领").performScrollTo().performClick()
        // 路由先于转场更新。等详情内容出现后再通过页面返回，避免点到退出中的训练页。
        waitForLabel("练到哪里")
        ui.onNodeWithText("动作详情").assertIsDisplayed()
        ui.onNodeWithContentDescription("返回").assertIsDisplayed().performClick()
        ui.waitUntil(15000) { ui.onAllNodesWithText("动作详情").fetchSemanticsNodes().isEmpty() }
        waitForLabel("编辑本次计划")
        ui.onNodeWithText("编辑本次计划").performScrollTo().assertIsDisplayed().performClick()
        waitForLabel("编辑本次训练")
        waitForLabel("＋ 添加动作")
        ui.onNodeWithText("＋ 添加动作").performScrollTo().performClick()
        waitForLabel("选择动作")
        ui.onAllNodesWithContentDescription("关闭").onLast().performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("选择动作").fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithContentDescription("返回").performClick()
        waitForLabel("加一组")
        main {
            val after = requireNotNull(readWorkout().active)
            check(after.startedAt == started && after.block.sets.single().weight == "22.5")
        }
    }

    @Test fun breakfastSearchPortionsAndSummaryStayReachable() = fixture {
        val title = "早餐小方糕"
        main {
            val fields = mapOf("name" to title, "unit" to "g", "kcal" to "120",
                "protein" to "5", "fat" to "2", "carb" to "20", "sodium" to "3",
                "portionGrams" to "50", "portionLabel" to "块")
            post("/foods", foodWritePayload(fields))
            go("diet", arg = "breakfast")
        }
        waitForLabel("搜索食物库")
        waitForLabel("拍照记录这一餐")
        ui.onNodeWithText("AI 识别").assertIsDisplayed()
        ui.onNodeWithText("合计 0 大卡").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("还没有记录").assertExists()
        ui.onNodeWithText("本餐合计").assertDoesNotExist()
        ui.onNodeWithText("完成").assertDoesNotExist()
        ui.onNodeWithText("更多").assertDoesNotExist()
        ui.onNodeWithText("拍照记录这一餐").performScrollTo()
        capture("meal-open")
        ui.onNode(hasSetTextAction()).performTextInput(title)
        val add = hasContentDescription("记一份$title")
        ui.waitUntil(15000) { ui.onAllNodes(add).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("AI 识别").performScrollTo().performClick()
        waitForLabel("给 AI 一点提示（选填）")
        ui.onNodeWithText("拍照记录这一餐").assertExists()
        ui.onNodeWithText("合计 0 大卡").assertExists()
        ui.onNodeWithText("取消").performScrollTo().performClick()
        ui.waitUntil(15000) { ui.onAllNodes(add).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).assertTextContains(title)
        ui.onNode(add).performScrollTo().performClick()
        waitForLabel("添加")
        ui.onNodeWithText("块").assertIsSelected()
        ui.onNodeWithText("取消").assertHasClickAction()
        ui.onNodeWithText("拍照记录这一餐").assertExists()
        ui.onNodeWithText("合计 0 大卡").assertExists()
        ui.onNode(hasSetTextAction()).performClick().performTextReplacement("2")
        waitForLabel("共 100g")
        ui.onNodeWithText("共 100g").assert(SemanticsMatcher("选择两块后小计应为 120 大卡") {
            it.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.StateDescription)
                ?.startsWith("120 大卡") == true
        })
        ui.onNodeWithText("添加").performScrollTo().assertIsDisplayed()
        capture("meal-portion")
        ui.onNodeWithText("添加").performClick()
        waitForLabel("合计 120 大卡")
        ui.onNodeWithText("合计 120 大卡").performScrollTo().assertIsDisplayed()
        // 搜索结果里也有同名食物，只核对「这一餐」卡片内保存的条目。
        val saved = hasAnyAncestor(hasTestTag("meal-summary")) and hasClickAction()
        ui.onAllNodes(saved).assertCountEquals(1)
        ui.onNode(saved).assert(hasText(title) and hasText("120 大卡")).performScrollTo().assertIsDisplayed()
        ui.waitUntil(15000) { ui.onAllNodes(add).fetchSemanticsNodes().isNotEmpty() }
        capture("meal-saved")
        ui.onNodeWithContentDescription("清除这一餐的时刻").performClick()
        waitForLabel("选择时刻")
        ui.onNodeWithContentDescription("关闭").performClick()
        ui.waitUntil(15000) { ui.onAllNodesWithText("合计 120 大卡").fetchSemanticsNodes().isEmpty() }
        main {
            val item = (get("/diet?date=$day") as Obj).dayMeal("breakfast").arr("items").objects().single()
            check(item.str("time").isBlank())
            check(item.str("foodName") == title && item.getDouble("grams") == 100.0)
            check(item.getDouble("portionGrams") == 50.0 && item.getDouble("kcal") == 120.0)
        }
    }

    @Test fun dietHistoryRetainsAllFiveMetricsAtBothZoomLimits() = fixture {
        val today = main {
            val food = (get("/foods?lite=1&limit=1&offset=0") as Arr).getJSONObject(0)
            post("/diet/meals", mealPayload(food, 50.0, day.minusDays(399).toString(), "breakfast", "", false))
            post("/diet/water/drinks", json("date" to day.toString(), "ml" to 375, "time" to "08:00"))
            val days = (get("/diet/trend") as Obj).arr("days").objects()
            check(days.size == 400 && days.last().getInt("water") == 375)
            go("diet")
            day
        }
        waitForLabel("今天吃了")
        ui.onNodeWithText("趋势").performClick()
        waitForLabel("全屏")
        ui.onNodeWithText("全屏").performClick()
        val dialog = ui.onNode(isDialog())
        fun zoom(start: Float, end: Float) {
            dialog.performTouchInput {
                down(0, percentOffset(.6f - start, .55f))
                down(1, percentOffset(.6f + start, .55f))
                for (i in 1..12) {
                    val distance = start + (end - start) * i / 12
                    updatePointerTo(0, percentOffset(.6f - distance, .55f))
                    updatePointerTo(1, percentOffset(.6f + distance, .55f))
                    move()
                }
                up(1)
                up(0)
            }
        }
        fun assertSpan(expected: Int) {
            val dates = ui.onAllNodes(hasAnyAncestor(isDialog()) and SemanticsMatcher("日期") {
                it.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)
                    ?.singleOrNull()?.text?.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")) == true
            }).fetchSemanticsNodes().map {
                java.time.LocalDate.parse(it.config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text)
            }
            Assert.assertEquals(3, dates.size)
            Assert.assertEquals(expected.toLong(), dates.max().toEpochDay() - dates.min().toEpochDay() + 1)
            check(dates.max() <= today)
        }
        listOf("热量", "蛋白", "碳水", "脂肪", "饮水").forEach { metric ->
            ui.onNode(hasText(metric) and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
            repeat(3) { zoom(.23f, .025f) }
            assertSpan(365)
            if (metric == "饮水") capture("diet-365")
            repeat(3) { zoom(.025f, .23f) }
            assertSpan(3)
        }
        capture("diet-3")
    }

    @Test fun dietWaterButtonsAffectOnlyTheLastDrinkOfTheSelectedDate() = fixture {
        main {
            saveWaterStep(375)
            post("/diet/water/drinks", json("date" to day.minusDays(1).toString(), "ml" to 100, "time" to "08:00"))
            go("diet")
        }
        waitForLabel("每次 375 ml")
        ui.onNodeWithText("食物库").assertDoesNotExist()
        ui.onNodeWithText("目标").assertDoesNotExist()
        ui.onNodeWithText("边吃边数").assertDoesNotExist()
        val undo = ui.onNodeWithContentDescription("撤销最后一笔饮水")
        undo.assertIsNotEnabled()
        capture("diet-today")
        ui.onNodeWithContentDescription("增加 375 ml 饮水").performScrollTo().performClick()
        waitForLabel("1 笔 ›")
        ui.onNodeWithText("1 笔 ›").performScrollTo().performClick()
        waitForLabel("375 ml")
        undo.assertIsEnabled().performScrollTo().performClick()
        ui.waitUntil(15000) { ui.onAllNodesWithText("375 ml").fetchSemanticsNodes().isEmpty() }
        undo.assertIsNotEnabled()
        main {
            check((get("/diet?date=$day") as Obj).obj("water").getInt("ml") == 0)
            check((get("/diet?date=${day.minusDays(1)}") as Obj).obj("water").getInt("ml") == 100)
        }
    }

    @Test fun dietExplainsEnergyWithoutConfusingItWithTheIntakeGoal() = fixture {
        main {
            put("/profile", json("sex" to "male", "birthDate" to day.minusYears(30).withDayOfYear(1).toString(),
                "heightCm" to 180, "activityLevel" to "sedentary"))
            check((get("/diet?date=$day") as Obj).obj("energy").str("missing") == "weight")
            post("/body", measurement(mapOf("weight" to "70"), false, day.atStartOfDay()))
            put("/settings", settingsPayload(actionSettings(), "high", true, "2", mapOf("targetKcal" to "1850")))
            go("diet")
        }
        waitForLabel("怎么算的")
        ui.onNodeWithText("还差 1850").assertIsDisplayed()
        ui.onNodeWithText("今日消耗 2016 · 缺口 2016").assertIsDisplayed()
        ui.onNodeWithContentDescription("后一天").assertIsNotEnabled()
        ui.onNodeWithContentDescription("前一天").performClick()
        val missing = "这天之前还没量过体重，算不出消耗"
        waitForLabel(missing)
        ui.onNodeWithText(missing).assertIsDisplayed().assertHasNoClickAction()
        ui.onNodeWithText("去补全").assertDoesNotExist()
        capture("diet-history")
        ui.onNodeWithText("回今天").performClick()
        waitForLabel("怎么算的")
        ui.onNodeWithText("怎么算的").performClick()
        ui.onNodeWithText("每日消耗怎么算").assertIsDisplayed()
        ui.onNodeWithText("70 kg · 180 cm · 30 岁").assertIsDisplayed()
        ui.onNodeWithText("基础代谢 1680 × 活动系数 1.2 = 2016 大卡").assertIsDisplayed()
        ui.onNodeWithText("加上当天训练手填消耗 0 大卡").assertIsDisplayed()
        ui.onNodeWithText("总消耗 2016 大卡").assertIsDisplayed()
        capture("energy")
    }

    @Test fun dietTrendKeepsTheGoalSeparateFromActualIntake() = fixture {
        main {
            put("/settings", settingsPayload(actionSettings(), "high", true, "2",
                mapOf("targetKcal" to "1850", "targetProtein" to "125", "targetWater" to "2100")))
            go("diet")
        }
        waitForLabel("今天吃了")
        ui.onNodeWithText("趋势").performClick()
        waitForLabel("目标 1850 大卡")
        ui.onNodeWithText("目标 1850 大卡").assertIsDisplayed()
        ui.onNode(hasText("热量") and hasClickAction()).assertIsSelected()
        ui.onAllNodesWithText("热量").assertCountEquals(2)
        ui.onNodeWithText("饮水").assertIsDisplayed()
        capture("trend-target")
        ui.onNodeWithText("蛋白").performScrollTo().performClick()
        waitForLabel("目标 125 g")
        ui.onNodeWithText("脂肪").performScrollTo().performClick()
        ui.onNode(hasText("脂肪") and hasClickAction()).assertIsSelected()
        ui.onAllNodesWithText("脂肪").assertCountEquals(2)
        ui.onNodeWithText("目标 ", substring = true).assertDoesNotExist()
        ui.onNodeWithText("饮水").performScrollTo().performClick()
        waitForLabel("目标 2100 ml")
        ui.onNodeWithText("全屏").performClick()
        ui.onNode(hasText("目标 2100 ml") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        ui.onNode(hasText("饮水") and hasClickAction() and hasAnyAncestor(isDialog())).assertIsSelected().assertIsDisplayed()
        capture("trend-water")
        ui.onNode(hasText("热量") and hasAnyAncestor(isDialog())).performClick()
        ui.onNode(hasText("目标 1850 大卡") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        ui.onNodeWithText("关闭").performClick()
        ui.onNodeWithText("目标 1850 大卡").assertIsDisplayed()
        main { check((get("/diet/trend") as Obj).arr("days").objects().all { it.optDouble("kcal") == 0.0 }) }
    }

    @Test fun comboMenuPreservesUnitsAndCancelLeavesTheSavedCombination() = fixture {
        main {
            val food = mapOf("name" to "蓝莓全麦吐司", "unit" to "g", "kcal" to "250",
                "protein" to "8", "fat" to "3", "carb" to "42", "sodium" to "20")
            val drink = food + mapOf("name" to "原味豆乳", "unit" to "ml", "kcal" to "42")
            val toast = (post("/foods", foodWritePayload(food)) as Obj).getLong("id")
            val milk = (post("/foods", foodWritePayload(drink)) as Obj).getLong("id")
            post("/combos", json("name" to "下午加餐", "items" to listOf(
                json("foodId" to toast, "grams" to 40), json("foodId" to milk, "grams" to 250))))
            go("foods")
        }
        waitForLabel("组合")
        ui.onNodeWithText("组合").performClick()
        waitForLabel("下午加餐")
        ui.onNodeWithText("下午加餐").performClick()
        waitForLabel("编辑")
        ui.onNodeWithText("蓝莓全麦吐司").assertDoesNotExist()
        capture("combo-menu")
        ui.onNodeWithText("编辑").performClick()
        waitForLabel("编辑组合")
        ui.onNodeWithText("g").assertExists()
        ui.onNodeWithText("ml").assertExists()
        capture("combo-edit")
        ui.onNodeWithContentDescription("原味豆乳份量").performTextReplacement("225.5")
        ui.onNodeWithText("保存").assertIsDisplayed().performClick()
        ui.waitUntil(15000) { ui.onAllNodesWithText("编辑组合").fetchSemanticsNodes().isEmpty() }
        waitForLabel("下午加餐")
        ui.onNodeWithText("下午加餐").performClick()
        ui.onNodeWithText("删除").performClick()
        waitForLabel("删除组合")
        ui.onNode(hasText("取消") and hasAnyAncestor(isDialog())).performClick()
        main {
            val rows = (get("/combos") as Arr).objects().single().arr("items").objects()
            check(rows.map { it.str("unit") to it.getDouble("grams") } == listOf("g" to 40.0, "ml" to 225.5))
        }
    }

    @Test fun savedComboMealStaysFrozenAndUndoingWaterAffectsOnlyItsDay() = fixture {
        main {
            val fields = mapOf("name" to "组合原料", "unit" to "g", "kcal" to "120",
                "protein" to "5", "fat" to "2", "carb" to "20", "sodium" to "3")
            val foodId = (post("/foods", foodWritePayload(fields)) as Obj).getLong("id")
            val items = Arr().put(json("foodId" to foodId, "grams" to 50))
            post("/combos", json("name" to "测试早餐", "items" to items))
            val combo = (get("/combos") as Arr).objects().single()
            post("/diet/meals/batch", json("date" to day.toString(), "meal" to "breakfast",
                "items" to Arr(combo.arr("items").objects().map { it.ingredient() })))
            put("/foods/$foodId", foodWritePayload(fields + mapOf("kcal" to "240", "name" to "改名原料")))
            val yesterday = day.minusDays(1).toString()
            post("/diet/water/drinks", json("date" to yesterday, "ml" to 100, "time" to "08:00"))
            post("/diet/water/drinks", json("date" to day.toString(), "ml" to 375, "time" to mealClock()))
            val drink = (get("/diet?date=$day") as Obj).obj("water").arr("drinks").objects().single()
            delete("/diet/water/drinks/${drink.getLong("id")}")
            val today = get("/diet?date=$day") as Obj
            check(today.obj("water").optInt("ml") == 0)
            check((get("/diet?date=$yesterday") as Obj).obj("water").getInt("ml") == 100)
            val meal = today.dayMeal("breakfast").arr("items").objects().single()
            check(meal.str("foodName") == "组合原料" && meal.getDouble("grams") == 50.0)
            check(today.obj("totals").getDouble("kcal") == 60.0)
        }
    }

    @Test fun trashAppendsAndClearsSelectionWithoutPurging() = fixture {
        main {
            val ids = List(31) { i ->
                val item = post("/diary", json("title" to "回收样本$i", "content" to "测试",
                    "writtenAt" to LocalDateTime.now().format(minuteFormat))) as Obj
                item.getLong("id")
            }
            post("/diary/batch-delete", json("ids" to ids, "withPhotos" to false))
            go("trash")
        }
        waitForLabel("加载更多")
        val titles = ui.onAllNodesWithText("回收样本", substring = true)
        titles.onFirst().performScrollTo().performTouchInput { longClick() }
        waitForLabel("已选 1 项")
        ui.onNodeWithText("全选").performClick()
        waitForLabel("已选 30 项")
        ui.onNodeWithText("加载更多").performScrollTo()
        ui.waitUntil(15000) { titles.fetchSemanticsNodes().size == 31 }
        ui.onNodeWithText("已选 30 项").assertIsDisplayed()
        ui.onNodeWithText("全选").performClick()
        waitForLabel("已选 31 项")
        ui.onNodeWithText("永久删除").performClick()
        waitForLabel("这 31 条记录和相关图片将无法恢复。")
        ui.onNode(hasText("取消") and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(5000) { ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() && ui.activity.hasWindowFocus() }
        ui.onNodeWithText("取消全选").performClick()
        waitForLabel("已选 0 项")
        ui.onNodeWithText("清空").assertDoesNotExist()
        ui.onNodeWithText("取消").performClick()
        waitForLabel("清空")
        main { check((get("/trash?types=diary&limit=31&offset=0") as Arr).length() == 31) }
    }

    @Test fun restoringAnAbandonedWorkoutCannotReplaceTheCurrentSession() = fixture {
        val label = main {
            val ex = (get("/exercises") as Arr).objects().first { it.str("muscle") == "chest" }
            val moves = listOf(Move.exercise(ex).copy(sets = listOf(Lift("20", "5"))))
            val time = System.currentTimeMillis() - 60000
            val first = changeTraining(starting = true) { it.start(Workout("回收样本", time, moves), time, null) }
            changeTraining(first.version, starting = true) {
                it.start(Workout("不能覆盖", time + 30000, moves), time + 30000, time)
            }
            flushWorkouts(app)
            val item = (get("/trash?types=session&limit=10&offset=0") as Arr).objects().single()
            go("trash")
            item.getString("title")
        }
        waitForLabel(label)
        ui.onNodeWithText(label).performScrollTo().performClick()
        waitForLabel("恢复")
        val deleted = hasText("删除时间 ", substring = true)
        ui.onNode(hasText("没结束的训练", substring = true) and hasAnySibling(deleted))
            .performScrollTo().assertIsDisplayed()
        ui.onNode(deleted).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("恢复").performScrollTo().assertIsDisplayed().performClick()
        waitForLabel("存在冲突项")
        ui.onNodeWithText("当前已有进行中的训练", substring = true).assertExists()
        ui.onNodeWithText("确认恢复").assertDoesNotExist()
        ui.onNodeWithText("知道了").performClick()
        ui.waitUntil(15000) { ui.onAllNodesWithText("存在冲突项").fetchSemanticsNodes().isEmpty() &&
            ui.onAllNodesWithText("已选 1 项").fetchSemanticsNodes().isEmpty() }
        waitForLabel(label)
        main {
            check(readWorkout().active?.title == "不能覆盖")
            check((get("/trash?types=session&limit=10&offset=0") as Arr).length() == 1)
        }
    }

    @Test fun avatarRecropCanCancelThenCommitAndRefreshTheUnchangedUrl() = fixture {
        val file = File.createTempFile("avatar", ".jpg", app.context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(384, 384, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.BLUE)
            android.graphics.Canvas(bitmap).drawCircle(192f, 192f, 80f,
                android.graphics.Paint().apply { color = android.graphics.Color.YELLOW })
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            bitmap.recycle()
            var uploaded = false
            main { upload("/account/avatars", Uri.fromFile(file), "头像", group = "avatar") { uploaded = true } }
            ui.waitUntil(30000) { uploaded || app.uploads.any { it.failure.isNotEmpty() } }
            val path = main {
                check(uploaded)
                val id = (get("/account") as Obj).getLong("avatarId")
                go("account")
                "/account/avatars/$id/image?kind=crop"
            }
            waitForLabel("重新裁剪")
            val before = main {
                val original = picture(path.replace("kind=crop", "kind=original"))
                check(dimensions { original.inputStream() }.mime == "image/jpeg")
                pref("avatarVersion") to picture(versionedAvatarPath(path, pref("avatarVersion"))).readBytes()
            }
            ui.onNodeWithText("重新裁剪").performScrollTo().assertIsDisplayed().performClick()
            capture("avatar-recrop")
            waitForLabel("使用图片")
            ui.onAllNodesWithContentDescription("关闭").onLast().performClick()
            ui.waitUntil(15000) { ui.onAllNodesWithText("裁剪图片").fetchSemanticsNodes().isEmpty() }
            main { check(pref("avatarVersion") == before.first) }
            ui.onNodeWithText("重新裁剪").performClick()
            waitForLabel("使用图片")
            ui.onNode(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.SetProgress)).performSemanticsAction(
                androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(2f) }
            ui.onNodeWithText("使用图片").performScrollTo().performClick()
            ui.waitUntil(15000) { app.pref("avatarVersion") != before.first }
            main { check(!picture(versionedAvatarPath(path, pref("avatarVersion"))).readBytes().contentEquals(before.second)) }
        } finally {
            file.delete()
        }
    }

    @Test fun recognitionProgressReplacesPercentAndRetryRequiresConfirmation() = fixture {
        // Drive only the panel. This fixture never sends a recognition request.
        var removed = false
        val task = Upload("", Uri.EMPTY, "识别样本", emptyMap(), "scan", true, "",
            { removed = true }, { error("不应发出请求") })
        main {
            task.state = "上传中"
            task.percent = 45
            uploads.add(task)
        }
        waitForLabel("图片上传")
        ui.onNodeWithText("45.00%").assertIsDisplayed()
        waitForLabel("识别样本")
        main {
            task.percent = 99
            task.state = "识别中"
        }
        waitForLabel("AI 正在识别")
        ui.onNodeWithText("识别样本").assertIsDisplayed()
        ui.onNodeWithContentDescription("AI 识别进度", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText("99%", substring = true).assertDoesNotExist()
        ui.onNodeWithText("99.00%").assertDoesNotExist()
        ui.onNodeWithContentDescription("最小化上传进度").performClick()
        ui.onNodeWithText("识别样本").assertDoesNotExist()
        main { task.failure = "模拟服务失败" }
        waitForLabel("识别失败")
        ui.onNodeWithContentDescription("展开上传进度").performClick()
        ui.onNodeWithText("重试").performClick()
        waitForLabel("重新上传？")
        ui.onNode(hasText("取消") and hasAnyAncestor(isDialog())).performClick()
        waitForLabel("模拟服务失败")
        ui.onNodeWithContentDescription("移除任务").performClick()
        main { check(removed && uploads.isEmpty()) }
    }

    @Test fun foldedDiaryActionLeavesLastEntryClearAndOpensTheEditor() = fixture {
        main {
            repeat(12) { i ->
                post("/diary", json("title" to "训练小结 ${i + 1}", "content" to "今天的训练按计划完成，记录组间休息和下次训练的安排。",
                    "writtenAt" to day.minusDays(minOf(i, day.dayOfMonth - 1).toLong()).atStartOfDay().format(minuteFormat)))
            }
            go("diary")
        }
        waitForLabel("训练小结 1")
        ui.onNodeWithText("写一篇").assertIsDisplayed().assertHasClickAction()
        val last = ui.onAllNodes(hasText("训练小结 ", substring = true) and hasClickAction()).assertCountEquals(12).onLast()
        last.performScrollTo()
        val list = ui.onNode(hasScrollAction() and hasAnyDescendant(hasText("训练小结 1")))
        list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 1000f) }
        val write = ui.onNodeWithContentDescription("写一篇").assertIsDisplayed().assertHasClickAction()
        Assert.assertTrue(last.assertIsDisplayed().getUnclippedBoundsInRoot().bottom < write.getUnclippedBoundsInRoot().top)
        capture("diary-folded")
        write.performClick()
        waitForLabel("写日记")
    }

    @Test fun bodyPaginationAndBatchCancelKeepTheEditedWeight() = fixture {
        val latestDay = main {
            setPref("weightUnit", "kg")
            put("/profile", json("sex" to "male", "birthDate" to day.minusYears(29).withDayOfYear(1).toString(),
                "heightCm" to 178, "activityLevel" to "light"))
            val now = LocalDateTime.now().minusMinutes(1)
            for (i in 0..20) {
                post("/body", measurement(mapOf("weight" to if (i == 0) "70" else "71",
                    "bodyFat" to "17", "chest" to "97", "waist" to "77", "hip" to "93", "arm" to "34",
                    "note" to "合成测量-$i"), false, now.minusDays(i.toLong())))
            }
            go("body")
            "${now.monthValue}.${now.dayOfMonth}"
        }
        waitForLabel("合成测量-0")
        waitForLabel("基础围度")
        waitForLabel("怎么算的")
        ui.onNodeWithText("记录今天的数据").assertIsDisplayed().assertHasClickAction()
        capture("body-overview")
        ui.onNodeWithText("怎么算的").performScrollTo().performClick()
        waitForLabel("= 今日总消耗")
        capture("body-cost")
        ui.onNodeWithText("知道了").performClick()
        ui.waitUntil(15000) { ui.onAllNodesWithText("今日消耗怎么算的").fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("编辑").performScrollTo().performClick()
        waitForLabel("平时活动量")
        capture("body-profile")
        ui.onNodeWithContentDescription("关闭").performClick()
        ui.waitUntil(15000) { ui.onAllNodesWithText("平时活动量").fetchSemanticsNodes().isEmpty() }
        val scroll = ui.onNode(hasScrollAction() and hasAnyDescendant(hasText("基础围度")))
        scroll.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, with(ui.density) { 72.dp.toPx() }) }
        val plus = ui.onNodeWithContentDescription("记录今天的数据").assertIsDisplayed().assertHasClickAction()
        val endDate = ui.onAllNodesWithText(latestDay).onFirst().getUnclippedBoundsInRoot()
        val button = plus.getUnclippedBoundsInRoot()
        Assert.assertTrue(endDate.right + 5.dp <= button.left || endDate.bottom + 5.dp <= button.top ||
            button.bottom + 5.dp <= endDate.top)
        capture("body-trend")
        ui.onNodeWithText("合成测量-0").performScrollTo()
        ui.onNodeWithContentDescription("记录今天的数据").assertIsDisplayed()
            .assertWidthIsEqualTo(52.dp).assertHeightIsEqualTo(52.dp).performClick()
        waitForLabel("记录身体数据")
        ui.onNodeWithContentDescription("胸围 cm").assertTextContains("97", substring = true)
        capture("body-add")
        ui.onNodeWithContentDescription("关闭").performClick()
        ui.waitUntil(15000) { ui.onAllNodesWithText("记录身体数据").fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("合成测量-0").performScrollTo().performClick()
        waitForLabel("编辑记录")
        ui.onNode(hasSetTextAction() and hasText("70.00")).performTextReplacement("69")
        ui.onNodeWithText("保存").assertIsDisplayed().performClick()
        waitForLabel("69.00 kg")
        ui.onNodeWithContentDescription("切换至斤").performScrollTo().performClick()
        waitForLabel("138.0 斤")
        ui.onNodeWithText("管理").assertDoesNotExist()
        ui.onNodeWithText("点一条编辑 · 长按批量删除").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("合成测量-5").performScrollTo()
        capture("body-history")
        ui.onNodeWithText("合成测量-0").performScrollTo().performTouchInput { longClick() }
        waitForLabel("已选 1 项")
        ui.onNodeWithText("点选要删的记录").assertExists()
        ui.onNodeWithText("记录今天的数据").assertDoesNotExist()
        ui.onNodeWithContentDescription("记录今天的数据").assertDoesNotExist()
        ui.onNodeWithText("全选本页").assertIsDisplayed().performClick()
        ui.onNodeWithText("删除 20 项").assertIsDisplayed().performClick()
        waitForLabel("删除 20 条测量记录？")
        ui.onNode(hasText("取消") and hasAnyAncestor(isDialog())).performClick()
        ui.onNodeWithText("下一页").performScrollTo().performClick()
        waitForLabel("合成测量-20")
        ui.onNodeWithText("删除 20 项").assertExists()
        ui.onNodeWithText("全选本页").assertIsDisplayed().performClick()
        ui.onNodeWithText("删除 21 项").assertIsDisplayed().performClick()
        waitForLabel("删除 21 条测量记录？")
        ui.onNode(hasText("取消") and hasAnyAncestor(isDialog())).performClick()
        ui.onNodeWithText("上一页").performScrollTo().performClick()
        waitForLabel("合成测量-0")
        ui.onNodeWithText("取消全选").assertIsDisplayed().performClick()
        ui.onNodeWithText("删除 1 项").assertExists()
        ui.onNodeWithText("取消").performClick()
        main {
            val records = (get("/body/records?limit=21&offset=0") as Arr).objects()
            check(records.size == 21)
            val edited = records.single { it.str("note") == "合成测量-0" }
            check(edited.getDouble("weight") == 69.0 && edited.getDouble("bodyFat") == 17.0)
            check(listOf("chest", "waist", "hip", "arm").map { edited.getDouble(it) } == listOf(97.0, 77.0, 93.0, 34.0))
            check((get("/body") as Obj).obj("latest").getDouble("weight") == 69.0)
        }
    }

    @Test fun trainingLogSelectsOnlyLoadedPagesAndKeepsSelectionMode() = fixture {
        main {
            val exercise = (get("/exercises") as Arr).objects().first { it.str("muscle") == "chest" }
            val now = System.currentTimeMillis()
            val move = Move.exercise(exercise).copy(sets = listOf(Lift("20", "5", done = true, at = now, seconds = 30)))
            repeat(51) { index ->
                post("/workouts", Workout("合成日志$index", now - 60000, listOf(move)).payload(now))
            }
            go("log")
        }
        waitForLabel("加载更多")
        ui.onAllNodesWithText("合成日志", substring = true).onFirst().performScrollTo()
            .performTouchInput { longClick() }
        waitForLabel("已选 1 项")
        ui.onNodeWithText("全选").performClick()
        waitForLabel("已选 50 项")
        ui.onNodeWithText("加载更多").performScrollTo()
        ui.waitUntil(15000) {
            ui.onAllNodesWithText("合成日志", substring = true).fetchSemanticsNodes().size == 51
        }
        ui.onNodeWithText("已选 50 项").assertIsDisplayed()
        ui.onNodeWithText("全选").performClick()
        waitForLabel("已选 51 项")
        ui.onNodeWithText("删除").performClick()
        waitForLabel("删除训练记录")
        ui.onNode(hasText("取消") and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(5000) { ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() && ui.activity.hasWindowFocus() }
        ui.onNodeWithText("取消全选").performClick()
        waitForLabel("已选 0 项")
        ui.onNodeWithText("取消").performClick()
        waitForLabel("训练日志")
        main { check((get("/workouts/month-summary") as Obj).optInt("count") == 51) }
    }

    @Test fun archivedExerciseRetainsItsNameAfterEditingTheWorkout() = fixture {
        val name = "合成历史动作"
        val id = main {
            val exercise = post("/exercises", json("name" to name, "muscle" to "chest")) as Obj
            val now = System.currentTimeMillis()
            val move = Move.exercise(exercise).copy(sets = listOf(Lift("20", "5", done = true, at = now, seconds = 30)))
            val session = Workout("原训练", now - 60000, listOf(move))
            val state = changeTraining(starting = true) { it.start(session, now, null) }
            val record = checkNotNull(finishTraining(state.version, now))
            go("exercise-detail", exercise.getLong("id"))
            record
        }
        waitForLabel("自定义动作没有动图和要领。")
        main {
            val exercise = stack.last().id
            back()
            post("/exercises/batch-delete", json("ids" to listOf(exercise)))
            go("log")
        }
        fun openOnlyRecord(title: String) {
            // 汇总和列表独立返回。等首条记录上方的汇总完成布局，再点首屏行。
            waitForLabel("本月训练")
            waitForLabel(title)
            ui.onNodeWithText(title).assertIsDisplayed().performClick()
        }
        openOnlyRecord("原训练")
        waitForLabel(name)
        ui.onNodeWithText("编辑").performClick()
        waitForLabel("保存修改")
        ui.onNode(hasSetTextAction() and hasText("原训练")).performTextReplacement("历史回读")
        ui.onNode(hasSetTextAction() and hasText("5")).performTextReplacement("6")
        ui.onNodeWithText("保存修改").assertIsDisplayed().performClick()
        waitForLabel("历史回读")
        ui.onNodeWithContentDescription("返回").assertIsDisplayed().performClick()
        waitForLabel("训练日志")
        openOnlyRecord("历史回读")
        waitForLabel(name)
        main {
            val saved = get("/workouts/$id") as Obj
            check(saved.getDouble("totalVolume") == 120.0)
            val month = java.time.YearMonth.from(day)
            val stats = get("/workouts/month-summary?month=$month") as Obj
            check(stats.getInt("count") == 1 && stats.getDouble("totalVolume") == 120.0)
        }
    }

    @Test fun circuitThenSeparateStairsAndCardioHaveIndependentSummaries() = fixture {
        val exercises = main { (get("/exercises") as Arr).objects().map(Move::exercise) }
        val strength = exercises.filterNot { it.cardio }.take(2)
        val floors = exercises.first { it.stairs }
        val cardio = exercises.first { it.cardio && !it.stairs }
        fun finish(workout: Workout, time: Long): Obj = main {
            val state = changeTraining(starting = true) { it.start(workout, time, null) }
            val id = checkNotNull(finishTraining(state.version, time))
            go("summary", id)
            get("/workouts/$id") as Obj
        }
        val now = System.currentTimeMillis()
        var circuit = Workout("交替五组", now - 150000, strength.mapIndexed { i, move ->
            move.copy(circuit = 1, sets = List(3 - i) { Lift("20", "5") })
        })
        for ((i, pair) in listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1, 0 to 2).withIndex()) {
            check(circuit.next() == pair && circuit.current == pair.first)
            circuit = circuit.complete(pair.second, now - (4 - i) * 30000L)
        }
        check(circuit.next() == null)
        val result = finish(circuit, now)
        check(result.getDouble("totalVolume") == 500.0)
        check(result.arr("blocks").objects().map { it.arr("sets").length() } == listOf(3, 2))
        waitForLabel("交替五组")
        waitForLabel("总容量")
        ui.onNodeWithText("500").assertExists()
        val climb = Workout("十层回读", now - 50000,
            listOf(floors.copy(sets = listOf(Lift(floors = "10")))), kcal = "0").complete(0, now)
        val stairs = finish(climb, now)
        check(stairs.getInt("calories") == 0)
        check(stairs.arr("blocks").objects().single().arr("sets").objects().single().getInt("floors") == 10)
        waitForLabel("十层回读")
        waitForLabel("总层数")
        waitForLabel("10 层")
        waitForLabel("本次消耗  0 大卡")
        val pure = Workout("纯有氧回读", now - 30000,
            listOf(cardio.copy(sets = listOf(Lift("0", "1"))))).complete(0, now)
        val aerobic = finish(pure, now)
        check(aerobic.isNull("calories"))
        waitForLabel("纯有氧回读")
        waitForLabel("成绩")
        ui.onAllNodesWithText("—").onFirst().assertExists()
        ui.onNodeWithText("本次消耗", substring = true).assertDoesNotExist()
        main {
            val month = get("/workouts/month-summary") as Obj
            check(month.getInt("count") == 3 && month.getDouble("totalVolume") == 500.0)
        }
    }

    @Test fun overviewShowsLatestWeightDailyMinimaAndFirstSetRecord() = fixture {
        main {
            tab("log")
            setPref("weightUnit", "kg")
            setPref("homeStyle", "overview")
            val today = day
            suspend fun weigh(daysAgo: Long, hour: Int, kg: String) {
                val time = today.minusDays(daysAgo).atTime(hour, 0)
                post("/body", measurement(mapOf("weight" to kg), false, time))
            }
            weigh(13, 0, "71")
            weigh(7, 0, "73")
            weigh(6, 0, "70")
            weigh(0, 0, "69")
            weigh(0, 1, "70")
            val body = get("/body") as Obj
            check(body.obj("latest").getDouble("weight") == 70.0)
            val trend = overviewMass(today, body.arr("weightSeries").objects())
            check(trend.points.last() == WeighIn(13, 69.0) && trend.change == -2.5)

            val exercise = (get("/exercises") as Arr).objects().first { it.str("muscle") == "chest" }
            val now = System.currentTimeMillis()
            val move = Move.exercise(exercise).copy(sets = listOf(
                Lift("30", "6", done = true, at = now - 30000, seconds = 30),
                Lift("20", "5", done = true, at = now, seconds = 30)
            ))
            val workout = Workout("双组纪录", now - 60000, listOf(move))
            val state = changeTraining(starting = true) { it.start(workout, now, null) }
            val id = checkNotNull(finishTraining(state.version, now))
            val sets = (get("/workouts/$id") as Obj).arr("blocks").objects().single().arr("sets").objects()
            check(sets.map { it.getBoolean("pr") } == listOf(true, false))
            refresh()
            tab("home")
        }
        waitForLabel("周均 ↓ 2.50 kg")
        ui.onNodeWithText("70.00").assertIsDisplayed()
        waitForLabel("上次训练 · 双组纪录")
        ui.onNodeWithContentDescription("本次刷新个人纪录").assertExists()
        ui.onNodeWithText("20 kg × 5").assertExists()
        main { setPref("homeStyle", "classic") }
        waitForLabel("本月")
        waitForLabel("上次训练 · 双组纪录")
        ui.onNodeWithText("最新体重").assertDoesNotExist()
        ui.onNodeWithContentDescription("本次刷新个人纪录").assertDoesNotExist()
    }

    @Test fun invalidImageThresholdKeepsServerSettingsAndLocalStyleSeparate() = fixture {
        val original = main {
            setPref("homeStyle", "overview")
            go("settings")
            actionSettings()
        }
        waitForLabel("经典简洁")
        ui.onNodeWithText("数据概览（默认）").assertIsSelected()
        val save = ui.onNodeWithText("保存").assertIsDisplayed().assertHasClickAction()
        val originalBounds = save.getUnclippedBoundsInRoot()
        capture("settings-header")
        for (label in listOf("本周训练分布、体重趋势和个人纪录（PR）", "保留本周和本月训练次数，隐藏 PR 标记",
            "一颗流星绕着圆钮匀速跑（默认）", "两段柔光绕着圆钮流动", "只换成「继续」图标，最省电")) {
            ui.onNodeWithText(label).performScrollTo().assertIsDisplayed()
        }
        Assert.assertEquals(originalBounds, save.assertIsDisplayed().getUnclippedBoundsInRoot())
        ui.onNodeWithText("流光").performScrollTo().performClick().assertIsSelected()
        ui.onNodeWithText("经典简洁").performScrollTo().performClick().assertIsSelected()
        ui.onNodeWithText("低").performScrollTo().performClick().assertIsSelected()
        ui.onNodeWithContentDescription("原图上限，单位 MB").performScrollTo().performTextReplacement("51")
        ui.onNodeWithText("保存").performClick()
        ui.waitForIdle()
        ui.onNode(hasSetTextAction() and hasText("51")).assertExists()
        main {
            check(pref("homeStyle") == "classic")
            val current = actionSettings()
            check(current.str("photoQuality") == original.str("photoQuality"))
            check(current.str("smallPhotoMb") == original.str("smallPhotoMb"))
            back()
        }
        ui.waitForIdle()
        main { go("settings") }
        waitForLabel("经典简洁")
        ui.onNodeWithText("经典简洁").assertIsSelected()
        ui.onNodeWithText("流光").assertIsSelected()
        ui.onNodeWithText("高").assertIsSelected()
        ui.onNode(hasSetTextAction() and hasText("51")).assertDoesNotExist()
    }

    @Test fun switchingStatsQuicklyKeepsTheLastSelectedPeriod() = fixture {
        main { go("stats") }
        waitForLabel("本周训练")
        val chart = ui.onNodeWithText("近 4 周训练次数").fetchSemanticsNode().id
        val records = ui.onNodeWithText("个人最好成绩").fetchSemanticsNode().id
        fun checkCards() {
            check(ui.onNodeWithText("近 4 周训练次数").fetchSemanticsNode().id == chart)
            check(ui.onNodeWithText("个人最好成绩").fetchSemanticsNode().id == records)
        }
        ui.onNodeWithText("本月").performClick()
        checkCards()
        ui.onNodeWithText("全年").performClick()
        waitForLabel("全年训练")
        waitForLabel("次")
        checkCards()
        ui.onNodeWithText("本月训练").assertDoesNotExist()
        ui.onNodeWithText("本月").performClick()
        waitForLabel("本月训练")
        waitForLabel("次")
        checkCards()
        ui.onNodeWithText("全年训练").assertDoesNotExist()
    }

    @Test fun lostResponseAfterCommitCanBeMatchedWithoutReposting() = fixture {
        val record = main {
            val ex = (get("/exercises") as Arr).objects().first { it.str("muscle") == "chest" }
            val now = System.currentTimeMillis()
            val move = Move.exercise(ex).copy(sets = listOf(Lift("20", "5", done = true, at = now, seconds = 30)))
            val work = Workout("回包丢失", now - 60000, listOf(move))
            val state = changeTraining(starting = true) { it.start(work, now, null) }
            // Let the isolated server commit, then drop the result at the submission boundary.
            val failure = runCatching {
                submitWorkout(state, now, null,
                    write = { version, frozen -> changeTraining(version) { frozen } },
                    create = { body ->
                        check((post("/workouts", body) as Obj).getLong("id") > 0)
                        throw RequestKind.WRITE.failure(java.io.IOException("discarded response"))
                    })
            }.exceptionOrNull()
            check(failure is ApiError && failure.code == -1)
            check(openTraining().pending != null)
            val saved = (get("/workouts?offset=0&limit=20") as Arr).objects().single()
            check(saved.str("title") == "回包丢失")
            go("session")
            saved.getLong("id")
        }
        waitForLabel("是这条记录")
        ui.onNodeWithText("是这条记录").performScrollTo().performClick()
        waitForLabel("确认已保存？")
        ui.onNodeWithText("确认").performClick()
        ui.waitUntil(15000) { app.stack.last().route == "summary" }
        waitForLabel("回包丢失")
        main {
            val settled = readWorkout()
            check(settled.result == record && settled.active == null && settled.pending == null)
            check((get("/workouts?offset=0&limit=20") as Arr).objects().single().getLong("id") == record)
        }
    }

    @Test fun animatedGifIsRejectedInDiaryAndMealQueuesAndCanBeRemoved() = fixture {
        val reason = "不支持上传 GIF 动图或不完整的 GIF，请选择静态图片"
        val gif = File.createTempFile("animated", ".gif", app.context.cacheDir)
        try {
            gif.writeBytes(syntheticGif(animated = true))
            val completed = mutableListOf<String>()
            val removed = mutableListOf<String>()
            main {
                go("diary")
                check(actionSettings().str("photoQuality", "high") != "lossless")
                val sample = Uri.fromFile(gif)
                upload("/diary/photos", sample, "GIF日记样本", group = "gif-diary",
                    onRemove = { removed.add("diary") }) { completed.add("diary") }
                upload("/diet/photos?date=$day&meal=breakfast", sample, "GIF餐照样本", group = "gif-meal",
                    onRemove = { removed.add("meal") }) { completed.add("meal") }
            }
            ui.waitUntil(30000) { app.uploads.size == 2 && app.uploads.all { it.job == null && (it.failure.isNotBlank() || it.success) } }
            main {
                check(completed.isEmpty())
                check(uploads.map { it.group } == listOf("gif-diary", "gif-meal"))
                for (task in uploads) {
                    check(!task.success && !task.uncertain) { "${task.group}: success=${task.success}, uncertain=${task.uncertain}" }
                    check(task.failure == reason) { "${task.group}: ${task.failure}" }
                }
                check(queued("gif-diary") && queued("gif-meal"))
                check((get("/diary/photos?offset=0&limit=10") as Arr).objects().isEmpty())
                check((get("/diet/photos?offset=0&limit=10") as Arr).objects().isEmpty())
            }
            waitForLabel("2 张失败")
            ui.onNodeWithText("GIF日记样本 · 上传失败").assertIsDisplayed()
            ui.onNodeWithText("GIF餐照样本 · 上传失败").performScrollTo().assertIsDisplayed()
            ui.onAllNodesWithText(reason).assertCountEquals(2)
            ui.onNodeWithText("结果未确认", substring = true).assertDoesNotExist()
            ui.onAllNodesWithContentDescription("移除任务").onFirst().performScrollTo().performClick()
            waitForLabel("1 张失败")
            ui.onNodeWithText("GIF日记样本 · 上传失败").assertDoesNotExist()
            ui.onNodeWithText("GIF餐照样本 · 上传失败").performScrollTo().assertIsDisplayed()
            main {
                check(removed == listOf("diary"))
                check(!queued("gif-diary") && queued("gif-meal"))
                check(uploads.single().group == "gif-meal")
                cancelUploads("gif-meal")
                check(removed == listOf("diary", "meal"))
                check(completed.isEmpty() && uploads.isEmpty() && !queued("gif-meal"))
                check((get("/diary/photos?offset=0&limit=10") as Arr).objects().isEmpty())
                check((get("/diet/photos?offset=0&limit=10") as Arr).objects().isEmpty())
            }
            ui.onNodeWithText("1 张失败").assertDoesNotExist()
            ui.onNodeWithText("GIF餐照样本 · 上传失败").assertDoesNotExist()
        } finally {
            gif.delete()
        }
    }

    @Test fun mixedPhotoQueueRetainsTargetsAcrossFailureAndRetry() = fixture {
        val valid = File.createTempFile("fixture", ".jpg", app.context.cacheDir)
        val broken = File.createTempFile("retry", ".jpg", app.context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(96, 72, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.MAGENTA)
            valid.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it)) }
            bitmap.recycle()
            val completed = mutableListOf<String>()
            var removed = 0
            main {
                val photo = Uri.fromFile(valid)
                val invalid = Uri.fromFile(broken)
                upload("/diary/photos", invalid, "重试样本", group = "retry") { completed.add("retry") }
                upload("/diary/photos", photo, "正常日记", group = "diary") { completed.add("diary") }
                upload("/diet/photos?date=$day&meal=breakfast", photo, "早餐照片", group = "meal") {
                    completed.add("meal")
                }
                upload("/diary/photos", photo, "取消样本", group = "cancel", onRemove = { removed++ }) {
                    completed.add("cancel")
                }
                cancelUploads("cancel")
                check(removed == 1 && !queued("cancel"))
                go("diary")
            }
            ui.waitUntil(30000) { app.uploads.size == 3 && app.uploads.all { it.job == null } }
            main {
                check(completed.sorted() == listOf("diary", "meal"))
                check(queued("retry") && !queued("diary") && !queued("meal"))
                check(uploads.single { it.failure.isNotBlank() }.group == "retry")
            }
            ui.onNodeWithText("1 张失败").assertIsDisplayed()
            valid.copyTo(broken, overwrite = true)
            ui.onNodeWithText("重试").performClick()
            ui.waitUntil(30000) { app.uploads.isEmpty() }
            main {
                check(completed.last() == "retry" && completed.size == 3 && removed == 1)
                val diary = (get("/diary/photos?offset=0&limit=10") as Arr).objects()
                val meals = (get("/diet/photos?offset=0&limit=10") as Arr).objects()
                check(diary.size == 2 && meals.single().str("meal") == "breakfast")
                for (row in diary) delete("/diary/photos/${row.getLong("id")}")
                delete("/diet/photos/${meals.single().getLong("id")}")
            }
        } finally {
            valid.delete()
            broken.delete()
        }
    }

    @Test fun uploadAndReadProtectedOriginal()=fixture {
        val photo=File.createTempFile("sample",".jpg",app.context.cacheDir)
        try {
            val bitmap=Bitmap.createBitmap(128,96,Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.CYAN)
            photo.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG,85,it) }
            bitmap.recycle()
            val ids=mutableListOf<Long>()
            main {
                repeat(3) {
                    upload("/diary/photos",Uri.fromFile(photo),"图片",group="sample") { ids.add((it as Number).toLong()) }
                }
            }
            ui.waitUntil(30000) { app.uploads.all { it.success || it.failure.isNotEmpty() } }
            Assert.assertEquals(app.uploads.joinToString { it.failure },3,ids.distinct().size)
            main { go("photo", ids.first(), "diary") }
            ui.waitUntil(15000) {
                ui.onAllNodesWithContentDescription("保存照片").fetchSemanticsNodes().isNotEmpty()
            }
            capture("photo-controls")
            ui.onNodeWithText("详情").assertIsDisplayed().performClick()
            waitForLabel("照片详情")
            ui.onAllNodesWithContentDescription("关闭").onLast().performClick()
            ui.waitUntil(10000) { ui.onAllNodesWithText("照片详情").fetchSemanticsNodes().isEmpty() }
            ui.onNodeWithContentDescription("保存照片").performClick()
            ui.onNodeWithText("保存原件到设备？").assertIsDisplayed()
            ui.onNodeWithText("取消").performClick()
            ui.onNodeWithText("删除").performClick()
            ui.onNodeWithText("删除这张照片？").assertIsDisplayed()
            ui.onNodeWithText("取消").performClick()
            ui.onNodeWithContentDescription("关闭").performClick()
            main {
                for(id in ids) {
                    val path="/diary/photos/$id"
                    val details=get("$path/details") as Obj
                    check(details.getJSONObject("uploadInfo").getString("action") in setOf("lossless","small","noSaving"))
                    check(picture(path).readBytes().contentEquals(photo.readBytes()))
                    delete(path)
                }
            }
        } finally { photo.delete() }
    }

    @Test fun deletingTheSourcePlanKeepsTheCompletedTitleInLogAndDetail() = fixture {
        val title = "删计划留历史"
        val planId = main {
            val exercise = (get("/exercises") as Arr).objects().first { it.str("muscle") == "chest" }
            val move = Move.exercise(exercise).copy(sets = listOf(Lift("20", "5")))
            val plan = post("/plans", planRequest(title, listOf(move))) as Obj
            go("plans")
            plan.getLong("id")
        }
        waitForLabel(title)
        ui.onNodeWithText(title).performScrollTo().performClick()
        waitForLabel("开始训练")
        ui.onNodeWithText("开始训练").assertIsDisplayed().performClick()
        waitForLabel("要领")
        val recordId = main {
            val state = readWorkout()
            val active = checkNotNull(state.active)
            check(active.planId == planId && active.title == title)
            val now = System.currentTimeMillis()
            val done = changeTraining(state.version) { it.update(active.complete(0, now)) }
            val id = checkNotNull(finishTraining(done.version, now))
            tab("profile")
            go("plan-edit", planId)
            id
        }
        waitForLabel("编辑计划")
        waitForLabel("删除")
        ui.onNodeWithText("删除").assertIsDisplayed().performClick()
        waitForLabel("删除计划「$title」？")
        ui.onNode(hasText("删除") and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(15000) { app.stack.last().route == "profile" }
        main {
            check((get("/plans") as Arr).objects().none { it.getLong("id") == planId })
            tab("log")
        }
        waitForLabel("本月训练")
        waitForLabel(title)
        ui.onNodeWithText(title).assertIsDisplayed().performClick()
        ui.waitUntil(15000) { ui.onAllNodesWithText("训练日志").fetchSemanticsNodes().isEmpty() }
        waitForLabel(title)
        ui.onNodeWithText(title).assertIsDisplayed()
        main {
            check(stack.last().route == "detail" && stack.last().id == recordId)
            check((get("/workouts/$recordId") as Obj).getString("title") == title)
        }
    }

    @Test fun planEditorKeepsPairedCircuitsBThroughIAfterSavingAndReopening() = fixture {
        val letters = ('B'..'I').flatMap { listOf(it, it) }
        val (planId, exerciseIds) = main {
            val moves = (get("/exercises") as Arr).objects().map(Move::exercise)
                .filterNot { it.cardio }.take(letters.size)
            check(moves.size == letters.size)
            val plan = post("/plans", planRequest("八个循环组", moves)) as Obj
            val id = plan.getLong("id")
            go("plan-edit", id)
            id to moves.map { checkNotNull(it.id) }
        }
        waitForLabel("循环组")
        ui.onNodeWithText("循环组").performScrollTo().performClick()
        waitForLabel("应用分组")
        // 同时存在横向字母栏和纵向动作列表，按动作顺序触发各栏的真实选择回调。
        letters.forEachIndexed { index, letter ->
            val chip = ui.onAllNodesWithText(letter.toString())[index]
            chip.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            chip.assertIsSelected()
        }
        ui.onNodeWithText("应用分组").assertIsDisplayed().performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("应用分组").fetchSemanticsNodes().isEmpty() && ui.activity.hasWindowFocus()
        }
        ui.onNodeWithText("保存修改").assertIsDisplayed().performClick()
        ui.waitUntil(15000) {
            app.stack.last().route != "plan-edit" && ui.onAllNodesWithText("编辑计划").fetchSemanticsNodes().isEmpty()
        }
        main {
            val rows = (get("/plans/$planId") as Obj).arr("exercises").objects()
            check(rows.map { it.getLong("exerciseId") } == exerciseIds)
            // 未点「重新编号」，不能将 B～I 自动收紧成 A～H。
            check(rows.map { it.getInt("circuitNo") } == (2..9).flatMap { listOf(it, it) })
            go("plan-edit", planId)
        }
        val expand = "展开全部 ${letters.size} 个动作"
        waitForLabel(expand)
        ui.onNodeWithText(expand).performScrollTo().performClick()
        ui.onNodeWithText("循环A").assertDoesNotExist()
        for (letter in 'B'..'I') ui.onAllNodesWithText("循环$letter").assertCountEquals(2)
    }

    @Test fun deletingDiaryWithPhotosTrashesOnlyExclusiveImagesAndRestoresThem() = fixture {
        val file = File.createTempFile("diary-delete", ".jpg", app.context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(96, 72, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(android.graphics.Color.CYAN)
                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it)) }
            } finally { bitmap.recycle() }
            val ids = LongArray(3)
            main {
                listOf("/diary/photos", "/diary/photos", "/diet/photos?date=$day&meal=breakfast")
                    .forEachIndexed { index, path ->
                        upload(path, Uri.fromFile(file), "合成图片") { ids[index] = (it as Number).toLong() }
                    }
            }
            ui.waitUntil(30000) { app.uploads.isEmpty() || app.uploads.any { it.failure.isNotEmpty() } }
            val (exclusive, shared, meal) = ids
            check(ids.all { it > 0 } && exclusive != shared)
            val title = "含独占图片的日记"
            val kept = photoMarkdown("diary", shared)
            val body = listOf(photoMarkdown("diary", exclusive), kept, photoMarkdown("meal", meal)).joinToString("\n")
            val (retainedId, removedId) = main {
                suspend fun create(name: String, text: String) = (post("/diary", json(
                    "title" to name, "content" to text, "writtenAt" to day.atStartOfDay().format(minuteFormat)
                )) as Obj).getLong("id")
                val entries = create("保留共用图片", kept) to create(title, body)
                go("diary")
                entries
            }
            waitForLabel(title)
            ui.onNodeWithText(title).performScrollTo().performTouchInput { longClick() }
            ui.onNodeWithText("删除").performClick()
            waitForLabel("删除 1 篇日记？")
            ui.onNode(isToggleable() and hasText("同时删除仅由这些日记引用的日记图片"))
                .assertIsOff().performClick().assertIsOn()
            ui.onNodeWithText("确认删除").performScrollTo().performClick()
            waitForLabel("写一篇")
            main {
                suspend fun album(kind: String) = (get("/$kind/photos?offset=0&limit=10") as Arr)
                    .objects().map { it.getLong("id") }.toSet()
                check(album("diary") == setOf(shared) && album("diet") == setOf(meal))
                check((get("/diary/$retainedId") as Obj).str("content") == kept)
                for (path in listOf("/diary/$removedId", "/diary/photos/$exclusive/details")) {
                    val missing = runCatching { get(path) }.exceptionOrNull()
                    check(missing is ApiError && missing.code == 404)
                }
                val original = file.readBytes()
                check(picture("/diary/photos/$shared").readBytes().contentEquals(original))
                check(picture("/diet/photos/$meal").readBytes().contentEquals(original))
                val trash = (get("/trash?types=diary") as Arr).objects().single { it.str("title") == title }
                val result = post("/trash/restore", json("ids" to listOf(trash.getLong("id")))) as Arr
                check(result.objects().single().getLong("sourceId") == removedId)
                check((get("/diary/$removedId") as Obj).str("content") == body)
                check(album("diary") == setOf(exclusive, shared) && album("diet") == setOf(meal))
                check(picture("/diary/photos/$exclusive").readBytes().contentEquals(original))
            }
        } finally { file.delete() }
    }

    @Test fun ownFoodFullJsonRoundTripSkipsDuplicateAndRestoresServing() = fixture {
        main {
            val name = "往返豆乳"
            val fields = mapOf("name" to name, "unit" to "ml", "aliases" to "豆乳样本",
                "portionLabel" to "杯", "portionGrams" to "225.5", "kcal" to "65",
                "protein" to "4", "fat" to "3", "carb" to "5", "sodium" to "18")
            val id = (post("/foods", foodWritePayload(fields)) as Obj).getLong("id")
            val exported = get("/foods/export") as Arr
            check(exported.objects().single().str("name") == name)
            val fullText = exported.toString(2)
            suspend fun importFull() = parseFoodImportResult(post("/foods/import", json("text" to fullText)) as Obj)
            check(importFull() == ImportSummary(0, listOf(name), emptyList()))
            put("/foods/$id", foodWritePayload(fields + ("name" to "改名豆乳")))
            check(importFull() == ImportSummary(1, emptyList(), emptyList()))
            val rows = (get("/foods/export") as Arr).objects()
            check(rows.size == 2 && rows.any { it.str("name") == "改名豆乳" })
            val row = rows.single { it.str("name") == name }
            check(row.str("unit") == "ml" && row.arr("aliases").texts() == listOf("豆乳样本"))
            check(row.obj("portion").str("label") == "杯" && row.obj("portion").getDouble("grams") == 225.5)
            nutrientLabels.keys.forEach { check(row.getDouble(it) == fields.getValue(it).toDouble()) }
        }
    }

    @Test fun mixedUnitComboSnackRetimesOnlySelectedItemAndKeepsSnapshots() = fixture {
        main {
            val liquid = mapOf("name" to "组合牛奶", "unit" to "ml", "kcal" to "60",
                "protein" to "3", "fat" to "3", "carb" to "5", "sodium" to "40")
            val solid = liquid + mapOf("name" to "组合麦片", "unit" to "g", "kcal" to "380")
            val milk = (post("/foods", foodWritePayload(liquid)) as Obj).getLong("id")
            val oats = (post("/foods", foodWritePayload(solid)) as Obj).getLong("id")
            post("/combos", json("name" to "混合加餐", "items" to listOf(
                json("foodId" to milk, "grams" to 200), json("foodId" to oats, "grams" to 50))))
            val items = (get("/combos") as Arr).objects().single().arr("items").objects()
            check(items.map { it.getLong("foodId") to it.str("unit") } == listOf(milk to "ml", oats to "g"))
            val date = day.toString()
            post("/diet/meals/batch", json("date" to date, "meal" to "snack", "time" to "14:00",
                "items" to items.map { it.ingredient() }))
            suspend fun snacks() = (get("/diet?date=$date") as Obj).dayMeal("snack").arr("items").objects()
            val before = snacks()
            check(before.size == 2 && before.all { it.str("time") == "14:00" })
            val drink = before.single { it.getLong("foodId") == milk }
            val food = before.single { it.getLong("foodId") == oats }
            check(drink.getDouble("grams") == 200.0 && drink.getDouble("kcal") == 120.0)
            check(food.getDouble("grams") == 50.0 && food.getDouble("kcal") == 190.0)
            put("/foods/$milk", foodWritePayload(liquid + mapOf("name" to "改名牛奶", "kcal" to "90")))
            val snapshot = mealEditSnapshot(drink, get("/foods/$milk") as Obj)
            check(snapshot.str("unit") == "ml" && snapshot.getDouble("kcal") == 60.0)
            val change = mealEditPayload(drink, snapshot, drink.getDouble("grams"), false, drink.str("foodName"), "15:15")
            check(change.length() == 1 && change.str("time") == "15:15")
            put("/diet/meals/${drink.getLong("id")}", change)
            val after = snacks()
            check(after.size == 2)
            before.forEach { old ->
                val row = after.single { it.getLong("id") == old.getLong("id") }
                check(row.str("time") == if (old.getLong("foodId") == milk) "15:15" else "14:00")
                check(row.getLong("foodId") == old.getLong("foodId") && row.str("foodName") == old.str("foodName"))
                (nutrientLabels.keys + "grams").forEach { check(row.getDouble(it) == old.getDouble(it)) }
            }
        }
    }
}
