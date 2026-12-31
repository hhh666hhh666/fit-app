package com.fitapp.nativeapp

import androidx.compose.runtime.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.time.LocalDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Positions are ordered by selection. All unconfirmed marks stay outside Markdown. */
internal class Anchors(var text:String) {
    class Anchor(var position:Int)
    private val anchors=mutableListOf<Anchor>()
    fun track(at:Int)=Anchor(attachmentBoundary(text,at.coerceIn(0,text.length))).also { anchors.add(it) }
    fun remove(anchor:Anchor) { anchors.remove(anchor) }
    fun update(next:String)=update(next,null,null)
    fun update(next:String,oldSelection:TextRange?,newSelection:TextRange?) {
        if(text==next) return
        if(anchors.isEmpty()) { text=next; return }
        val shift=next.length-text.length
        fun matches(left:Int,right:Int):Boolean {
            val nextRight=right+shift
            return left>=0 && right>=left && right<=text.length &&
                nextRight>=left && nextRight<=next.length &&
                text.regionMatches(0,next,0,left) &&
                text.regionMatches(right,next,nextRight,text.length-right)
        }
        var left=-1
        var right=-1
        if(oldSelection!=null && newSelection!=null) {
            val oldStart=oldSelection.min
            val oldEnd=oldSelection.max
            val newStart=newSelection.min
            val newEnd=newSelection.max
            val valid=oldStart>=0 && oldEnd<=text.length && newStart>=0 && newEnd<=next.length
            if(valid) when {
                // Replace, delete, paste, wrapper format, or insert anchored at the previous selection.
                newStart>=oldStart && newEnd<=oldEnd+shift &&
                    (newEnd==oldEnd+shift || oldSelection.collapsed || !newSelection.collapsed) &&
                    matches(oldStart,oldEnd) -> {
                    left=oldStart; right=oldEnd
                }
                // Backspace ending at the previous selection end.
                newSelection.collapsed && newStart<oldStart && newEnd==oldEnd+shift &&
                    matches(newStart,oldEnd) -> {
                    left=newStart; right=oldEnd
                }
                // Forward delete starting at the collapsed caret.
                oldSelection.collapsed && newSelection.collapsed && newStart==oldStart && shift<0 &&
                    matches(oldStart,oldStart-shift) -> {
                    left=oldStart; right=oldStart-shift
                }
            }
        }
        if(left<0) {
            left=0
            val limit=minOf(text.length,next.length)
            while(left<limit && text[left]==next[left]) left++
            right=text.length
            while(right>left && right+shift>left && text[right-1]==next[right+shift-1]) right--
        }
        anchors.forEach {
            val at=when {
                it.position<=left -> it.position
                it.position>=right -> it.position+shift
                else -> left
            }
            // With stale IME selections, the longest shared prefix can stop inside a surviving link.
            it.position=attachmentBoundary(next,at)
        }
        text=next
    }
    fun insert(anchor:Anchor,body:String):Int {
        val index=anchors.indexOf(anchor)
        if(index<0) return 0
        val at=anchor.position
        val prefix=if(at>0 && text[at-1]!='\n') "\n" else ""
        val block=prefix+body+"\n"
        anchors.forEachIndexed { k, mark ->
            if(mark.position>at || mark.position==at && k>index) mark.position+=block.length
            else if(mark.position==at && k<index) mark.position+=prefix.length
        }
        remove(anchor)
        text=text.substring(0,at)+block+text.substring(at)
        return block.length
    }
}

internal fun draftKey(id:Long)="diary.draft.$id"
internal fun photoMarkdown(kind:String,id:Long)="![图片]($kind-photo:$id)"
internal fun refMarkdown(row:Obj)="["+refTitle(row).replace("[","").replace("]","")+"](fit-ref:${row.getString("key")})"

private val drafts=mutableStateMapOf<Pair<Long,Long>,Draft>()

internal fun FitApp.unsafeDraft() = drafts.values.any {
    it.app === this && it.current && (it.saving || it.failed || it.uncertain || it.picker != null)
}

// Scan persisted drafts across all months, including the new-entry draft (id 0).
internal fun draftPhotoIds(snapshots: List<String>): Set<Long> = snapshots.flatMapTo(mutableSetOf()) {
    val source = Obj(it)
    check(source.opt("content") is String) { "无法核对本机草稿，请保留图片" }
    diaryPhotoIds(source.getString("content"))
}

internal fun FitApp.pendingDiaryPhotoIds(): Set<Long> = drafts.values
    .filter { it.app === this && it.current && (it.dirty || it.saving || it.uncertain) }
    .flatMapTo(mutableSetOf()) { diaryPhotoIds(it.value.text) }

fun clearDiaryMemory() {
    clearRestoreMemory()
    drafts.values.forEach { it.closed=true }
    drafts.clear()
}

internal suspend fun draftFor(app:FitApp,id:Long):Draft {
    val epoch=app.epoch
    val key=app.userId to id
    drafts[key]?.let { return it }
    val stored=app.load(draftKey(id))?.let { Obj(it) }
    val source=stored ?: if(id>0L) app.get("/diary/$id") as Obj else
        json("title" to "", "content" to "", "writtenAt" to LocalDateTime.now().format(minuteFormat))
    if(app.epoch!=epoch) throw CancellationException()
    return drafts.getOrPut(key) { Draft(app,id,source,stored!=null) }
}
internal fun memoryDraft(app:FitApp,id:Long)=drafts[app.userId to id]

