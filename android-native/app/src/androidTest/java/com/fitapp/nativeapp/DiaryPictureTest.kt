package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DiaryPictureTest {
    @get:Rule val ui = createComposeRule()
    private val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    private val insert = hasContentDescription("插入图片") and button

    private fun openEditor(): Draft {
        val app = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app
        ui.waitUntil(15_000) { app.ready }
        // 负编号从空白预览进入编辑，不读取新建草稿，也不请求服务端日记。
        val id = Random.nextLong(Long.MIN_VALUE, 0L)
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.25f)) {
                    Box(Modifier.width(320.dp)) { DiaryEntry(app, id) }
                }
            }
        }
        ui.waitUntil(15_000) { ui.onAllNodesWithText("编辑").fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(insert).assertDoesNotExist()
        ui.onNodeWithText("编辑").performClick()
        return ui.runOnIdle { checkNotNull(memoryDraft(app, id)) }
    }

    @Test fun pictureButtonStaysBesideTheTimeWhileFormattingToolsScroll() {
        val draft = openEditor()
        val at = ui.runOnIdle { draft.at }
        val date = ui.onNodeWithText(at.toLocalDate().toString()).assertIsDisplayed().getUnclippedBoundsInRoot()
        val time = ui.onNodeWithText(at.toLocalTime().toString().take(5)).assertIsDisplayed().getUnclippedBoundsInRoot()
        val action = ui.onNode(insert).assertIsDisplayed().assertHasClickAction().assertIsEnabled()
        action.assertWidthIsEqualTo(32.dp).assertHeightIsEqualTo(32.dp)
        val icon = action.getUnclippedBoundsInRoot()
        assertTrue(date.right <= time.left && time.right <= icon.left)
        assertEquals((time.top + time.bottom).value / 2, (icon.top + icon.bottom).value / 2, 1f)

        val ref = ui.onNodeWithText("引用记录").performScrollTo().assertIsDisplayed().assertHasClickAction()
        assertTrue(icon.bottom <= ref.getUnclippedBoundsInRoot().top)
        ui.onNodeWithText("图片", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(icon, action.assertIsDisplayed().getUnclippedBoundsInRoot())
        action.performClick()
        ui.onNodeWithText("插入图片").assertIsDisplayed().assertHasNoClickAction()
        ui.runOnIdle { assertEquals(draft.value.selection.min, draft.picker?.position) }
        ui.onNodeWithContentDescription("关闭").performClick()
        ui.onNodeWithText("插入图片").assertDoesNotExist()
        ui.runOnIdle { assertNull(draft.picker) }
        ui.onNodeWithText("预览").performClick()
        ui.onNode(insert).assertDoesNotExist()
    }

    @Test fun uploadOpensPhotoSourcesAndCancelReleasesTheInsertionPoint() {
        val draft = openEditor()
        ui.onNode(insert).performClick()
        ui.onNode(hasText("上传新图") and button).performClick()
        ui.onNodeWithText("插入图片").assertDoesNotExist()
        ui.onNodeWithText("添加照片").assertIsDisplayed()
        ui.onNodeWithText("拍照").assertIsDisplayed()
        ui.onNodeWithText("从相册选择").assertIsDisplayed()
        ui.onNodeWithContentDescription("关闭").performClick()
        ui.onNodeWithText("添加照片").assertDoesNotExist()
        ui.onNode(insert).assertIsDisplayed()
        ui.runOnIdle {
            assertNull(draft.picker)
            assertFalse(draft.dirty)
            assertEquals("", draft.value.text)
        }
    }

    @Test fun pictureRowsAreAlignedAndEachDispatchesOnlyItsOwnAction() {
        val events = mutableListOf<String>()
        ui.setContent {
            FitTheme {
                DiaryPictureSheet({ events += "关闭" }, { events += "上传" }, { events += "相册" })
            }
        }
        ui.onNodeWithText("插入图片").assertIsDisplayed()
        fun row(text: String) = ui.onNode(hasText(text) and button).assertIsDisplayed()
            .assertHasClickAction().assertIsEnabled().assertHeightIsAtLeast(48.dp)
        val upload = row("上传新图")
        val album = row("从相册选")
        val first = upload.getUnclippedBoundsInRoot()
        val second = album.getUnclippedBoundsInRoot()
        assertTrue(first.bottom <= second.top)
        assertEquals(first.left, second.left)
        assertEquals(first.right, second.right)
        upload.performTouchInput { click(centerLeft + Offset(30.dp.toPx(), 0f)) }
        album.performTouchInput { click(centerRight - Offset(24.dp.toPx(), 0f)) }
        ui.onNodeWithContentDescription("关闭").performClick()
        ui.runOnIdle { assertEquals(listOf("上传", "相册", "关闭"), events) }
    }
}
