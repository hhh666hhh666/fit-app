/** 计划编辑、预览和训练会话共用的循环组号（ADR 0028）。 */
export const CIRCUIT_LABELS = ['A', 'B', 'C', 'D', 'E', 'F', 'G', 'H', 'I'] as const

export function circuitLabel(no: number | null | undefined): string {
  if (no == null) return ''
  return CIRCUIT_LABELS[no - 1] ?? String(no)
}

/** 按各组首次出现的顺序计算改动。同组动作可以不相邻，先算完再写回，避免互换组号时混组。 */
export function circuitRenumbering(rows: readonly { circuitNo: number | null }[]) {
  const numbers = new Map<number, number>()
  const changes: { index: number; circuitNo: number }[] = []
  rows.forEach(({ circuitNo }, index) => {
    if (circuitNo == null) return
    const next = numbers.get(circuitNo) ?? numbers.size + 1
    numbers.set(circuitNo, next)
    if (next !== circuitNo) changes.push({ index, circuitNo: next })
  })
  return changes
}