internal fun savedDiaryId(id: Long, result: Obj): Long {
    // JSONObject.getLong may silently truncate a fractional ID.
    val saved = result.opt("id")?.toString()?.toLongOrNull()
    if (saved == null || saved <= 0 || (id > 0 && saved != id)) {
        throw ApiError(-1, "日记编号未确认，请核对保存结果")
    }
    return saved
}

/** Spans screen changes so unfinished photo callbacks can update the correct draft. */
internal class Draft(val app:FitApp,val id:Long,source:Obj,restored:Boolean) {
    private val owner=app.userId
    private val session=app.epoch
    private val serial=Mutex()
    private var rev=source.optLong("revision")
    private var editors = 0
    var dirty by mutableStateOf(restored)
    var failed by mutableStateOf(false)
    var closed=false
    var saving by mutableStateOf(false)
    var uncertain by mutableStateOf(source.optBoolean("pending"))
    var at by mutableStateOf(source.str("writtenAt").toMinute())
    var title by mutableStateOf(source.str("title"))
    var value by mutableStateOf(TextFieldValue(source.str("content")))
    val positions=Anchors(value.text)
    var picker:Anchors.Anchor?=null
    val group="diary:$owner:$id"
    val current get()=!closed && app.userId==owner && session==app.epoch
    private fun payload()=json("title" to title,"content" to value.text,"writtenAt" to at.format(minuteFormat))

    fun edit(input:TextFieldValue) {
        if(saving || !current) return
        val modified=value.text!=input.text
        positions.update(input.text,value.selection,input.selection)
        value=input
        if(modified) changed()
    }
    fun insert(mark:Anchors.Anchor,body:String) {
        if(!current || saving) return
        val at=mark.position
        val n=positions.insert(mark,body)
        if(n==0) return
        fun shifted(v:Int)=if(v<at) v else v+n
        val pos=value.selection
        value=TextFieldValue(positions.text,TextRange(shifted(pos.start),shifted(pos.end)))
        changed()
    }
    private fun persisted(pending:Boolean)=payload().put("pending",pending).put("revision",rev).toString()

    fun changed() {
        if(!current || saving) return
        dirty=true
        val change=++rev
        app.run {
            serial.withLock {
                if(current && rev==change && !saving) {
                    try {
                        app.store(draftKey(id),persisted(uncertain))
                        failed=false
                    } catch(e:CancellationException) { throw e }
                    catch(_:Exception) {
                        failed=true
                        app.toast("未保存到本机，请检查存储空间")
                    }
                }
            }
        }
    }
    private suspend fun finish(savedId: Long? = null) {
        if (!current) throw CancellationException()
        app.store(draftKey(id),null)
        if (!current) throw CancellationException()
        closed = true
        dirty = false
        uncertain = false
        drafts.remove(owner to id)
        // A return to the same draft during the write creates a new screen instance.
        // Follow that draft only. Do not pull the user back from another entry or the list.
        val screen = app.stack.lastOrNull()
        if (screen?.route == "diary-entry" && screen.id == id) {
            app.back()
            if (savedId != null) app.go("diary-entry", savedId)
        }
    }
    fun discard() {
        if(!current || saving) return
        saving=true
        app.cancelUploads(group)
        app.run {
            try {
                serial.withLock { finish() }
            } finally { saving=false }
        }
    }
    // Outgoing and incoming screens can share the same draft during a transition.
    suspend fun bindEditor(show: (Draft) -> Unit): Nothing {
        editors++
        try {
            show(this)
            awaitCancellation()
        } finally {
            editors--
            releaseIfClean()
        }
    }
    fun releaseIfClean() {
        if(editors == 0 && !dirty && !saving && !app.queued(group) && current && picker==null) {
            closed=true
            drafts.remove(owner to id)
        }
    }
    fun save(write: suspend (Obj) -> Obj = { body ->
        (if (id > 0) app.put("/diary/$id", body) else app.post("/diary", body)) as Obj
    }) {
        if(!current || saving || uncertain) return
        when {
            app.queued(group) -> return app.toast("图片尚未插入，请先完成或移除上传")
            at.isAfter(LocalDateTime.now()) -> return app.toast("时刻不能选未来")
            title.isBlank() && value.text.isBlank() -> return app.toast("写点什么再保存")
            title.length>50 || value.text.length>20000 -> return app.toast("标题最多 50 字，正文最多 20000 字")
        }
        saving=true
        app.run {
            try {
                serial.withLock {
                    val body=payload()
                    // A process death between POST and confirmation leaves a reviewable record.
                    app.store(draftKey(id),persisted(true))
                    dirty=true
                    uncertain=true
                    try {
                        val newId = savedDiaryId(id, write(body))
                        finish(newId)
                        app.toast("日记已保存")
                    } catch(e:ApiError) {
                        if(e.code!=-1 && e.code in 400..499) {
                            app.store(draftKey(id),persisted(false))
                            uncertain=false
                        }
                        throw e
                    }
                }
            } finally { saving=false }
        }
    }
}
