// 直接匹配 Android 发送的请求目标，不解码、不改写路径。合成账号只有一场训练、零篇日记。
const reads = new Set([
  '/api/account', '/api/settings', '/api/schedule', '/api/plans', '/api/body',
  '/api/exercises', '/api/exercises/count', '/api/stats?period=week',
  '/api/workouts/month-summary', '/api/workouts/totals',
  '/api/workouts?limit=20&offset=0', '/api/workouts?limit=1&offset=0',
  '/api/workouts?offset=0&limit=21',
])
const dated = [
  /^\/api\/diet\?date=\d{4}-(?:0[1-9]|1[0-2])-(?:0[1-9]|[12]\d|3[01])$/,
  /^\/api\/workouts\/month-summary\?month=\d{4}-(?:0[1-9]|1[0-2])$/,
  /^\/api\/workouts\?limit=50&offset=0&month=\d{4}-(?:0[1-9]|1[0-2])$/,
  /^\/api\/diary\?month=\d{4}-(?:0[1-9]|1[0-2])&keyword=&limit=21&offset=0$/,
]

export function route(stage, method, url) {
  if (method === 'POST' && stage === 'A') {
    if (url === '/api/auth/login') return 'login'
    if (url === '/api/workouts') return 'workout'
  }
  if (method !== 'GET') return
  if (stage === 'C' && url === '/api/native-updates/stable/22/apk') return 'apk'
  if ((stage === 'A' || stage === 'C') && url === '/api/native-updates/stable') return 'manifest'
  if (/^\/api\/workouts\/[1-9]\d{0,18}$/.test(url)) return 'detail'
  if (reads.has(url) || dated.some(pattern => pattern.test(url)) ||
    /^\/api\/workouts\/last-record\?exerciseId=[1-9]\d{0,18}$/.test(url)) return 'read'
}

const json = /^application\/json(?:\s*;\s*charset=utf-8)?$/i

export function acceptedHeaders(req, kind) {
  const headers = req.headersDistinct
  if (headers.host?.length !== 1 || headers.host[0] !== '127.0.0.1:19443' ||
    headers['transfer-encoding'] || headers['content-encoding'] || headers.expect || headers.range ||
    headers.upgrade || headers.trailer || headers.authorization?.length > 1) return false

  const size = req.headers['content-length']
  if (req.method === 'GET') return size == null || size === '0'
  return headers['content-type']?.length === 1 && json.test(req.headers['content-type']) &&
    /^[1-9]\d{0,4}$/.test(size) && Number(size) <= (kind === 'login' ? 1024 : 64 * 1024)
}
