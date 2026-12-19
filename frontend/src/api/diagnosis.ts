import { remember } from './clientReports'
import { pushBack } from '@/utils/backStack'
import { operation, failed, type Action } from '@/utils/diagnostics'

export function begin(action: Action, allowed = true, sensitive = false) {
  if (allowed) remember(sensitive ? '管理' : action)
  return operation(action, location.hostname === 'appassets.androidplatform.net' ? 'ANDROID' : 'H5',
    typeof __APP_VERSION__ === 'string' ? __APP_VERSION__ : 'dev',
    allowed && import.meta.env.VITE_DIAGNOSTICS_ENABLED === 'true')
}

// 诊断字段只做排版，复制和手动选取始终使用原文。
export function offerCopy(title: string, text: string) {
  if (!text) return
  const doc = window.document
  if (doc.querySelector('.diagnostic-copy')) return
  const dialog = doc.createElement('dialog')
  dialog.className = 'diagnostic-copy'
  dialog.setAttribute('aria-label', title)
  const heading = doc.createElement('strong')
  heading.textContent = title
  const body = doc.createElement('details')
  const toggle = doc.createElement('summary')
  toggle.className = 'diagnostic-toggle'
  toggle.textContent = '诊断详情'
  body.append(toggle)
  body.className = 'diagnostic-body'
  const [time, platform, version, action, ...fields] = text.split('\n')
  const summary = doc.createElement('div')
  summary.textContent = [action, platform, version].join(' · ')
  body.append(summary)
  for (const line of ['时间 ' + time, ...fields]) {
    const split = line.indexOf(' ')
    const row = doc.createElement('div')
    row.className = 'diagnostic-row'
    const label = doc.createElement('span')
    label.textContent = line.slice(0, split)
    const value = doc.createElement('code')
    const raw = line.slice(split + 1)
    if (/^[a-f0-9]{32}$/.test(raw)) {
      // 窄屏优先在中点换行，避免末尾两三个字符单独占一行。
      value.append(raw.slice(0, 16), doc.createElement('wbr'), raw.slice(16))
    } else {
      value.textContent = raw
    }
    row.append(label, value)
    body.append(row)
  }

  const actions = doc.createElement('div')
  actions.className = 'diagnostic-actions'
  const dismiss = doc.createElement('button')
  dismiss.className = 'diagnostic-button'
  dismiss.type = 'button'
  dismiss.textContent = '关闭'
  const copy = doc.createElement('button')
  copy.className = 'diagnostic-button'
  copy.type = 'button'
  copy.textContent = '复制诊断'
  actions.append(dismiss, copy)
  dialog.append(heading, body, actions)
  const previous = doc.activeElement
  const close = () => {
    unregister()
    dialog.remove()
    if (previous && previous instanceof HTMLElement) previous.focus()
  }
  const unregister = pushBack(close)
  dismiss.onclick = close
  dialog.oncancel = event => { event.preventDefault(); close() }
  const manualCopy = () => {
    heading.textContent = '请长按或选中诊断信息复制'
    copy.remove()
    const area = doc.createElement('textarea')
    area.className = 'diagnostic-text'
    area.readOnly = true
    area.rows = 10
    area.value = text
    area.setAttribute('aria-label', '诊断信息')
    body.replaceWith(area)
    area.focus()
    area.select()
  }
  copy.onclick = () => {
    try { uni.setClipboardData({ data: text, success: close, fail: manualCopy }) }
    catch { manualCopy() }
  }
  doc.body.append(dialog)
  if (typeof dialog.showModal === 'function') dialog.showModal()
  else dialog.setAttribute('open', '')
}

// 只包装本站接口。正文仍由调用方读取一次，图片保持流式传输。
const pending = new WeakMap<Response, ReturnType<typeof begin>>()
function trackResponse(res: Response, op: ReturnType<typeof begin>) {
  if (!res.ok && res.status !== 404) offerCopy('请求失败', op.report(res.status, res.headers))
  if (res.ok) pending.set(res, op)
  return res
}

export async function apiFetch(url: string, init: RequestInit, op = begin('图片')) {
  const headers = new Headers(init.headers)
  for (const [key, value] of Object.entries(op.headers)) headers.set(key, value)
  try {
    const res = await fetch(url, { ...init, headers })
    return trackResponse(res, op)
  } catch (error) {
    offerCopy('网络异常', op.report())
    throw error
  }
}

// fetch 没有上传进度事件。仅需进度的表单走 XHR，响应沿用 readResult 的诊断与业务码处理。
export function uploadForm(url: string, body: FormData, headers: Record<string, string>,
  op: ReturnType<typeof begin>, signal: AbortSignal, progress: (fraction: number) => void) {
  return new Promise<Response>((resolve, reject) => {
    if (signal.aborted) return reject(signal.reason)
    const xhr = new XMLHttpRequest()
    const abort = () => xhr.abort()
    xhr.upload.onprogress = event => {
      if (event.lengthComputable && event.total) progress(event.loaded / event.total)
    }
    xhr.upload.onload = () => progress(1)
    xhr.open('POST', url)
    for (const [key, value] of Object.entries({ ...headers, ...op.headers })) xhr.setRequestHeader(key, value)
    xhr.onload = () => {
      const responseHeaders = new Headers()
      for (const name of ['x-request-id', 'x-error-id']) {
        const value = xhr.getResponseHeader(name)
        if (value) responseHeaders.set(name, value)
      }
      const res = new Response(xhr.responseText || null, { status: xhr.status, headers: responseHeaders })
      resolve(trackResponse(res, op))
    }
    xhr.onabort = () => reject(signal.reason)
    xhr.onerror = xhr.ontimeout = () => {
      offerCopy('网络异常', op.report())
      reject(new Error('网络异常'))
    }
    xhr.onloadend = () => signal.removeEventListener('abort', abort)
    signal.addEventListener('abort', abort)
    xhr.send(body)
  })
}

export async function readResult(res: Response) {
  const op = pending.get(res)
  pending.delete(res)
  let body
  try { body = await res.json() } catch { /* 网关可能返回 HTML */ }
  const code = body?.code
  if (op && failed(res.status, code)) offerCopy('请求失败', op.report(res.status, res.headers, code))
  if (!res.ok || !Number.isInteger(code)) return null
  return body
}
