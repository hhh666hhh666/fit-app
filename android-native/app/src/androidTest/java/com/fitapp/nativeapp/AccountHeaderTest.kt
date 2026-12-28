package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

class AccountHeaderTest {
    @get:Rule val ui = createComposeRule()

    @Test fun noAvatarMatchesCompactHeaderAndRowPitchWithoutDuplicateHandle() {
        val username = "fit_user"
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                    Column(
                        Modifier
                            .width(392.dp)
                            .testTag("page")
                            .padding(start = PageGutter, end = PageGutter, top = 4.dp, bottom = 36.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        AccountHeaderCard(
                            displayName = username,
                            hasAvatar = false,
                            pendingUpload = false,
                            onChangeAvatar = {},
                            onOpenHistory = {},
                            onRecrop = {},
                            onClearAvatar = {}
                        ) {
                            Num(accountInitial(username), size = 34, color = Ink)
                        }
                        AccountProfileCard(nickname = "", username = username) {}
                    }
                }
            }
        }

        val avatar = ui.onNodeWithContentDescription("更换头像").assertIsDisplayed().getUnclippedBoundsInRoot()
        Assert.assertEquals(92f, (avatar.right - avatar.left).value, 1f)
        Assert.assertEquals(92f, (avatar.bottom - avatar.top).value, 1f)

        ui.onNodeWithText("F", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText("@$username", useUnmergedTree = true).assertDoesNotExist()
        ui.onAllNodesWithText(username, useUnmergedTree = true).assertCountEquals(2)
        ui.onNodeWithText("未设置", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText("修改", useUnmergedTree = true).assertIsDisplayed()

        val change = ui.onNodeWithText("换新头像").assertIsDisplayed().getUnclippedBoundsInRoot()
        val history = ui.onNodeWithText("历史头像").assertIsDisplayed().getUnclippedBoundsInRoot()
        Assert.assertTrue("更换主按钮应比次要动作宽", change.right - change.left > history.right - history.left)
        Assert.assertTrue(
            "expected single action row: change=$change history=$history",
            abs((change.top - history.top).value) <= 1f
        )
        ui.onNodeWithText("重新裁剪").assertDoesNotExist()
        ui.onNodeWithText("不用头像").assertDoesNotExist()

        val pageTop = ui.onNodeWithTag("page").getUnclippedBoundsInRoot().top
        val nicknameTop = ui.onNodeWithText("昵称", useUnmergedTree = true).assertIsDisplayed().getUnclippedBoundsInRoot().top
        val usernameTop = ui.onNodeWithText("用户名", useUnmergedTree = true).assertIsDisplayed().getUnclippedBoundsInRoot().top
        val passwordTop = ui.onNodeWithText("密码", useUnmergedTree = true).assertIsDisplayed().getUnclippedBoundsInRoot().top

        val firstOffset = (nicknameTop - pageTop).value
        Assert.assertTrue("unexpected nickname top offset ${firstOffset}dp", firstOffset in 236f..252f)
        Assert.assertEquals(49f, (usernameTop - nicknameTop).value, 1f)
        Assert.assertEquals(49f, (passwordTop - usernameTop).value, 1f)
    }

    @Test fun existingAvatarShowsAllActionsAndHidesMutatingActionsWhilePending() {
        var pending by mutableStateOf(false)
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                    Column(
                        Modifier
                            .width(392.dp).testTag("avatar-page")
                            .padding(start = PageGutter, end = PageGutter, top = 4.dp, bottom = 36.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        AccountHeaderCard(
                            displayName = "晨练达人",
                            hasAvatar = true,
                            pendingUpload = pending,
                            onChangeAvatar = {},
                            onOpenHistory = {},
                            onRecrop = {},
                            onClearAvatar = {}
                        ) {
                            Box(Modifier.fillMaxSize().testTag("existing-avatar"))
                        }
                        AccountProfileCard(nickname = "晨练达人", username = "fit_user") {}
                    }
                }
            }
        }

        ui.onNodeWithTag("existing-avatar", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText("晨", useUnmergedTree = true).assertDoesNotExist()
        ui.onNodeWithText("@fit_user", useUnmergedTree = true).assertDoesNotExist()
        ui.onAllNodesWithText("晨练达人", useUnmergedTree = true).assertCountEquals(2)
        ui.onNodeWithText("fit_user", useUnmergedTree = true).assertIsDisplayed()

        val change = ui.onNodeWithText("换新头像").assertIsDisplayed().getUnclippedBoundsInRoot()
        val page = ui.onNodeWithTag("avatar-page").getUnclippedBoundsInRoot()
        val narrow = page.right - page.left < 340.dp
        var previous = change
        for (label in listOf("历史头像", "重新裁剪", "不用头像")) {
            val bounds = ui.onNodeWithText(label).assertIsDisplayed().getUnclippedBoundsInRoot()
            Assert.assertTrue(bounds.left >= page.left && bounds.right <= page.right)
            if (narrow && label == "不用头像") {
                Assert.assertTrue("last action must wrap clear of row one", bounds.top >= previous.bottom)
            } else {
                Assert.assertTrue("expected $label on same row as 换新头像", abs((bounds.top - change.top).value) <= 1f)
                Assert.assertTrue("$label overlaps previous action", bounds.left >= previous.right)
            }
            previous = bounds
        }

        ui.runOnIdle { pending = true }
        ui.onNodeWithText("换新头像").assertIsDisplayed()
        ui.onNodeWithText("历史头像").assertIsDisplayed()
        ui.onNodeWithText("重新裁剪").assertDoesNotExist()
        ui.onNodeWithText("不用头像").assertDoesNotExist()
    }

    @Test fun narrowLargeFontWrapsActionsAndKeepsProfileRowsWithinBounds() {
        val longNickname = "非常非常非常长的晨练昵称用于测试窄屏省略"
        val longUsername = "very_long_username_for_narrow_screen_test"
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                    Column(
                        Modifier
                            .width(280.dp)
                            .testTag("narrow-root")
                            .verticalScroll(rememberScrollState())
                            .padding(start = PageGutter, end = PageGutter, top = 4.dp, bottom = 36.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        AccountHeaderCard(
                            displayName = longNickname,
                            hasAvatar = true,
                            pendingUpload = false,
                            onChangeAvatar = {},
                            onOpenHistory = {},
                            onRecrop = {},
                            onClearAvatar = {}
                        ) {
                            Num(accountInitial(longNickname), size = 34, color = Ink)
                        }
                        AccountProfileCard(nickname = longNickname, username = longUsername) {}
                    }
                }
            }
        }

        val root = ui.onNodeWithTag("narrow-root").getUnclippedBoundsInRoot()
        val avatar = ui.onNodeWithContentDescription("更换头像").performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
        Assert.assertTrue("avatar clipped: $avatar root=$root", avatar.left >= root.left && avatar.right <= root.right)

        val nameBounds = ui.onAllNodesWithText(longNickname, useUnmergedTree = true)
            .assertCountEquals(2)[0]
            .performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
        Assert.assertTrue("displayName clipped: $nameBounds root=$root", nameBounds.left >= root.left && nameBounds.right <= root.right)
        Assert.assertTrue("displayName should stay single line: $nameBounds", (nameBounds.bottom - nameBounds.top).value < 55f)

        for (label in listOf("换新头像", "历史头像", "重新裁剪", "不用头像")) {
            val bounds = ui.onNodeWithText(label).performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
            Assert.assertTrue("$label clipped: $bounds root=$root", bounds.left >= root.left && bounds.right <= root.right)
        }

        for (key in listOf("昵称", "用户名", "密码")) {
            val bounds = ui.onNodeWithText(key).performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
            Assert.assertTrue("$key row clipped: $bounds root=$root", bounds.left >= root.left && bounds.right <= root.right)
        }
        ui.onAllNodesWithTag("account-row-rule", useUnmergedTree = true).assertCountEquals(2)
        val arrows = ui.onAllNodesWithTag("account-chevron", useUnmergedTree = true)
        arrows.assertCountEquals(3)
        for (i in 0 until 3) {
            val arrow = arrows[i].performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
            Assert.assertTrue("arrow $i clipped: $arrow root=$root", arrow.right <= root.right)
            Assert.assertEquals(22f, (arrow.right - arrow.left).value, .5f)
        }
    }

    @Test fun headerAndProfileCallbacksFireWithoutNetworkOrAccount() {
        var changes = 0
        var history = 0
        var recrops = 0
        var clears = 0
        val opened = mutableListOf<String>()

        ui.setContent {
            FitTheme {
                Column(Modifier.width(392.dp).padding(horizontal = PageGutter)) {
                    AccountHeaderCard(
                        displayName = "测试",
                        hasAvatar = true,
                        pendingUpload = false,
                        onChangeAvatar = { changes++ },
                        onOpenHistory = { history++ },
                        onRecrop = { recrops++ },
                        onClearAvatar = { clears++ }
                    ) {
                        Box(Modifier.fillMaxSize())
                    }
                    AccountProfileCard(nickname = "测试", username = "tester") { opened.add(it) }
                }
            }
        }

        ui.onNodeWithContentDescription("更换头像").performClick()
        ui.onNodeWithText("换新头像").performClick()
        ui.onNodeWithText("历史头像").performClick()
        ui.onNodeWithText("重新裁剪").performClick()
        ui.onNodeWithText("不用头像").performClick()
        ui.onNodeWithText("昵称").performClick()
        ui.onNodeWithText("用户名").performClick()
        ui.onNodeWithText("密码").performClick()

        ui.runOnIdle {
            Assert.assertEquals(2, changes)
            Assert.assertEquals(1, history)
            Assert.assertEquals(1, recrops)
            Assert.assertEquals(1, clears)
            Assert.assertEquals(listOf("昵称", "用户名", "密码"), opened)
        }
    }

    @Test fun narrowExitButtonsKeepDistinctLabelsAndRequestTheCorrectDialog() {
        val actions = mutableListOf<String>()
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                    Column(Modifier.width(280.dp).verticalScroll(rememberScrollState())
                        .padding(horizontal = PageGutter), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        AccountExitActions({ actions.add("logout") }, { actions.add("delete") })
                    }
                }
            }
        }
        ui.onNodeWithText("退出登录").performScrollTo().assertIsDisplayed().performClick()
        ui.runOnIdle { Assert.assertEquals(listOf("logout"), actions) }
        val notice = ui.onNodeWithText("无法恢复", substring = true).performScrollTo().getUnclippedBoundsInRoot()
        val deletion = ui.onNodeWithText("永久注销账号")
        Assert.assertTrue(deletion.getUnclippedBoundsInRoot().top > notice.bottom)
        deletion.performScrollTo().assertIsDisplayed().performClick()
        ui.runOnIdle { Assert.assertEquals(listOf("logout", "delete"), actions) }
    }
}
