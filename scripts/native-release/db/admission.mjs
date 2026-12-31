import { chmodSync, existsSync, readFileSync, renameSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { id, load, read } from '../control/storage.mjs'
import { scope } from '../control/approval.mjs'
import { checkFields, parseJson, requireThat, stringify } from '../sign/json.mjs'
import { checkDirectory, saveNew, syncDir } from '../sign/io.mjs'
import { connect } from './roles.mjs'

const hex = value => typeof value === 'string' && /^[0-9a-f]{32}$/.test(value)
const account = value => typeof value === 'string' && /^[1-9][0-9]{0,18}$/.test(value) &&
  BigInt(value) <= 9223372036854775807n
const marker = dir => join(dir, 'migration.ready')

function current(dir, epoch, ready = true) {
  const state = load(join(dir, 'state.json'))
  requireThat(state.schema === 1 && typeof state.paused === 'boolean' && hex(epoch) &&
    state.authEpoch === epoch && Number.isSafeInteger(state.generation), '通道或认证代次无效')
  scope(state.audience)
  if (ready) requireThat(read(marker(dir), 32).equals(Buffer.from(epoch)), '未核实迁移完成')
  return state
}

// 仅控制端的只读身份可用。没有查询用户标识、增删邀请或访问其他表的权限。
export function verifyAudience(publicDir, grants, authEpoch, env = process.env) {
  current(publicDir, authEpoch)
  scope(grants)
  requireThat(grants.length > 0, '名单为空')
  const values = grants.map(g => "X'" + g + "'").join(',')
  const count = connect('audience', {}, env)(`
    SELECT COUNT(*) FROM native_update_grant
    WHERE auth_epoch=X'${authEpoch}' AND grant_id IN (${values})
  `)
  requireThat(count === String(grants.length), '名单存在失效邀请')
}

export function admit(command, dir, input, output, env = process.env) {
  const { authEpoch: epoch, userId, grantId } = input
  if (command === 'check') {
    checkFields(input, { authEpoch: hex, grants: Array.isArray })
    return verifyAudience(dir, input.grants, epoch, env)
  }
  const state = current(dir, epoch, command !== 'restore-clean')
  requireThat(state.pending === null, '须先完成或作废未决批准')
  if (command === 'restore-clean') {
    checkFields(input, { authEpoch: hex, previousEpoch: hex })
    requireThat(state.paused && !state.audience.length && epoch !== input.previousEpoch &&
      (!existsSync(marker(dir)) || read(marker(dir), 32).equals(Buffer.from(input.previousEpoch))),
    '恢复清理须暂停、换代并清空范围')
    const sql = connect('recovery', {}, env)
    // 锁定全表主键范围，不允许在同一代次上删除已重新建立的邀请。
    const result = sql(`
      SET TRANSACTION ISOLATION LEVEL SERIALIZABLE;
      START TRANSACTION;
      SELECT COUNT(*), COUNT(CASE WHEN auth_epoch=X'${epoch}' THEN 1 END)
        INTO @before, @fresh FROM native_update_grant FOR UPDATE;
      DELETE FROM native_update_grant WHERE @fresh=0;
      SELECT @before, @fresh, ROW_COUNT(), COUNT(*) FROM native_update_grant;
      COMMIT;
    `).split('\t')
    requireThat(result[0] === result[2] && result[1] === '0' && result[3] === '0' &&
      sql('SELECT COUNT(*) FROM native_update_grant') === '0', '恢复清理未确认，保持暂停')
    return { before: Number(result[0]), after: 0 }
  }
  const sql = connect('admission', {}, env)
  if (command === 'invite') {
    checkFields(input, { authEpoch: hex, userId: account })
    checkDirectory(dirname(output))
    requireThat(!existsSync(output), '禁止覆盖交接文件')
    const grant = id()
    // 只允许新增。旧映射或同账号并发申请由主键拒绝，撤旧前不能重邀。
    const count = sql(`
      INSERT INTO native_update_grant(user_id, grant_id, auth_epoch)
      SELECT id, X'${grant}', X'${epoch}' FROM \`user\` WHERE id=${userId};
      SELECT ROW_COUNT();
    `)
    requireThat(count === '1' && current(dir, epoch).generation === state.generation,
      '邀请未确认，核对现有映射后再试')
    saveNew(output, stringify([grant]))
  } else if (command === 'revoke') {
    checkFields(input, { authEpoch: hex, grantId: hex })
    requireThat(!state.audience.includes(grantId), '须先在控制端移除邀请')
    sql(`DELETE FROM native_update_grant WHERE grant_id=X'${grantId}' AND auth_epoch=X'${epoch}'`)
    requireThat(!current(dir, epoch).audience.includes(grantId), '撤权冲突，请核查')
  } else throw Error('未知命令')
}

// 在独立控制端核实权限、专用迁移、备份回执和空映射后调用，状态必须仍为暂停。
export function markReady(dir, epoch, sql) {
  const state = current(dir, epoch, false)
  requireThat(state.paused && !state.audience.length && state.pending === null &&
    sql('SELECT COUNT(*) FROM native_update_grant') === '0', '首次开放前须暂停并核实零行')
  const temp = join(dir, '.ready-' + id())
  saveNew(temp, epoch)
  if (process.platform !== 'win32') chmodSync(temp, 0o640)
  renameSync(temp, marker(dir))
  syncDir(dir)
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    const [command, dir, approved, output] = process.argv.slice(2)
    requireThat(command === 'check' || approved === '--approved', '缺少独立批准')
    const result = admit(command, dir, parseJson(readFileSync(0)), output)
    if (result) console.log(stringify(result))
  } catch {
    console.error('准入操作未确认，保持拒绝并核查授权与映射')
    process.exitCode = 1
  }
}
