// 两端共用。只传入动作枚举，拒绝把 URL、错误正文或账号拼进复制内容。
export type Action = '请求' | '保存训练' | '图片' | '上传照片' | '识别' | '管理' | '补传'
type Platform = 'ANDROID' | 'H5' | 'ADMIN'
type HeadersLike = Headers | Record<string, unknown>
const validId = /^[a-f0-9]{32}$/

export function operation(action: Action, platform: Platform, build: string, enabled: boolean) {
  let id = ''
  if (enabled) {
    try {
      const bytes = crypto.getRandomValues(new Uint8Array(16))
      id = Array.from(bytes, n => n.toString(16).padStart(2, '0')).join('')
    } catch { /* 不可用时沿用旧端协议 */ }
  }
  const version = /^(dev|v?\d+\.\d+\.\d+)$/.test(build) && build.length <= 32 ? build : 'dev'
  const headers: Record<string, string> = enabled
    ? { 'X-Client-Type': platform, 'X-Client-Version': version }
    : {}
  if (id) headers['X-Operation-Id'] = id

  function report(status?: number, response?: HeadersLike, code?: number): string {
    const fields = [new Date().toISOString(), platform, version, action]
    if (id) fields.push('操作 ' + id)
    if (Number.isInteger(status) && status! >= 100 && status! <= 599) fields.push('HTTP ' + status)
    if (Number.isInteger(code) && code! >= 0 && code! <= 9999) fields.push('业务码 ' + code)
    for (const [key, label] of [['x-request-id', '请求'], ['x-error-id', '错误']]) {
      const value = response && typeof response.get === 'function'
        ? response.get(key)
        : Object.entries(response || {}).find(([name]) => name.toLowerCase() === key)?.[1]
      if (typeof value === 'string' && validId.test(value)) fields.push(label + ' ' + value)
    }
    return enabled ? fields.join('\n') : ''
  }
  return { headers, report }
}

export function failed(status: number, code?: number) {
  return status < 200 || status >= 300 || !Number.isInteger(code) || code === 500 || code === 503
}
