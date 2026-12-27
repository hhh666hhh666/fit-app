package com.fitapp.nativeapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class B6settingsTest {

    @Test
    fun profileStatDetailKeepsSuccessfulDataOnRefreshFailure() {
        assertEquals("3 个计划", profileStatDetail(failed = false, hasData = true, valueText = "3 个计划"))
        assertEquals("读取失败", profileStatDetail(failed = true, hasData = false, valueText = "—"))
        assertEquals("3 个计划 · 更新失败", profileStatDetail(failed = true, hasData = true, valueText = "3 个计划"))
    }

    @Test
    fun historyIsHiddenOnlyWhenLoadingOrEmptyAndExposesRetryOnFailure() {
        assertFalse(showAvatarHistory(null, false))
        assertFalse(showAvatarHistory(emptyList(), false))
        assertTrue(showAvatarHistory(null, true))
        assertTrue(showAvatarHistory(emptyList(), true))
        assertTrue(showAvatarHistory(listOf(json("id" to 1L)), false))
    }

    @Test
    fun avatarDeleteCaptionIdentifiesCurrentOrDate() {
        assertEquals("当前使用的头像", avatarDeleteCaption(json("id" to 1L, "current" to true, "usedAt" to "2026-12-20T10:00:00")))
        assertEquals("2026-12-18 使用的头像", avatarDeleteCaption(json("id" to 2L, "current" to false, "usedAt" to "2026-12-18T08:30:00")))
        assertEquals("历史头像", avatarDeleteCaption(json("id" to 3L, "current" to false)))
    }

    @Test
    fun customThresholdValidationAndGoalPayloadPreserveUnrelatedFields() {
        assertTrue(validThreshold("2"))
        assertTrue(validThreshold("0.1"))
        assertTrue(validThreshold("50"))
        assertFalse(validThreshold("0"))
        assertFalse(validThreshold("50.1"))
        val payload = settingsPayload(
            base = json("waterStepMl" to 300, "smallPhotoMb" to 2.0),
            quality = "high",
            small = true,
            threshold = "3.5",
            goals = mapOf("targetKcal" to "2000", "targetWater" to "2500")
        )
        assertEquals(3.5, payload.getDouble("smallPhotoMb"), 0.0001)
        assertEquals(300, payload.getInt("waterStepMl"))
        assertEquals(2500, payload.getInt("targetWater"))
    }

    @Test
    fun trashCategoryClickOnlyResetsWhenSwitching() {
        assertFalse(shouldResetTrashCategory("全部", "全部"))
        assertFalse(shouldResetTrashCategory("训练", "训练"))
        assertTrue(shouldResetTrashCategory("全部", "训练"))
    }

    @Test
    fun trashRestorePromptIncludesTypeNameAndCount() {
        val selection = linkedMapOf(1L to "workout", 2L to "meal_photo")
        val titles = mapOf(1L to "胸背强化", 2L to "午餐照片")
        val text = restorePrompt(selection, titles)
        assertTrue(text.contains("2 条"))
        assertTrue(text.contains("训练「胸背强化」"))
        assertTrue(text.contains("餐照「午餐照片」"))

        val many = (1L..7L).associateWith { "diary" }
        val truncated = restorePrompt(many, emptyMap(), maxPreview = 5)
        assertTrue(truncated.contains("…等共 7 条"))
        assertTrue(truncated.contains("日记（#1）"))
    }

    @Test
    fun trashConflictSummaryBlocksMixedAndActiveWorkoutRestores() {
        val mixed = linkedMapOf(10L to "session", 11L to "workout")
        val titles = mapOf(10L to "未完成的腿日", 11L to "周二训练")
        assertEquals(setOf(10L), trashSessionConflictIds(mixed))
        assertNotNull(restoreReason(mixed))

        val mixedMsg = trashConflictSummary(mixed, titles, activeWorkout = false, hasPendingSnapshot = false)
        assertNotNull(mixedMsg)
        assertTrue(mixedMsg!!.contains("没结束的训练「未完成的腿日」"))

        val singleSession = mapOf(10L to "session")
        val activeMsg = trashConflictSummary(singleSession, titles, activeWorkout = true, hasPendingSnapshot = false)
        assertNotNull(activeMsg)
        assertTrue(activeMsg!!.contains("进行中的训练"))

        val pendingMsg = trashConflictSummary(singleSession, titles, activeWorkout = false, hasPendingSnapshot = true)
        assertNotNull(pendingMsg)
        assertTrue(pendingMsg!!.contains("快照"))

        assertNull(trashConflictSummary(singleSession, titles, activeWorkout = false, hasPendingSnapshot = false))
        assertNull(trashConflictSummary(mapOf(11L to "workout"), titles, activeWorkout = true, hasPendingSnapshot = true))
    }

    @Test
    fun agentDialogsDifferentiateFirstGenerationFromRegeneration() {
        val first = agentActionDialog("生成")
        assertFalse(first.destructive)
        assertTrue(first.message.contains("只读"))
        assertTrue(first.message.contains("保管"))
        assertFalse(first.message.contains("失效"))

        val regen = agentActionDialog("重新生成")
        assertTrue(regen.destructive)
        assertTrue(regen.message.contains("已有令牌将立即失效"))

        val revoke = agentActionDialog("吊销")
        assertTrue(revoke.destructive)
        assertTrue(revoke.message.contains("无法再读取数据"))
    }

    @Test
    fun agentTokenMaskingAndCopyGuardAvoidLeakAndBlankCopy() {
        assertEquals("", maskToken(""))
        assertEquals("••••••••••••", maskToken("abc"))
        assertTrue(maskToken("super-secret-token-value").all { it == '•' })
        assertFalse(maskToken("super-secret-token-value").contains("super"))

        assertNull(copyableToken(""))
        assertNull(copyableToken("   "))
        assertEquals("tok_123", copyableToken("tok_123"))
    }

    @Test
    fun tokenPreviewNeverSurvivesRefreshOrGetsRestoredBySameSecondMetadata() {
        val time = "2026-12-27T08:00:00"
        val preview = AgentTokenPreview(json("token" to "synthetic", "createdAt" to time), 4)
        assertEquals("synthetic", preview.read(4))
        assertNull(preview.read(5))
        assertFalse(preview.status.has("token"))
        assertTrue(preview.status.getBoolean("exists"))
        assertEquals(time, preview.status.getString("createdAt"))
        preview.clear()
        assertNull(preview.read(4))
        for (metadata in listOf(json("exists" to false), json("exists" to true, "createdAt" to time))) {
            assertNull(AgentTokenPreview(metadata, 4).read(4))
        }
        val replacement = AgentTokenPreview(json("token" to "replacement", "createdAt" to time), 5)
        assertEquals("replacement", replacement.read(5))
        assertNull(preview.read(5))
    }

    @Test
    fun releaseMetadataIncludesDateAndCountRespectingDevFlag() {
        val release = Release(
            "0.2.0",
            listOf(
                "发布日期：2026-12-27",
                "### 新增",
                "- 改进首页布局",
                "- 保留草稿状态",
                "```",
                "- 这是代码示例不计入条数",
                "```",
                "### 开发细节",
                "- 调整缓存索引"
            )
        )
        assertEquals("2026-12-27", release.releaseDate())
        assertEquals(2, release.changeCount(dev = false))
        assertEquals(3, release.changeCount(dev = true))
        assertEquals("2026-12-27 · 2 条改动", release.collapsedMeta(dev = false))
        assertEquals("2026-12-27 · 3 条改动", release.collapsedMeta(dev = true))

        val proseOnly = Release("0.1.0", listOf("首个原生测试版，提供训练、饮食、身体档案、日记及照片管理。"))
        assertEquals("", proseOnly.releaseDate())
        assertEquals(0, proseOnly.changeCount(dev = false))
        assertEquals("", proseOnly.collapsedMeta(dev = false))
    }
}
