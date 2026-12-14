import { onUnmounted, ref } from 'vue'
import { ApiError } from '@/api'

export const stamp = (ms?: number) => ms ? new Date(ms + 28800000).toISOString().slice(0, 19).replace('T', ' ') : '未知'
export const recent = (hours: number) => {
  const end = Date.now()
  return [stamp(end - hours * 3600000), stamp(end)]
}
export const bounds = (range: string[]) => ({
  start: Date.parse(range[0].replace(' ', 'T') + '+08:00'),
  end: Date.parse(range[1].replace(' ', 'T') + '+08:00')
})

export function useLoad() {
  const busy = ref(false)
  const message = ref('')
  let alive = true
  onUnmounted(() => { alive = false })
  async function run(action: (active: () => boolean) => Promise<void>) {
    if (busy.value) return
    busy.value = true
    message.value = ''
    try {
      await action(() => alive)
    } catch (e) {
      message.value = e instanceof ApiError && e.code > 0 ? e.message : '加载失败，请稍后重试'
    } finally {
      busy.value = false
    }
  }
  return { busy, message, run }
}
