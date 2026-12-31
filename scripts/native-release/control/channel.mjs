import { parseJson, stringify } from '../sign/json.mjs'
import { read } from './storage.mjs'
import { execute } from './validator.mjs'

const [op, configPath, ...args] = process.argv.slice(2)
try {
  const config = parseJson(read(configPath))
  const checks = {}
  if (['stage', 'challenge', 'submit'].includes(op)) {
    checks.verifyApk = (await import('../sign/apk.mjs')).verifyApk
  }
  if (['challenge', 'submit', 'check-delivery'].includes(op)) {
    checks.verifyAudience = (await import('../db/admission.mjs')).verifyAudience
  }
  process.stdout.write(stringify(execute(config, [op, ...args], checks)) + '\n')
} catch (error) {
  // Never include a path, nested process output, input bytes, credentials or grant IDs in a log.
  const safe = error.constructor === Error && /^[\p{Script=Han} 0-9，、]+$/u.test(error.message)
  console.error(safe ? error.message : '通道操作未确认，请先核对状态和收据')
  process.exitCode = 1
}
