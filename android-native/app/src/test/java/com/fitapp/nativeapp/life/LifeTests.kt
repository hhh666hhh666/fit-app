package com.fitapp.nativeapp

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Test

class DiaryTest {
    @Test fun everyCompletionOrderPreservesSelectionOrder() {
        val orders=listOf("012","021","102","120","201","210")
        for(order in orders) {
            val positions=Anchors("左右")
            val marks=List(3) { positions.track(1) }
            positions.update("新的左右")
            for(index in order) {
                val n=index.digitToInt()
                positions.insert(marks[n],photoMarkdown("diary",n+1L))
            }
            assertEquals("新的左\n![图片](diary-photo:1)\n![图片](diary-photo:2)\n![图片](diary-photo:3)\n右",positions.text)
        }
    }

    @Test fun cancellationAndReplacementCannotResurrectAnImage() {
        val positions=Anchors("a1234b")
        val first=positions.track(2)
        val next=positions.track(3)
        positions.remove(first)
        positions.update("ab")
        assertEquals(0,positions.insert(first,"取消"))
        positions.insert(next,"引用")
        assertEquals("a\n引用\nb",positions.text)
        assertEquals(0,positions.insert(next,"重复"))
    }

    @Test fun pickerAnchorMovesWhileEarlierUploadsFinish() {
        val positions=Anchors("左右")
        val first=positions.track(1)
        val picker=positions.track(1)
        positions.insert(first,"图")
        positions.update("左\n图\n刚写的右")
        positions.insert(picker,"训练")
        assertEquals("左\n图\n训练\n刚写的右",positions.text)
    }

    @Test fun selectionFormattingRetainsInnerText() {
        val raw=TextFieldValue("一\n二",TextRange(3,0))
        val code=formatSelection(raw,"代码")
        assertEquals("```\n一\n二\n```",code.text)
        assertEquals(TextRange(4,7),code.selection)
        val list=formatSelection(raw,"编号")
        assertEquals("1. 一\n2. 二",list.text)
        assertTrue(list.selection.collapsed)
        val link=formatSelection(TextFieldValue(""),"链接")
        assertEquals("[文字](https://)",link.text)
        assertEquals(TextRange(1,3),link.selection)
    }

    @Test fun onlyDiaryBlocksCanLoadLocalContent() {
        val entry="## 标题\n![图](meal-photo:8)\n[训练](fit-ref:workout:2)\n```\n![图](diary-photo:4)\n```"
        val parsed=parseDiary(entry)
        assertEquals(listOf("header","photo","ref","code"),parsed.map { it.kind })
        assertEquals("diet",parsed[1].body)
        assertEquals("workout:2",parsed[2].key)
        assertTrue(parseDiary(entry,false).none { it.kind=="photo" || it.kind=="ref" })
        assertTrue(parseDiary("![图](https://example.com)\n<img>\n[链接](javascript:bad)").all { it.kind=="text" })
        assertEquals("[链接](javascript:bad)",plainTitle("[链接](javascript:bad)"))
    }

    @Test fun accountKeysSeparateNewAndExistingDrafts() {
        assertNotEquals(draftKey(0),draftKey(18))
        assertNotEquals(draftKey(18),draftKey(19))
    }
}

class PreferencesTest {
    @Test fun preservingWaterStepAndExplicitlyClearingTargets() {
        val data=settingsPayload(json("waterStepMl" to 350),"high",true,"0.10",
            mapOf("targetWater" to "1800","targetProtein" to "70.5"))
        assertEquals(350,data.getInt("waterStepMl"))
        assertEquals(1800,data.getInt("targetWater"))
        assertEquals(70.5,data.getDouble("targetProtein"),0.001)
        assertTrue(data.has("targetFat") && data.isNull("targetFat"))
        assertTrue(data.getBoolean("smallPhotoOriginal"))
        assertEquals(0.1,data.getDouble("smallPhotoMb"),0.001)
    }

    @Test fun invalidUploadThresholdAndGoalsNeverSent() {
        for(threshold in listOf("0","0.09","1.111","50.1","NaN")) {
            assertTrue(runCatching { settingsPayload(json(),"high",true,threshold,emptyMap()) }.isFailure)
        }
        assertTrue(validThreshold("50"))
        for(value in listOf("2.5","-1","Infinity")) {
            assertTrue(runCatching { settingsPayload(json(),"high",false,"2",mapOf("targetWater" to value)) }.isFailure)
        }
    }

    @Test fun developerSectionsAreHiddenByDefault() {
        val notes=parseNotes("# 版本\r\n## 0.2.0\r\n新功能\r\n### 开发细节\r\n仅调试\r\n### 修复\r\n图片\r\n## 0.1.0\r\n首版")
        assertEquals(listOf("0.2.0","0.1.0"),notes.map { it.number })
        assertEquals("新功能\n### 修复\n图片",notes.first().body(false))
        assertTrue(notes.first().body(true).contains("仅调试"))
        assertEquals("首版",notes.last().body(false))
    }
}

class ReceiptTest {
    @Test fun sessionsMustBeRestoredOneAtATime() {
        assertNull(restoreReason(mapOf(1L to "session")))
        assertNull(restoreReason(mapOf(1L to "food",2L to "body")))
        assertNotNull(restoreReason(mapOf(1L to "session",2L to "body")))
        assertNotNull(restoreReason(mapOf(1L to "session",2L to "session")))
    }

    @Test fun onlyV1ReceiptsWithDatesCanBeTransferredToTraining() {
        fun raw(v:Int,started:Long)=json("type" to "session","session" to json(
            "abandonedAt" to 9000,"session" to json("v" to v,"startedAt" to started)
        )).let { "[$it]" }
        assertEquals(8000L,receivedPayload(raw(1,8000)).obj("session").getLong("startedAt"))
        for(invalid in listOf(raw(2,8000),raw(1,0),"[]","[{}]","invalid")) {
            assertTrue(runCatching { receivedPayload(invalid) }.isFailure)
        }
    }
}
