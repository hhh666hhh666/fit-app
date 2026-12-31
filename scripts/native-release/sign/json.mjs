import { createHash } from 'node:crypto'

export function requireThat(condition, reason) {
  if (!condition) throw new Error(reason)
}

export const sha256 = bytes => createHash('sha256').update(bytes).digest('hex')
export const seconds = () => Math.floor(Date.now() / 1000)

export function utf8(bytes) {
  if (typeof bytes === 'string') {
    requireThat(bytes.isWellFormed(), '文本编码无效')
    return bytes
  }
  // Keep a BOM, if present, so JSON.parse will reject it.
  return new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(bytes)
}

export function parseJson(bytes) {
  const raw = utf8(bytes)
  // Every colon outside strings represents one field. JSON.parse drops an earlier
  // duplicate, including escaped aliases. Compare counts across the whole tree.
  let fields = 0
  for (const token of raw.matchAll(/"(?:[^"\\]|\\.)*"|:/gs)) {
    if (token[0] === ':') fields++
  }
  const parsed = JSON.parse(raw, (name, value, context) => {
    requireThat(name.isWellFormed(), '属性名无效')
    if (value && typeof value === 'object' && !Array.isArray(value)) fields -= Object.keys(value).length
    if (typeof value === 'string') requireThat(value.isWellFormed(), '字符串无效')
    if (typeof value !== 'number') return value
    const token = context.source
    requireThat(/^(?:0|-?[1-9]\d{0,18})$/.test(token), '仅接受十进制整数')
    if (['sequence', 'highestSequence', 'previousSequence'].includes(name) || !Number.isSafeInteger(value)) {
      return BigInt(token)
    }
    return value
  })
  requireThat(fields === 0, '重复属性')
  return parsed
}

export function stringify(obj) {
  return JSON.stringify(obj, (_, v) => {
    if (typeof v === 'bigint') return JSON.rawJSON(v.toString())
    if (typeof v === 'number') requireThat(Number.isSafeInteger(v), '整数精度不足')
    return v
  })
}

export function checkFields(value, rules) {
  requireThat(value && typeof value === 'object' && !Array.isArray(value)
    && Object.keys(value).length === Object.keys(rules).length, '字段集合不匹配')
  for (const [key, check] of Object.entries(rules)) {
    requireThat(Object.hasOwn(value, key) && check(value[key]), '字段无效 ' + key)
  }
}
