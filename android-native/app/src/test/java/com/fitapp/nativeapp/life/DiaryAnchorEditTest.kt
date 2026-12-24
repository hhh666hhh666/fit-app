package com.fitapp.nativeapp

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Test

class DiaryAnchorEditTest {
    @Test fun deletingFirstAdjacentPhotoLineKeepsMarkAtSecondPhotoStart() {
        val photo7=photoMarkdown("diary",7)
        val photo8=photoMarkdown("diary",8)
        val photo9=photoMarkdown("diary",9)
        val initial="$photo7\n$photo8\n"
        val line1End=photo7.length+1

        for(selection in listOf(TextRange(0,line1End),TextRange(line1End,0))) {
            val positions=Anchors(initial)
            val mark=positions.track(line1End)
            positions.update("$photo8\n",selection,TextRange(0))
            assertEquals(0,mark.position)
            assertEquals(photo9.length+1,positions.insert(mark,photo9))
            assertEquals("$photo9\n$photo8\n",positions.text)
        }
    }

    @Test fun absentOrStaleSelectionCannotSplitASurvivingAttachment() {
        for(kind in listOf("diary","meal","reference")) {
            fun line(id:Long)=if(kind=="reference") "[训练](fit-ref:workout:$id)\n"
                else photoMarkdown(kind,id)+"\n"
            for(old in listOf(null,TextRange(3))) {
                val first=line(7)
                val survivor=line(81)
                val positions=Anchors(first+survivor)
                val mark=positions.track(first.length)
                if(old==null) positions.update(survivor)
                else positions.update(survivor,old,TextRange(1))
                assertEquals(0,mark.position)
                positions.insert(mark,line(9).trimEnd())
                assertEquals(line(9)+survivor,positions.text)
            }
        }
    }

    @Test fun placingCursorInsideAnAttachmentKeepsItWholeButPlainTextCanStillSplit() {
        val photo=photoMarkdown("diary",7)
        val positions=Anchors("文字\n$photo")
        val mark=positions.track(6)
        positions.insert(mark,"分隔")
        assertEquals("文字\n分隔\n$photo",positions.text)
        positions.insert(positions.track(1),"插入")
        assertEquals("文\n插入\n字\n分隔\n$photo",positions.text)
    }

    @Test fun reverseSelectionDistinguishesIdenticalPhotoLines() {
        val photo7=photoMarkdown("diary",7)
        val photo9=photoMarkdown("diary",9)
        val photo10=photoMarkdown("diary",10)
        val lineLen=photo7.length+1
        val initial="$photo7\n$photo7\n"

        // Reverse-selecting and deleting the first copy moves the second line's mark to index 0.
        run {
            val positions=Anchors(initial)
            val first=positions.track(0)
            val second=positions.track(lineLen)
            positions.update("$photo7\n",TextRange(lineLen,0),TextRange(0))
            assertEquals(0,first.position)
            assertEquals(0,second.position)
            positions.insert(second,photo10)
            positions.insert(first,photo9)
            assertEquals("$photo9\n$photo10\n$photo7\n",positions.text)
        }

        // Reverse-selecting and deleting the second copy leaves the second line's mark after the first line.
        run {
            val positions=Anchors(initial)
            val first=positions.track(0)
            val second=positions.track(lineLen)
            positions.update("$photo7\n",TextRange(initial.length,lineLen),TextRange(lineLen))
            assertEquals(0,first.position)
            assertEquals(lineLen,second.position)
            positions.insert(second,photo10)
            positions.insert(first,photo9)
            assertEquals("$photo9\n$photo7\n$photo10\n",positions.text)
        }
    }

    @Test fun pastingSimilarPrefixOrReplacementShiftsFollowingMark() {
        val photo7=photoMarkdown("diary",7)
        val photo8=photoMarkdown("diary",8)
        val photo9=photoMarkdown("diary",9)
        val photo10=photoMarkdown("diary",10)
        val line1End=photo7.length+1
        val initial="$photo7\n$photo8\n"

        // Replacing the first line by pasting two lines whose second line shares photo8's prefix.
        run {
            val positions=Anchors(initial)
            val mark=positions.track(line1End)
            val pasted="$photo7\n$photo9\n"
            positions.update("$pasted$photo8\n",TextRange(0,line1End),TextRange(pasted.length))
            assertEquals(pasted.length,mark.position)
            positions.insert(mark,photo10)
            assertEquals("$photo7\n$photo9\n$photo10\n$photo8\n",positions.text)
        }

        // Equal-length replacement of the first line keeps the mark at the start of photo8.
        run {
            val positions=Anchors(initial)
            val mark=positions.track(line1End)
            val pasted="$photo9\n"
            positions.update("$pasted$photo8\n",TextRange(0,line1End),TextRange(pasted.length))
            assertEquals(pasted.length,mark.position)
            positions.insert(mark,photo10)
            assertEquals("$photo9\n$photo10\n$photo8\n",positions.text)
        }

        // Replacing the first line with a partial prefix still keeps the mark outside photo8.
        run {
            val positions=Anchors(initial)
            val mark=positions.track(line1End)
            val prefix="![图片](diary-photo:"
            positions.update("$prefix$photo8\n",TextRange(0,line1End),TextRange(prefix.length))
            assertEquals(prefix.length,mark.position)
            positions.insert(mark,photo9)
            assertEquals("$prefix\n$photo9\n$photo8\n",positions.text)
        }
    }

