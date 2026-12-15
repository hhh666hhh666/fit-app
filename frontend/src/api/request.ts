import { clearReports } from '@/api/clientReports'
import { begin, offerCopy } from './diagnosis'
import { failed } from '@/utils/diagnostics'
import type { Result } from '@/types'
import { API_BASE } from './base'

// 基址统一在 ./base.ts：网页同源用 `/api`，apk 内置版由 VITE_API_BASE 注入绝对地址。
const BASE_URL = API_BASE

type Method = 'GET' | 'POST' | 'PUT' | 'DELETE'

function buildUrl(url: string, params?: Record<string, unknown>): string {
  if (!params) return BASE_URL + url
  const qs = Object.entries(params)
    .filter(([, v]) => v !== undefined && v !== null && v !== '')
    .map(([k, v]) => `${encodeURIComponent(k)}=${encodeURIComponent(String(v))}`)
    .join('&')
  return BASE_URL + url + (qs ? `?${qs}` : '')
}

// 把 uni.request 套成 { data: Result<T> } 的形状，好让 unwrap 与后端信封逐字对应
function send<T>(
  method: Method,
  url: string,
  data?: unknown,
  params?: Record<string, unknown>
): Promise<{ data: Result<T> }> {
  return new Promise((resolve, reject) => {
    const token = (uni.getStorageSync('fitapp_token') as string) || ''
    const training = method === 'POST' && url === '/workouts'
    const sensitive = /^\/(account|agent|auth|profile|body|bowel|diary)(\/|$)/.test(url)
    const allowed = !['/auth/login', '/auth/register', '/agent/docs'].includes(url)
    const op = begin(training ? '保存训练' : '请求', allowed, sensitive)
    uni.request({
      url: buildUrl(url, params),
      method,
      data: data as Record<string, unknown> | undefined,
      timeout: 30000,
      header: { ...op.headers, ...(token ? { Authorization: `Bearer ${token}` } : {}) },
      success: res => {
        const status = res.statusCode
        const body = res.data as Result<T> | null
        if (failed(status, body?.code)) {
          const text = op.report(status, res.header, body?.code)
          offerCopy('请求失败', text)
          if (status < 200 || status >= 300 || !Number.isInteger(body?.code)) {
            if (!text) uni.showToast({ title: '请求失败，请稍后重试', icon: 'none' })
            reject(new Error('bad response'))
            return
          }
        }
        resolve({ data: body as Result<T> })
      },
      fail: error => {
        const timeout = /timeout|超时/i.test(error.errMsg || '')
        const title = training && timeout ? '结果未确认，请先查看训练日志' : timeout ? '请求超时' : '网络异常，请稍后重试'
        const text = op.report()
        if (text) offerCopy(title, text)
        else uni.showToast({ title, icon: 'none' })
        reject(new Error(title))
      }
    })
  })
}

const request = {
  get: <T>(url: string, params?: Record<string, unknown>) => send<T>('GET', url, undefined, params),
  post: <T>(url: string, data?: unknown, params?: Record<string, unknown>) =>
    send<T>('POST', url, data, params),
  put: <T>(url: string, data?: unknown, params?: Record<string, unknown>) =>
    send<T>('PUT', url, data, params),
  delete: <T>(url: string) => send<T>('DELETE', url)
}

/**
 * 登录态失效时的清理钩子（缓存层注册：清数据缓存 ＋ 照片缓存）。
 * 做成注册表是为了避免 request ↔ cache 互相 import 成环。
 */
const authFailHooks: (() => void)[] = []

export function onAuthFail(fn: () => void): void {
  authFailHooks.push(fn)
}

/**
 * 后端是「HTTP 200 + 业务码」封装：成功码 0，401 也在 body 里。
 * 401 时清 token、清缓存并回登录页；其余非 0 码 toast 后 reject。
 */
export async function unwrap<T>(promise: Promise<{ data: Result<T> }>): Promise<T> {
  const response = await promise
  const body = response.data
  if (body.code === 0) {
    return body.data
  }
  if (body.code === 401) {
    clearReports()
    uni.removeStorageSync('fitapp_token')
    for (const fn of authFailHooks) fn()
    uni.reLaunch({ url: '/pages/login/index' })
  }
  const message = body.message || '请求失败'
  uni.showToast({ title: message, icon: 'none' })
  return Promise.reject(new Error(message))
}

export default request
