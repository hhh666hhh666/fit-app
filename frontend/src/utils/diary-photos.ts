import { ref } from 'vue'
import { currentUserId } from './current-user'
import { loadDraft, saveDraft, type DiaryDraft } from './diary-draft'
import { DiaryInsertions, type DiaryCursor } from './diary-insert'
import { pickDiaryPhotos } from './photo'

interface Editor {
  read: () => DiaryDraft
  insert: (patch: { content: string; index: number; length: number }) => void
}
interface Session {
  positions: DiaryInsertions
  editor?: Editor
  scope: AbortController
  draft: DiaryDraft
}

// 退出编辑页后仍可向原草稿写入。重新打开同一篇时，把未完成的位置交回新的编辑器。
export const draftPhotoRevision = ref(0)
const sessions = new Map<string, Session>()
const key = (id: number | null) => `${currentUserId()}:${id ?? 'new'}`

export function connectDiary(id: number | null, editor: Editor) {
  const k = key(id)
  const session = sessions.get(k) ?? {
    positions: new DiaryInsertions(), scope: new AbortController(), draft: editor.read(), editor
  }
  session.editor = editor
  const { positions, scope } = session
  positions.sync(editor.read().content)
  sessions.set(k, session)

  function cleanup() {
    if (!session.editor && !positions.pending && sessions.get(k) === session) sessions.delete(k)
  }

  async function pick(cursor: DiaryCursor) {
    const owner = uni.getStorageSync('fitapp_token')
    if (!owner || key(id) !== k || scope.signal.aborted) return
    const tasks = await pickDiaryPhotos(scope.signal)
    if (session.editor) positions.sync(session.editor.read().content)
    const marks = tasks.map(() => positions.reserve(cursor.pos))
    tasks.forEach(async (task, i) => {
      const photoId = await task
      if (scope.signal.aborted || owner !== uni.getStorageSync('fitapp_token') || key(id) !== k) {
        marks[i](null)
        cleanup()
        return
      }
      const draft = session.editor?.read() ?? loadDraft(id) ?? session.draft
      positions.sync(draft.content)
      const patch = marks[i](photoId)
      if (patch) {
        if (session.editor) session.editor.insert(patch)
        else saveDraft(id, { ...draft, content: patch.content })
        if (id == null) draftPhotoRevision.value++
      }
      cleanup()
    })
  }

  return {
    positions, pick,
    disconnect(discard = false) {
      if (session.editor !== editor) return
      session.draft = editor.read()
      session.editor = undefined
      if (discard || !positions.pending) {
        scope.abort()
        sessions.delete(k)
      }
    }
  }
}
