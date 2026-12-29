package com.fitapp.nativeapp

import androidx.compose.ui.test.*
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Test

class LocalCountResumeTest : LocalAccountFixture(StandardTestDispatcher()) {
    @Test fun returningFromCountKeepsSecondShortcutPageAndBothResumeCardsOpenTheSameDraft() = fixture {
        // 「今天吃了」在首页数据返回之前就存在。先等空账号的训练列表和营养行完成布局。
        waitForLabel("上次训练")
        waitForLabel("蛋白")
        ui.waitForIdle()
        main {
            val drink = CountFood(json("name" to "原味豆乳"), count = 2, unit = "瓶", piece = 250.0)
            store("meal-counter", Eating(day.toString(), "08:00", "breakfast", listOf(drink)).draft())
        }
        ui.onNodeWithContentDescription("第 2 页入口").performScrollTo().assertIsDisplayed()
            .performTouchInput { click() }
        // 横向分页会预先组合下一页。必须看到第二页的两个可点入口才算翻页完成。
        val counter = ui.onNodeWithText("边吃边数")
        val bowel = ui.onNodeWithText("排便")
        fun assertSecondPage() {
            ui.waitUntil(15_000) { counter.isDisplayed() && bowel.isDisplayed() }
            counter.assertIsDisplayed().assertHasClickAction()
            bowel.assertIsDisplayed().assertHasClickAction()
        }
        assertSecondPage()
        counter.performTouchInput { click() }
        waitForLabel("吃完了")
        ui.onNodeWithContentDescription("原味豆乳加一").assertIsDisplayed().performClick()
        ui.waitForIdle()
        main { back() }

        fun verifyCard() {
            waitForLabel("原味豆乳 3 瓶")
            ui.onNode(hasText("边吃边数 · 早餐") and hasText("原味豆乳 3 瓶") and hasText("继续数"))
                .assertIsDisplayed().assertHasClickAction()
        }
        verifyCard()
        // 不主动把快捷入口滚回第二页，确保从计数页返回后原来的位置还在。
        assertSecondPage()
        ui.onNodeWithText("继续数").performClick()
        waitForLabel("吃完了")
        main { check(loadCounter()?.counted?.single()?.count == 3) }
        main { back() }
        verifyCard()
        ui.onNodeWithText("今天吃了").performClick()
        waitForLabel("趋势")
        verifyCard()
        ui.onNodeWithText("边吃边数").assertDoesNotExist()
        ui.onNodeWithText("继续数").performClick()
        waitForLabel("吃完了")
        main { check(loadCounter()?.counted?.single()?.count == 3) }
    }
}
