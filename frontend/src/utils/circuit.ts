/** 计划编辑、预览和训练会话共用的循环组号（ADR 0028）。 */
export const CIRCUIT_LABELS = ['A', 'B', 'C', 'D', 'E', 'F', 'G', 'H', 'I'] as const

export function circuitLabel(no: number | null | undefined): string {
  if (no == null) return ''
  return CIRCUIT_LABELS[no - 1] ?? String(no)
}
