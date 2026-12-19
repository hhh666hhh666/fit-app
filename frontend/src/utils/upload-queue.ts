import { computed, reactive, shallowRef, watch } from 'vue'
import type { MealKey } from '@/api/nutrition'

export const MEAL_LABEL: Record<MealKey, string> = {
  breakfast: '早餐', lunch: '午餐', dinner: '晚餐', snack: '加餐'
}

type Stage = '排队中' | '准备照片' | '正在上传' | 'AI 识别中' | '正在保存' | '已保存' | '上传失败'
type MealTarget = { kind: 'meal'; date: string; meal: MealKey }
export type UploadTarget = MealTarget | { kind: 'diary' } | { kind: 'avatar' }
  | { kind: 'food'; foodId: number } | { kind: 'ai'; label: string }
export type UploadItem = UploadTarget & {
  id: number
  number: number
  stage: Stage
  fraction: number
  error: string
}
export type UploadRun<T> = (signal: AbortSignal, progress: (fraction: number) => void) => Promise<T>
interface Job {
  run: UploadRun<void>
  complete: () => void
  release: () => void
  controller: AbortController
  frame?: number
  target: number
}

// 只有展示信息进入 Vue。临时地址由任务持有，失败保留以便重试，成功、移除或登出即释放。
export const uploads = reactive<UploadItem[]>([])
export const mealUpload = computed(() => uploads.some(item => item.kind === 'meal' && item.stage !== '已保存'))
const jobs = new Map<number, Job>()
const saved = shallowRef<UploadTarget>()
let sequence = 0
let number = 0
let dismiss: ReturnType<typeof setTimeout> | undefined

export function onMealPhotosSaved(refresh: (date: string, meal: MealKey) => void) {
  // 两个请求可在同一轮完成，不能让 Vue 合并掉不同餐次的通知。
  return onImageSaved(item => { if (item.kind === 'meal') refresh(item.date, item.meal) })
}

export function onImageSaved(refresh: (target: UploadTarget) => void) {
  return watch(saved, item => { if (item) refresh(item) }, { flush: 'sync' })
}

export function uploadPercent(items: UploadItem[]) {
  if (!items.length) return 0
  if (items.every(item => item.stage === '已保存')) return 100
  const sum = items.reduce((n, item) => n + item.fraction, 0)
  return Math.min(99.99, Math.floor(sum * 10000 / items.length) / 100)
}

// 上报稀疏时将大步拆成小步。只追到实际传输进度，网络停顿不自行增加。
export function advanceProgress(value: number, target: number, elapsedMs: number) {
  const gap = target - value
  if (gap <= 0.0001) return target
  const dt = Math.min(50, Math.max(0, elapsedMs))
  return value + Math.min(gap * (1 - Math.exp(-dt / 135)), dt / 3000)
}

function report(item: UploadItem, job: Job, fraction: number) {
  if (job.controller.signal.aborted || item.stage === '上传失败' || item.stage === 'AI 识别中') return
  // AI 的文件传输可以单独完成，整个任务仍要等识别结果。迟到的进度帧不能把它退回上传中。
  if (item.kind === 'ai' && fraction >= 1) {
    if (job.frame != null) cancelAnimationFrame(job.frame)
    job.frame = undefined
    item.fraction = 1
    item.stage = 'AI 识别中'
    return
  }
  job.target = Math.max(job.target, Math.min(fraction, 0.9999))
  item.stage = fraction < 1 ? '正在上传' : '正在保存'
  if (job.frame != null || job.target === item.fraction) return
  if (typeof requestAnimationFrame === 'undefined' || window.matchMedia?.('(prefers-reduced-motion: reduce)').matches) {
    item.fraction = job.target
    return
  }
  let previous = performance.now()
  function tick(now: number) {
    item.fraction = advanceProgress(item.fraction, job.target, now - previous)
    previous = now
    job.frame = item.fraction < job.target ? requestAnimationFrame(tick) : undefined
  }
  job.frame = requestAnimationFrame(tick)
}

function release(id: number) {
  const job = jobs.get(id)
  if (!job) return
  jobs.delete(id)
  if (job.frame != null) cancelAnimationFrame(job.frame)
  job.controller.abort()
  job.release()
}

function pump() {
  let slots = 2 - uploads.filter(item =>
    !['排队中', '上传失败', '已保存'].includes(item.stage)).length
  for (const item of uploads) {
    if (!slots) break
    if (item.stage !== '排队中') continue
    slots--
    item.stage = '准备照片'
    void send(item, jobs.get(item.id)!)
  }
  if (uploads.length && uploads.every(item => item.stage === '已保存')) {
    clearTimeout(dismiss)
    dismiss = setTimeout(resetUploads, 1000)
  }
}

async function send(item: UploadItem, job: Job) {
  const { signal } = job.controller
  try {
    await job.run(signal, value => report(item, job, value))
  } catch (error) {
    if (signal.aborted) return
    if (job.frame != null) cancelAnimationFrame(job.frame)
    job.frame = undefined
    job.target = 0
    if (item.stage !== 'AI 识别中') item.fraction = 0
    item.stage = '上传失败'
    item.error = error instanceof Error ? error.message : '上传失败'
    pump()
    return
  }
  if (signal.aborted) return
  item.stage = '已保存'
  item.fraction = 1
  job.complete()
  release(item.id)
  saved.value = item
  pump()
}

// 失败时保留原任务，重试仍把结果交还给原调用方。移除、取消和切换账号则返回 null。
export function enqueueUpload<T>(target: UploadTarget, run: UploadRun<T>,
  options: { release?: () => void; scope?: AbortSignal } = {}): Promise<T | null> {
  const { scope } = options
  if (scope?.aborted) {
    options.release?.()
    return Promise.resolve(null)
  }
  if (!jobs.size) resetUploads()
  const id = ++sequence
  return new Promise(resolve => {
    const item = reactive<UploadItem>({ ...target, id, number: ++number, stage: '排队中', fraction: 0, error: '' })
    const cancel = () => cancelUpload(item)
    scope?.addEventListener('abort', cancel, { once: true })
    let result: T
    jobs.set(id, {
      controller: new AbortController(), target: 0,
      async run(signal, progress) {
        result = await run(signal, progress)
      },
      complete: () => resolve(result),
      release() {
        scope?.removeEventListener('abort', cancel)
        options.release?.()
        resolve(null)
      }
    })
    uploads.push(item)
    pump()
  })
}

export function cancelUpload(item: UploadItem) {
  if (item.stage === '正在保存' || item.stage === '已保存') return
  const index = uploads.indexOf(item)
  if (index === -1) return
  uploads.splice(index, 1)
  release(item.id)
  pump()
}

export function retryUpload(item: UploadItem) {
  if (item.stage !== '上传失败' || !jobs.has(item.id)) return
  item.fraction = 0
  item.stage = '排队中'
  item.error = ''
  uploads.splice(uploads.indexOf(item), 1)
  uploads.push(item)
  pump()
}

export function resetUploads() {
  clearTimeout(dismiss)
  for (const id of jobs.keys()) release(id)
  uploads.length = 0
  number = 0
  saved.value = undefined
}
