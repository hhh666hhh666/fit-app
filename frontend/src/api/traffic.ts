import type { Router } from 'vue-router'
import { API_BASE } from './base'

function visitorId() {
  const key = 'fitapp_visitor'
  const stored = localStorage.getItem(key)
  if (stored && /^[0-9a-f]{32}$/.test(stored)) return stored
  const id = Array.from(crypto.getRandomValues(new Uint8Array(16)),
    n => n.toString(16).padStart(2, '0')).join('')
  localStorage.setItem(key, id)
  return id
}

function sourceHost() {
  if (!document.referrer) return ''
  try {
    const referrer = new URL(document.referrer)
    if (referrer.origin !== location.origin && /^[a-zA-Z0-9.-]{1,80}$/.test(referrer.hostname)) {
      return referrer.hostname
    }
  } catch { /* 来源格式异常时仍记录本次浏览 */ }
  return ''
}

// 只看完成的路由切换。前台心跳更新在线时间，不增加 PV，不触发业务重试或登录跳转。
export function trackViews(router: Router) {
  let last = ''
  function send(pulse: boolean) {
    try {
      if (document.hidden) return
      const route = router.currentRoute.value
      if (last !== route.fullPath) pulse = false
      else if (!pulse) return
      const page = route.path.slice(1) || 'pages/home/index'
      const token = uni.getStorageSync('fitapp_token')
      const body = JSON.stringify({
        visitor: visitorId(), page, source: sourceHost(), zone: Intl.DateTimeFormat().resolvedOptions().timeZone || '', pulse
      })
      last = route.fullPath
      void fetch(API_BASE + (token ? '/traffic/view' : '/traffic/public'), {
        method: 'POST', credentials: 'omit', referrerPolicy: 'no-referrer',
        headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: 'Bearer ' + token } : {}) },
        body
      }).catch(() => {})
    } catch { /* 存储、路由或网络不可用时不影响主流程 */ }
  }
  router.afterEach((_to, _from, failure) => { if (!failure) send(false) })
  void router.isReady().then(() => send(false)).catch(() => {})
  document.addEventListener('visibilitychange', () => send(true))
  window.setInterval(() => send(true), 120000)
}
