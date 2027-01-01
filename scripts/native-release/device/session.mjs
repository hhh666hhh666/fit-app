import assert from 'node:assert/strict'
import { pkg } from './samples.mjs'

// API 29 emulator dump only. Never use a readable version code or the absence
// of an active session as evidence that Android finished replacing the package.
export function sessionComplete(dump, session, uid) {
  const [current] = dump.split(/^Legacy install sessions:/m)
  const parts = current.split(/^(Active|Historical) install sessions:[ \t]*$/m)
  assert(parts.length === 5 && !parts[0].trim() && parts[1] === 'Active' && parts[3] === 'Historical',
    '无法核对系统安装会话列表')
  let found = false
  let complete = false
  for (const [active, section] of [[true, parts[2]], [false, parts[4]]]) {
    const entries = section.split(/^  Session (\d+):[ \t]*$/m)
    assert(!entries[0].trim(), '安装会话格式无法识别')
    for (let i = 1; i < entries.length; i += 2) {
      const id = entries[i]
      if (!active && id !== session) continue
      // The API 29 writer wraps even in the middle of a key or package name.
      // Strip only its two-space continuation indent, preserving word boundaries.
      const body = entries[i + 1].replaceAll('\n  ', '')
      const fields = new Map()
      // An empty assignment still counts. Never accept a second value for the same field.
      for (const [, key, value] of body.matchAll(/(?:^|\s)([\w.]+)=(\S*)/g)) {
        fields.set(key, fields.has(key) ? null : value)
      }
      const installer = fields.get('mInstallerPackageName')
      const target = fields.get('appPackageName')
      if (id !== session) {
        const ids = [fields.get('mInstallerUid'), fields.get('mOriginalInstallerUid')]
        assert([installer, target].every(name => name && name !== 'null' && name !== pkg) &&
          ids.every(id => /^(0|[1-9]\d*)$/.test(id) && id !== uid),
          '存在其他演练包会话或无法核实归属')
        continue
      }
      assert(!found, '目标安装会话重复')
      found = true
      assert(installer === pkg && target === pkg && fields.get('userId') === '0' &&
        fields.get('mOriginalInstallerUid') === uid && fields.get('mInstallerUid') === uid, '安装会话归属不符')
      assert(fields.get('mSealed') === 'true' && fields.get('mCommitted') === 'true', '尚未提交安装会话')
      const status = fields.get('mFinalStatus')
      if (active) {
        assert(status === '0' || status === '1', '活动安装会话结果异常')
      } else {
        assert(status === '1' && fields.get('mDestroyed') === 'true', '系统未确认本次安装成功')
        complete = true
      }
    }
  }
  assert(found, '未找到本次安装会话')
  return complete
}
