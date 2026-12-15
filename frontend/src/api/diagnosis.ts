import { remember } from './clientReports'
import { pushBack } from '@/utils/backStack'
import { operation, failed, type Action } from '@/utils/diagnostics'

export function begin(action: Action, allowed = true, sensitive = false) {
  if (allowed) remember(sensitive ? '管理' : action)
  return operation(action, location.hostname === 'appassets.androidplatform.net' ? 'ANDROID' : 'H5',
    typeof __APP_VERSION__ === 'string' ? __APP_VERSION__ : 'dev',
    allowed && import.meta.env.VITE_DIAGNOSTICS_ENABLED === 'true')
}

// APK 不依赖 WebChromeClient 的 JS 对话框。只读文本域保留换行，长按也能选取。
function manualCopy(text: string) {
  const doc = window.document
  if (doc.querySelector('.diagnostic-copy')) return
  const dialog = doc.createElement('dialog')
  dialog.className = 'diagnostic-copy'
  dialog.setAttribute('aria-label', '手动复制诊断信息')
  const label = doc.createElement('label')
  label.textContent = '请长按或选中下方诊断信息复制'
  const area = doc.createElement('textarea')
  area.readOnly = true
  area.rows = 10
  area.value = text
  label.append(area)
  const button = doc.createElement('button')
  button.type = 'button'
  button.textContent = '关闭'
  dialog.append(label, button)
  const previous = doc.activeElement
  const close = () => {
    unregister()
    dialog.remove()
    if (previous && previous instanceof HTMLElement) previous.focus()
  }
  const unregister = pushBack(close)
  button.onclick = close
  dialog.oncancel = event => { event.preventDefault(); close() }
  doc.body.append(dialog)
  if (typeof dialog.showModal === 'function') dialog.showModal()
  else dialog.setAttribute('open', '')
  area.focus()
  area.select()
}

let visible = false
export function offerCopy(title: string, text: string) {
  if (!text || visible) return
  visible = true
  const fallback = () => manualCopy(text)
  try {
    uni.showModal({
      title, content: text, confirmText: '复制诊断', cancelText: '关闭',
      success: result => {
        if (!result.confirm) return
        try { uni.setClipboardData({ data: text, fail: fallback }) } catch { fallback() }
      },
      complete: () => { visible = false }
    })
  } catch {
    visible = false
    fallback()
  }
}

// 只包装本站接口。正文仍由调用方读取一次，图片保持流式传输。
const pending = new WeakMap<Response, ReturnType<typeof begin>>()
export async function apiFetch(url: string, init: RequestInit, op = begin('图片')) {
  const headers = new Headers(init.headers)
  for (const [key, value] of Object.entries(op.headers)) headers.set(key, value)
  try {
    const res = await fetch(url, { ...init, headers })
    if (!res.ok && res.status !== 404) offerCopy('请求失败', op.report(res.status, res.headers))
    if (res.ok) pending.set(res, op)
    return res
  } catch (error) {
    offerCopy('网络异常', op.report())
    throw error
  }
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
