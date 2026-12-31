package com.fitapp.nativeapp

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PhotoSourceSheetTest {
    @get:Rule val ui = createComposeRule()

    @Test fun cameraComesFirstAndEachRowDispatchesOnlyItsOwnAction() {
        val events = mutableListOf<String>()
        ui.setContent {
            FitTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 1.3f)) {
                    PhotoSourceSheet({ events += "取消" }, { events += "相机" }, { events += "相册" })
                }
            }
        }
        ui.onNodeWithText("添加照片").assertIsDisplayed()
        ui.onNodeWithText("原图可能含定位", substring = true).assertDoesNotExist()
        ui.onNodeWithText("识别只发送", substring = true).assertDoesNotExist()
        val camera = ui.onNodeWithText("拍照").assertIsDisplayed().assertHasClickAction()
        val album = ui.onNodeWithText("从相册选择").assertIsDisplayed().assertHasClickAction()
        val first = camera.getUnclippedBoundsInRoot()
        val second = album.getUnclippedBoundsInRoot()
        assertTrue(first.bottom <= second.top)
        assertTrue(first.height >= 48.dp && second.height >= 48.dp)
        assertEquals(first.left, second.left)
        assertEquals(first.right, second.right)
        camera.performTouchInput { click(centerRight - androidx.compose.ui.geometry.Offset(12f, 0f)) }
        album.performClick()
        ui.onNodeWithContentDescription("关闭").performClick()
        ui.runOnIdle { assertEquals(listOf("相机", "相册", "取消"), events) }
    }
}
