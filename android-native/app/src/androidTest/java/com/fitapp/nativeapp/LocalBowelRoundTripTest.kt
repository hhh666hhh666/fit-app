package com.fitapp.nativeapp

import androidx.compose.ui.test.*
import java.time.LocalDateTime
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Test

// 保存后统计和明细并发回读。网络回调不能在 IO 线程上直接驱动界面重组。
class LocalBowelRoundTripTest : LocalAccountFixture(StandardTestDispatcher()) {
    @Test fun bowelEditorRoundTripsAllSevenLevelsAndRefreshesPeriods() = fixture {
        fun SemanticsNodeInteraction.scrollIntoView(): SemanticsNodeInteraction {
            // 先让测试时钟执行排队的滚动，再检查真实可见性。
            performScrollTo()
            ui.mainClock.advanceTimeByFrame()
            return assertIsDisplayed()
        }
        val stool = listOf("一颗颗的硬球", "结块的香肠状", "有裂纹的香肠状", "光滑的香肠状", "边缘清楚的软团", "糊状", "水样")
        val urine = listOf("无色透明", "浅黄", "黄", "深黄", "琥珀", "茶褐", "红／粉")
        val now = LocalDateTime.now()
        val rows = main {
            // 两条历史记录分别在 30 天、90 天窗口进入第 1 档，和编辑后的第 7 档区分。
            post("/bowel", json("kind" to "stool", "occurredAt" to now.minusDays(14).format(minuteFormat), "bristol" to 1))
            post("/bowel", json("kind" to "urine", "occurredAt" to now.minusDays(45).format(minuteFormat), "color" to 1))
            listOf("stool", "urine").map { kind ->
                post("/bowel", json("kind" to kind, "occurredAt" to now.minusDays(2).format(minuteFormat),
                    "note" to "七档-$kind")) as Obj
            }.also { go("bowel") }
        }
        waitForLabel("一天里的钟点")
        for (row in rows) {
            val kind = row.getString("kind")
            val note = row.getString("note")
            val isStool = kind == "stool"
            val labels = if (isStool) stool else urine
            val field = if (isStool) "bristol" else "color"
            fun option(n: Int) = ui.onNode(hasClickAction() and hasText(
                if (isStool) "$n  ${labels[n - 1]}" else labels[n - 1]
            ) and (isSelected() or isNotSelected())).scrollIntoView()
            var detail = note
            waitForLabel(detail)
            for (n in 1..7) {
                waitForLabel("共 4 条")
                ui.onNode(hasClickAction() and hasText(detail)).scrollIntoView().performClick()
                waitForLabel("编辑记录")
                ui.onNode(hasSetTextAction() and hasText(note)).assertExists()
                if (n > 1) option(n - 1).assertIsSelected()
                option(n).assertIsNotSelected().performClick().assertIsSelected()
                ui.onNode(hasText("保存") and hasClickAction()).assertIsDisplayed().performClick()
                ui.waitUntil(15000) {
                    ui.onAllNodesWithText("编辑记录").fetchSemanticsNodes().isEmpty() && ui.activity.hasWindowFocus()
                }
                val previous = detail
                detail = (if (isStool) "$n 型 · " else "") + labels[n - 1] + " · $note"
                main {
                    val all = (get("/bowel?limit=31&offset=0") as Arr).objects()
                    check(all.size == 4)
                    val saved = all.single { it.getLong("id") == row.getLong("id") }
                    check(saved.getString("kind") == kind && saved.getString("note") == note)
                    check(saved.getString("occurredAt") == row.getString("occurredAt"))
                    check(saved.optInt(field) == n && saved.isNull(if (isStool) "color" else "bristol")) {
                        "保存后 $field 预期 $n，读回 ${saved.optInt(field)}"
                    }
                }
                try {
                    waitForLabel(detail)
                } catch (failure: ComposeTimeoutException) {
                    fun count(label: String, raw: Boolean = false) =
                        ui.onAllNodesWithText(label, useUnmergedTree = raw).fetchSemanticsNodes().size
                    val state = "field=$field n=$n rev=${app.revision} ready=${count("共 4 条")} " +
                        "failed=${count("加载失败，点此重试")} prev=${count(previous)} new=${count(detail)} " +
                        "raw=${count(detail, true)} header=${count("全部记录")} stats=${count("一天里的钟点")} " +
                        "focus=${ui.activity.hasWindowFocus()}"
                    throw AssertionError(state, failure)
                }
            }
        }
        // 大字号时周期选择器外有横向滚动层。先把所属统计区纵向滚入视口。
        ui.onNodeWithText("统计").scrollIntoView()
        for (days in listOf(7, 30, 90)) {
            ui.onNodeWithText("$days 天").scrollIntoView().performClick().assertIsSelected()
            waitForLabel("一天里的钟点")
            for ((key, threshold) in listOf("bristol" to 30, "color" to 90)) {
                for (i in 0..6) {
                    val bar = ui.onNodeWithTag("$key-fill-$i")
                    if (i == 6 || (i == 0 && days >= threshold)) bar.assertExists() else bar.assertDoesNotExist()
                }
            }
        }
    }
}
