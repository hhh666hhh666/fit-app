import type { Session, SessionBlock, SessionSet } from './session'
import { muscleLabel } from './format.ts'
import { formatSetTargets, targetModeOf } from './plan-target.ts'

export interface SetTarget {
  reps: number | null
  weight: number | null
  floors: number | null
}

export interface PlanRow {
  exerciseId: number
  name: string
  muscle: string
  metric: string | null
  sets: SetTarget[]
  circuitNo: number | null
  // 仅会话编辑使用。已完成组留在原会话中，草稿只编辑余下的组。
  sourceIndex?: number
  completed?: number
  targetsChanged?: boolean
}

// 会话输入可能停在空白或单独的小数点。仅规范化目标草稿，保留会话输入原文。
function targetNumber(raw: string): number | null {
  if (!raw.trim()) return null
  const value = Number(raw)
  return Number.isFinite(value) && value >= 0 ? value : null
}

function targetOf(set: SessionSet): SetTarget {
  return {
    reps: targetNumber(set.r),
    weight: targetNumber(set.w),
    floors: targetNumber(set.f)
  }
}

export function sessionRows(session: Session): PlanRow[] {
  return session.blocks.map((b, sourceIndex) => ({
    sourceIndex,
    // 兼容没有动作 ID 的旧会话，应用时沿用原块。
    exerciseId: b.exerciseId ?? -1 - sourceIndex,
    name: b.name,
    muscle: b.muscle === muscleLabel('cardio') ? 'cardio' : b.muscle,
    metric: b.metric,
    circuitNo: b.circuitNo ?? null,
    completed: b.sets.filter(s => s.done).length,
    sets: b.sets.filter(s => !s.done).map(targetOf)
  }))
}

function sessionBlock(row: PlanRow, original?: SessionBlock): SessionBlock {
  if (original && !row.targetsChanged) return { ...original, circuitNo: row.circuitNo }
  const done = original?.sets.filter(s => s.done) ?? []
  const pending: SessionSet[] = row.sets.map(s => ({
    w: String(s.weight ?? ''), r: String(s.reps ?? ''), f: String(s.floors ?? ''),
    done: false, doneAt: null, dur: null
  }))
  const sets = [...done, ...pending]
  return {
    exerciseId: original ? original.exerciseId : row.exerciseId,
    name: row.name,
    muscle: muscleLabel(row.muscle),
    metric: row.metric ?? '',
    last: original?.last ?? '暂无记录',
    circuitNo: row.circuitNo,
    goal: formatSetTargets(sets.map(targetOf), targetModeOf(row.metric, row.muscle)),
    targetSets: sets.length, targetReps: null, targetWeight: null, sets
  }
}

/** 一次应用草稿。按原下标找回正在看的动作，移除后优先落在原位置。 */
export function applySessionPlan(session: Session, title: string, rows: PlanRow[]) {
  const kept = new Set(rows.map(row => row.sourceIndex))
  if (!rows.length || session.blocks.some((b, i) => !kept.has(i) && b.sets.some(s => s.done))) return false
  const blocks = rows.map(row => sessionBlock(row,
    row.sourceIndex == null ? undefined : session.blocks[row.sourceIndex]))
  if (blocks.some(b => !b.sets.length)) return false
  const current = rows.findIndex(row => row.sourceIndex === session.current)
  session.current = current >= 0 ? current : Math.min(session.current, blocks.length - 1)
  session.blocks = blocks
  session.title = title
  return true
}
