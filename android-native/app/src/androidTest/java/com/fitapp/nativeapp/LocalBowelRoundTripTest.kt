package com.fitapp.nativeapp

import androidx.compose.ui.test.*
import java.time.LocalDateTime
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Test

// 保存后统计和明细并发回读。网络回调不能在 IO 线程上直接驱动界面重组。
class LocalBowelRoundTripTest : LocalAccountFixture(StandardTestDispatcher()) {
    private fun SemanticsNodeInteraction.scrollIntoView(): SemanticsNodeInteraction {
        // 先让测试时钟执行排队的滚动，再检查真实可见性。
        performScrollTo()
        ui.mainClock.advanceTimeByFrame()
        return assertIsDisplayed()
    }

    @Test fun bowelTypeSwitchKeepsOneRecordAndClearsInapplicableDetails() = fixture {
        val note = "切换备注"
        val row = main {
            val at = LocalDateTime.now().minusMinutes(5).format(minuteFormat)
            val created = post("/bowel", json("kind" to "stool", "occurredAt" to at,
                "bristol" to 4, "note" to note)) as Obj
            go("bowel")
            created
        }
        val timestamp = localTimestamp(row.getString("occurredAt"))
            .format(java.time.format.DateTimeFormatter.ofPattern("M月d日 HH:mm", java.util.Locale.ROOT))
        fun edit(detail: String) {
            waitForLabel(detail)
            ui.onNode(hasText(timestamp) and hasText(detail) and hasClickAction())
                .scrollIntoView().performClick()
            waitForLabel("编辑记录")
        }
        // 只有弹层内的分段按钮和选项有选中态，避免误点同名快捷记录入口或匹配分布行。
        fun option(text: String) = ui.onNode(hasText(text) and hasClickAction() and (isSelected() or isNotSelected()))
            .scrollIntoView()
        fun saveAndVerify(kind: String, detail: String, oldDetail: String) {
            ui.onNode(hasText("保存") and hasClickAction()).assertIsDisplayed().performClick()
            ui.waitUntil(15000) {
                ui.onAllNodesWithText("编辑记录").fetchSemanticsNodes().isEmpty() && ui.activity.hasWindowFocus()
            }
            waitForLabel(detail)
            waitForLabel("共 1 条")
            ui.onNode(hasText(timestamp) and hasText(detail) and hasClickAction()).assertExists()
            ui.onNodeWithText(oldDetail).assertDoesNotExist()
            main {
                val saved = (get("/bowel?limit=31&offset=0") as Arr).objects().single()
                check(saved.getLong("id") == row.getLong("id"))
                check(saved.getString("kind") == kind && saved.getString("note") == note)
                check(saved.getString("occurredAt") == row.getString("occurredAt"))
                check(saved.isNull("bristol"))
                if (kind == "urine") check(saved.getInt("color") == 2) else check(saved.isNull("color"))
            }
        }

        fun checkDistribution(urine: Boolean) {
            val empty = if (urine) "还没填过形态" else "还没填过颜色"
            fun verifyStats() = main {
                val stats = get("/bowel/stats?days=30") as Obj
                val shapes = stats.getJSONArray("bristol")
                val colors = stats.getJSONArray("color")
                check(shapes.length() == 7 && colors.length() == 7)
                for (level in 0..6) {
                    check(shapes.getInt(level) == 0)
                    check(colors.getInt(level) == if (urine && level == 1) 1 else 0)
                }
            }
            try {
                waitForLabel(empty)
            } catch (failure: ComposeTimeoutException) {
                // 保留超时，不重试写入。只读核对同一账号的统计结果和界面。
                verifyStats()
                fun count(label: String) = ui.onAllNodesWithText(label).fetchSemanticsNodes().size
                val state = "urine=$urine rev=${app.revision} ready=${count("共 1 条")} " +
                    "stats=${count("一天里的钟点")} shapes=${count("还没填过形态")} " +
                    "colors=${count("还没填过颜色")} retry=${count("重试")} focus=${ui.activity.hasWindowFocus()}"
                throw AssertionError(state, failure)
            }
            verifyStats()
            if (urine) ui.onNodeWithTag("color-fill-1").assertExists()
            else ui.onNodeWithTag("color-fill-1").assertDoesNotExist()
            ui.onNodeWithTag("bristol-fill-3").assertDoesNotExist()
        }

        val stool = "4 型 · 光滑的香肠状 · $note"
        val urine = "浅黄 · $note"
        waitForLabel("一天里的钟点")
        edit(stool)
        option("大便").assertIsSelected()
        option("4  光滑的香肠状").assertIsSelected()
        option("小便").performClick().assertIsSelected()
        option("浅黄").performClick().assertIsSelected()
        saveAndVerify("urine", urine, stool)
        checkDistribution(urine = true)

        edit(urine)
        option("小便").assertIsSelected()
        option("浅黄").assertIsSelected()
        option("大便").performClick().assertIsSelected()
        option("4  光滑的香肠状").assertIsNotSelected()
        saveAndVerify("stool", note, urine)
        checkDistribution(urine = false)
    }

    @Test fun bowelEditorRoundTripsAllSevenLevelsAndRefreshesPeriods() = fixture {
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
