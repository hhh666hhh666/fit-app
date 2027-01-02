import { keyPin, loadKey, readPass } from '../sign/keys.mjs'
import { parseJson, requireThat, sha256 } from '../sign/json.mjs'
import { checkAppMode, parsePin, signApproval } from '../sign/protocol.mjs'
import { read } from './storage.mjs'

// Run on the independent approval machine. Only the reviewed, exact bytes may be signed.
let pass
try {
  const [challengePath, keyDir, reviewedDigest, ...extra] = process.argv.slice(2)
  const raw = read(challengePath)
  requireThat(!extra.length && sha256(raw) === reviewedDigest, '与已核准的挑战不符')
  const body = parseJson(raw)
  checkAppMode(body, false)
  requireThat(body.keyId === parsePin(keyPin(keyDir, 'approval')).id, '错误的批准公钥')
  pass = readPass()
  const signed = signApproval(body, loadKey(keyDir, pass, 'approval'))
  process.stdout.write(signed + '\n')
} catch {
  console.error('放行签署失败，请复核范围、独立批准和输入')
  process.exitCode = 1
} finally {
  pass?.fill(0)
}
