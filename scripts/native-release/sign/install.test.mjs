import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { generateKeyPairSync } from 'node:crypto'
import { copyFileSync, mkdirSync, mkdtempSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { dirname, join } from 'node:path'
import test from 'node:test'
import { pathToFileURL } from 'node:url'
import { createHttpsFixture } from '../https/fixture.mjs'

function pin(id) {
  const { publicKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' })
  return id + ':' + publicKey.export({ type: 'spki', format: 'der' }).toString('base64')
}

test('按离线安装清单在空目录初始化并复读普通账本，独立核对三版连接策略', async t => {
  const root = mkdtempSync(join(realpathSync(tmpdir()), 'fit-install-'))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  const cwd = join(root, 'install')
  const readme = readFileSync(join(import.meta.dirname, 'README.md'), 'utf8').replaceAll('\r\n', '\n')
  const files = readme.match(/离线安装清单以[^\n]+\n\n```text\n([^`]+)\n```/)[1].split('\n')
  assert.ok(files.includes('sign/Probe.java'))
  for (const file of files) {
    assert.match(file, /^(sign|build|repair|https)\/[\w-]+\.(mjs|java)$/)
    mkdirSync(dirname(join(cwd, file)), { recursive: true })
    copyFileSync(join(import.meta.dirname, '..', file), join(cwd, file))
  }

  const apiOrigin = 'https://127.0.0.1:18443'
  const trust = { applicationId: 'com.fitapp.nativeapp.updateTest', apiOrigin, trustEpoch: 1,
    signerSha256: '1'.repeat(64), manifestKeys: [pin('main'), pin('spare')],
    receiptKey: pin('receipt'), signingApprovalKey: pin('approval') }
  const config = join(root, 'config.json')
  writeFileSync(config, JSON.stringify({ trust, ledger: join(root, 'ledger') }), { mode: 0o600 })
  const cli = command => JSON.parse(execFileSync(process.execPath, ['sign/cli.mjs', command, config],
    { cwd, windowsHide: true, encoding: 'utf8' }))
  assert.deepEqual(cli('init-ledger'), { initialized: true })
  assert.deepEqual(cli('inspect'), [])

  const { verifyHttps } = await import(pathToFileURL(join(cwd, 'https/policy.mjs')))
  const target = { roundId: 'a'.repeat(32), apiOrigin }
  const { raw, httpsSha256, key } = createHttpsFixture(mkdtempSync(join(root, 'cert-')), target)
  key.fill(0)
  assert.equal(verifyHttps(raw, { ...target, httpsSha256 }).roundId, target.roundId)
})