    @Test fun plainTextEditsAndNoSelectionFallbackRespectCaretSemantics() {
        // Backspace in repeated characters removes the character before the caret.
        run {
            val positions=Anchors("aaaa")
            val m1=positions.track(1)
            val m2=positions.track(2)
            val m3=positions.track(3)
            positions.update("aaa",TextRange(2),TextRange(1))
            assertEquals(1,m1.position)
            assertEquals(1,m2.position)
            assertEquals(2,m3.position)
        }

        // Forward delete in repeated characters removes the character after the caret.
        run {
            val positions=Anchors("aaaa")
            val m1=positions.track(1)
            val m2=positions.track(2)
            val m3=positions.track(3)
            positions.update("aaa",TextRange(1),TextRange(1))
            assertEquals(1,m1.position)
            assertEquals(1,m2.position)
            assertEquals(2,m3.position)
        }

        // Pasting repeated text at caret 0 shifts the mark after the inserted text.
        run {
            val positions=Anchors("左左")
            val mark=positions.track(1)
            positions.update("左左左",TextRange(0),TextRange(1))
            assertEquals(2,mark.position)
        }

        // Reverse-selecting and deleting the first repeated word moves the mark to 0.
        run {
            val positions=Anchors("abcdabcd")
            val mark=positions.track(4)
            positions.update("abcd",TextRange(4,0),TextRange(0))
            assertEquals(0,mark.position)
        }

        // When a collapsed new selection does not end at the shifted selection end, fall back to prefix/suffix diff.
        run {
            val positions=Anchors("a\nb\na\n")
            val mark=positions.track(4)
            positions.update("x\nb\na\n",TextRange(0,6),TextRange(1))
            assertEquals(4,mark.position)
        }

        // Calling update without selections remains compatible.
        run {
            val positions=Anchors("左右")
            val mark=positions.track(1)
            positions.update("新的左右")
            assertEquals(3,mark.position)
        }
    }

    @Test fun outOfOrderCompletionCancellationAndReplacementKeepOrder() {
        val photo7=photoMarkdown("diary",7)
        val photo8=photoMarkdown("diary",8)
        val photo9=photoMarkdown("diary",9)
        val photo10=photoMarkdown("diary",10)
        val photo11=photoMarkdown("diary",11)
        val line1End=photo7.length+1
        val initial="$photo7\n$photo8\n"

        run {
            val positions=Anchors(initial)
            val m0=positions.track(line1End)
            val cancelled=positions.track(line1End)
            val m1=positions.track(line1End)
            val m2=positions.track(line1End)
            positions.remove(cancelled)
            positions.update("$photo8\n",TextRange(line1End,0),TextRange(0))
            assertEquals(0,positions.insert(cancelled,photoMarkdown("diary",99)))
            positions.insert(m2,photo11)
            positions.insert(m0,photo9)
            positions.insert(m1,photo10)
            assertEquals("$photo9\n$photo10\n$photo11\n$photo8\n",positions.text)
            assertEquals(0,positions.insert(m0,photoMarkdown("diary",100)))
        }

        // Replacing across a mark clamps it to the start of the replacement while shifting trailing marks.
        run {
            val positions=Anchors(initial)
            val covered=positions.track(line1End)
            val trailing=positions.track(initial.length)
            val replacement="![图片"
            positions.update("$replacement${photo8.drop(4)}\n",TextRange(0,line1End+4),TextRange(replacement.length))
            assertEquals(0,covered.position)
            assertEquals(positions.text.length,trailing.position)
        }
    }

    @Test fun formatSelectionWrapperAndPrefixKeepMarksAccurate() {
        // Code block wrapper with reversed selection keeps marks outside the replaced span.
        run {
            val raw=TextFieldValue("一\n二\n三",TextRange(3,0))
            val positions=Anchors(raw.text)
            val before=positions.track(0)
            val after=positions.track(4)
            val formatted=formatSelection(raw,"代码")
            positions.update(formatted.text,raw.selection,formatted.selection)
            assertEquals(0,before.position)
            assertEquals(formatted.text.length-1,after.position)
        }

        // Line prefix formatting falls back to prefix/suffix diff and keeps the line-start mark outside "- ".
        run {
            val raw=TextFieldValue("a\nb",TextRange(3))
            val positions=Anchors(raw.text)
            val lineStart=positions.track(2)
            val lineEnd=positions.track(3)
            val formatted=formatSelection(raw,"列表")
            positions.update(formatted.text,raw.selection,formatted.selection)
            assertEquals(2,lineStart.position)
            assertEquals(5,lineEnd.position)
        }
    }
}
