import { defineStore } from 'pinia'
import type { Session } from '@/utils/session'
import type { WorkoutDetail } from '@/api/workout'

// ── 刚结束的那次训练（汇总页读它；数据来自 POST /api/workouts 的响应）──
export const useTrainingStore = defineStore('training', {
  state: () => ({
    // 仅在打开本次计划编辑器时传递会话引用，编辑页取走即清空。
    editing: null as Session | null,
    current: null as WorkoutDetail | null
  }),
  actions: {
    setCurrent(detail: WorkoutDetail) {
      this.current = detail
    }
  }
})
