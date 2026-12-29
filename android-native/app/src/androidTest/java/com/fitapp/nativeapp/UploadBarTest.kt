package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class UploadBarTest {
    @get:Rule val ui = createComposeRule()

    // 只驱动展示层。所有任务与回调归本用例所有，不接入账号、文件、网络或实际上传队列。
    private val tasks = mutableStateListOf<Upload>()
    private val retried = mutableListOf<Upload>()
    private val removed = mutableListOf<Upload>()
    private val progress = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
    private val scan = SemanticsMatcher.expectValue(
        SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate
    )

    private fun task(
        path: String, label: String, group: String, percent: Int = 42, state: String = "上传中"
    ) = Upload(
        path, Uri.EMPTY, label, emptyMap(), group, path.startsWith("/food-recognition"), "test",
        { error("不应执行上传队列回调") }, { error("不应发送请求") }
    ).apply {
        this.state = state
        this.percent = percent
    }

    private fun breakfast() = task("/diet/photos?date=2026-12-29&meal=breakfast", "早餐照片", "meal")
    private fun diary() = task("/diary/photos", "日记图片", "diary")
    private fun recognition() = task("/food-recognition", "营养成分表", "scan")

    private fun show(vararg initial: Upload) {
        tasks.addAll(initial.toList())
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalMotionEnabled provides false) {
                    UploadBar(tasks, onRetry = { item ->
                        retried.add(item)
                        item.state = "等待"
                        item.percent = 0
                        item.uncertain = false
                        item.failure = ""
                    }, onDiscard = { item ->
                        removed.add(item)
                        tasks.remove(item)
                    })
                }
            }
        }
    }

    private fun text(label: String) = ui.onNodeWithText(label, useUnmergedTree = true)
    private fun toggle(label: String) = ui.onNodeWithContentDescription(label)
        .assertIsDisplayed().assertHasClickAction()

    @Test fun singleMealStartsExpandedWithOneProgressTrackThenCollapsesAndRestores() {
        val meal = breakfast()
        show(meal)
        val header = toggle("最小化上传进度").getUnclippedBoundsInRoot()
        assertTrue("展开应保留标题与进度的空间", header.height >= 65.dp)
        text("餐照上传").assertIsDisplayed()
        text("42.00%").assertIsDisplayed()
        text("1/1").assertDoesNotExist()
        ui.onAllNodes(progress, useUnmergedTree = true).assertCountEquals(1)
        val bar = ui.onNodeWithContentDescription("图片上传进度", useUnmergedTree = true).assertIsDisplayed()
        bar.assert(SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(.42f, 0f..1f)
        ))
        val detail = text("早餐 · 1").assertIsDisplayed().getUnclippedBoundsInRoot()
        text("12-29").assertIsDisplayed()
        assertTrue("明细应位于进度标题下方", detail.top >= header.bottom)
        assertEquals(5f, bar.getUnclippedBoundsInRoot().height.value, 1f)
        toggle("最小化上传进度").performClick()
        val mini = toggle("展开上传进度").getUnclippedBoundsInRoot()
        assertTrue("收起后应同时缩窄和降低标题区", mini.width < header.width && mini.height < header.height)
        text("早餐 · 1").assertDoesNotExist()
        text("42.00%").assertIsDisplayed()
        toggle("展开上传进度").performClick()
        text("早餐 · 1").assertIsDisplayed()
        ui.runOnIdle { meal.state = "保存中"; meal.percent = 99 }
        text("正在保存").assertIsDisplayed()
        text("99.00%").assertIsDisplayed()
        ui.onNodeWithContentDescription("移除任务").assertDoesNotExist()
        ui.runOnIdle { meal.state = "完成"; meal.percent = 100 }
        text("上传完成").assertIsDisplayed()
        text("100%").assertIsDisplayed()
        text("早餐 · 1").assertDoesNotExist()
        ui.onAllNodes(hasClickAction()).assertCountEquals(0)
        ui.runOnIdle { tasks.clear() }
        text("上传完成").assertDoesNotExist()
        assertTrue(retried.isEmpty() && removed.isEmpty())
    }

    @Test fun diaryAvatarAndFoodShowTheirDestinationForSingleUploads() {
        val item = diary()
        show(item)
        text("日记图片").assertIsDisplayed()
        text("完成后插入日记").assertIsDisplayed()
        ui.runOnIdle { tasks[0] = task("/account/avatars", "头像", "avatar") }
        text("头像上传").assertIsDisplayed()
        text("完成后更新头像").assertIsDisplayed()
        ui.runOnIdle { tasks[0] = task("/foods/7/image", "食物封面", "cover-7") }
        text("食物图片").assertIsDisplayed()
        text("完成后更新食物封面").assertIsDisplayed()
    }

    @Test fun progressFollowsTheRemainingWorkAndNeverDuplicatesCompletedRows() {
        val first = diary().apply { state = "完成"; percent = 100 }
        val second = diary().apply { percent = 50 }
        val meal = breakfast().apply { percent = 30 }
        show(first, second, meal)
        text("图片上传").assertIsDisplayed()
        text("1/3").assertIsDisplayed()
        text("60.00%").assertIsDisplayed()
        text("日记图片 · 1").assertDoesNotExist()
        text("日记图片 · 2").assertIsDisplayed()
        text("50.00%").assertIsDisplayed()
        text("30.00%").assertIsDisplayed()
        ui.onAllNodes(progress, useUnmergedTree = true).assertCountEquals(3)
        ui.runOnIdle {
            second.state = "完成"
            second.percent = 100
        }
        text("餐照上传").assertIsDisplayed()
        text("2/3").assertIsDisplayed()
        text("日记图片 · 2").assertDoesNotExist()
        text("早餐 · 3").assertIsDisplayed()
    }

    @Test fun singleRecognitionReplacesPercentageWithOneAccessibleScanAndAsksBeforeRetry() {
        val ai = recognition()
        show(ai)
        text("图片上传").assertIsDisplayed()
        text("42.00%").assertIsDisplayed()
        ui.runOnIdle { ai.percent = 99; ai.state = "识别中" }
        text("AI 正在识别").assertIsDisplayed()
        text("营养成分表").assertIsDisplayed()
        ui.onNodeWithText("%", substring = true).assertDoesNotExist()
        ui.onAllNodes(progress, useUnmergedTree = true).assertCountEquals(1)
        ui.onNodeWithContentDescription("AI 识别进度", useUnmergedTree = true).assert(scan).assertIsDisplayed()
        ui.runOnIdle { ai.failure = "无法识别照片" }
        text("识别失败").assertIsDisplayed()
        text("无法识别照片").assertIsDisplayed()
        ui.onAllNodes(progress, useUnmergedTree = true).assertCountEquals(0)
        ui.onNodeWithText("重试").performClick()
        ui.onNodeWithText("重新上传？").assertIsDisplayed()
        ui.onNodeWithText("取消").performClick()
        ui.runOnIdle { assertTrue(retried.isEmpty() && removed.isEmpty()) }
        ui.onNodeWithText("重试").performClick()
        ui.onNodeWithText("确认").performClick()
        ui.onNodeWithText("重新上传？").assertDoesNotExist()
        ui.onNodeWithText("重试").assertDoesNotExist()
        ui.runOnIdle { assertEquals(listOf(ai), retried) }
    }

    @Test fun mixedRecognitionKeepsProgressInRowsUntilOnlyOneScanRemains() {
        val ai = recognition().apply { percent = 99; state = "识别中" }
        val meal = breakfast()
        show(ai, meal)
        text("图片上传").assertIsDisplayed()
        text("0/2").assertIsDisplayed()
        ui.onAllNodes(progress, useUnmergedTree = true).assertCountEquals(2)
        ui.onNode(scan, useUnmergedTree = true).assertIsDisplayed()
        text("42.00%").assertIsDisplayed()
        toggle("最小化上传进度").performClick()
        ui.onAllNodes(progress, useUnmergedTree = true).assertCountEquals(1)
        ui.onNode(scan, useUnmergedTree = true).assertDoesNotExist()
        ui.runOnIdle { meal.state = "完成"; meal.percent = 100 }
        text("AI 正在识别").assertIsDisplayed()
        text("1/2").assertIsDisplayed()
        ui.onNode(scan, useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText("%", substring = true).assertDoesNotExist()
        toggle("展开上传进度").performClick()
        ui.onAllNodes(progress, useUnmergedTree = true).assertCountEquals(1)
        text("营养成分表").assertIsDisplayed()
    }

    @Test fun normalFailureRetriesOnceButUnknownWriteCanBeDismissedWithoutResending() {
        val meal = breakfast().apply { failure = "文件无法读取" }
        show(meal)
        text("1 张失败").assertIsDisplayed()
        text("文件无法读取").assertIsDisplayed()
        ui.onNodeWithText("重试").assertHasClickAction().performClick()
        ui.onNodeWithText("重新上传？").assertDoesNotExist()
        ui.onNodeWithText("重试").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(listOf(meal), retried)
            meal.state = "保存中"
            meal.failure = "写入结果未确认"
            meal.uncertain = true
        }
        text("早餐照片 · 结果未确认").assertIsDisplayed()
        ui.onNodeWithText("重试").performClick()
        ui.onNodeWithText("重新上传？").assertIsDisplayed()
        ui.onNodeWithText("取消").performClick()
        val remove = ui.onNodeWithContentDescription("移除任务").assertHasClickAction()
        val bounds = remove.getUnclippedBoundsInRoot()
        with(ui.density) {
            assertTrue(bounds.width.roundToPx() >= 48.dp.roundToPx())
            assertTrue(bounds.height.roundToPx() >= 48.dp.roundToPx())
        }
        remove.performClick()
        text("早餐照片 · 结果未确认").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(listOf(meal), retried)
            assertEquals(listOf(meal), removed)
            assertTrue(tasks.isEmpty())
        }
    }
}
