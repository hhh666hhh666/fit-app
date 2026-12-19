export interface DiaryCursor {
  readonly pos: number
  release(): void
}

// 上传中的位置只在内存中跟随编辑。正文和本机草稿永远只写已确认的图片引用。
export class DiaryInsertions {
  private text = ''
  private anchors = new Set<{ pos: number; upload: boolean }>()

  get pending() {
    for (const mark of this.anchors) if (mark.upload) return true
    return false
  }

  // 菜单、系统选图和引用弹层共用临时位置。跟随编辑与图片回填，但不算待上传的图片。
  track(pos: number): DiaryCursor {
    const mark = { pos, upload: false }
    this.anchors.add(mark)
    return {
      get pos() { return mark.pos },
      release: () => this.anchors.delete(mark)
    }
  }

  sync(next: string) {
    const old = this.text
    this.text = next
    if (!this.anchors.size || next === old) return
    // 一次输入、粘贴或删除改动的范围，边界处继续输入的文字放在图片之后。
    let start = 0
    while (start < old.length && old[start] === next[start]) start++
    let end = old.length
    const delta = next.length - old.length
    while (end > start && end + delta > start && old[end - 1] === next[end + delta - 1]) end--
    for (const mark of this.anchors) {
      if (mark.pos > start) mark.pos = mark.pos >= end ? mark.pos + delta : start
    }
  }

  reserve(pos: number) {
    const anchor = { pos, upload: true }
    this.anchors.add(anchor)
    return (id: number | null) => {
      if (!this.anchors.has(anchor)) return
      const index = anchor.pos
      const head = index && this.text[index - 1] !== '\n' ? '\n' : ''
      const block = id == null ? '' : `${head}![图片](diary-photo:${id})\n`
      // 同一位置的图片按选图顺序排列，后传完的第一张也能插到第二张前面。
      let after = false
      for (const mark of this.anchors) {
        if (mark === anchor) after = true
        if (!after && mark.pos === index && block) mark.pos += head.length
        else if (mark.pos > index || (after && mark.pos === index)) mark.pos += block.length
      }
      this.anchors.delete(anchor)
      if (!block) return
      this.text = this.text.slice(0, index) + block + this.text.slice(index)
      return { content: this.text, index, length: block.length }
    }
  }
}
