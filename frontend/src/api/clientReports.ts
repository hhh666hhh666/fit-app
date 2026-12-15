import type { App } from 'vue'
import type { Action } from '@/utils/diagnostics'
import { API_BASE } from './base'

const routes: Record<Action, string> = {
  请求: 'client.request', 保存训练: 'client.workout', 图片: 'client.photo', 上传照片: 'client.upload',
  识别: 'client.recognize', 管理: 'private', 补传: 'client.retry'
}
const enabled = import.meta.env.VITE_CLIENT_REPORTS === 'true'
const steps: string[] = []
let owner = ''
let pending: AbortController | undefined

export function clearReports() {
  owner = ''
  steps.length = 0
  pending?.abort()
  pending = undefined
}

function session() {
  const token = uni.getStorageSync('fitapp_token') || ''
  if (owner !== token) {
    clearReports()
    owner = token
  }
  return owner
}

export function remember(action: Action) {
  if (!enabled) return
  try {
    if (!session()) return
    steps.push(routes[action])
    if (steps.length > 20) steps.shift()
  } catch { clearReports() }
}

// 只从本站构建产物提取结构化位置，原始 URL、消息和栈均不发送。
function frames(error: unknown) {
  if (!(error instanceof Error) || !error.stack) return []
  const result = []
  for (const line of error.stack.slice(0, 4096).split('\n').slice(1)) {
    const match = /(?:^|[\s(@])((?:https?:\/\/[^/\s]+)\/(assets\/[a-zA-Z0-9_-]{1,80}\.js)):(\d{1,7}):(\d{1,7})\)?$/.exec(line)
    if (!match || new URL(match[1]).origin !== location.origin) continue
    const row = Number(match[3]), column = Number(match[4])
    if (!row || !column || row > 1000000 || column > 1000000) continue
    const module = /workout|session/i.test(match[2]) ? 'workout'
      : /photo/i.test(match[2]) ? 'photo' : /diet/i.test(match[2]) ? 'diet' : 'app'
    result.push({ module, asset: match[2], line: row, column })
    if (result.length === 3) break
  }
  return result
}

async function send(type: string, error: unknown) {
  let controller: AbortController | undefined
  let timeout: ReturnType<typeof setTimeout> | undefined
  try {
    if (!enabled || !session() || pending) return
    const sensitive = /\/pages\/(account|login|profile|body|bowel|diary)(?:[/?#-]|$)/.test(location.hash)
    const route = sensitive ? 'private' : steps[steps.length - 1] || 'client.app'
    const id = Array.from(crypto.getRandomValues(new Uint8Array(16)), n => n.toString(16).padStart(2, '0')).join('')
    const payload = { id, type, route, version: __APP_VERSION__, actions: steps.slice(),
      frames: route === 'private' ? [] : frames(error) }
    controller = pending = new AbortController()
    timeout = setTimeout(() => controller?.abort(), 5000)
    await fetch(API_BASE + '/diagnostics/client', {
      method: 'POST', signal: controller.signal, credentials: 'omit', redirect: 'error',
      headers: { Authorization: 'Bearer ' + owner, 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    })
  } catch { /* 上报失败保持静默，不触发业务重试。 */ }
  finally {
    clearTimeout(timeout)
    if (pending === controller) pending = undefined
  }
}

export function installReports(app: App) {
  if (!enabled) return
  const previous = app.config.errorHandler
  app.config.errorHandler = (error, instance, info) => {
    void send('RENDER', error)
    previous?.(error, instance, info)
  }
  window.addEventListener('error', event => { if (event.error) void send('SCRIPT', event.error) })
  window.addEventListener('unhandledrejection', event => { void send('UNHANDLED_REJECTION', event.reason) })
  window.addEventListener('storage', clearReports)
}
