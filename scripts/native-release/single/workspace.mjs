import { spawnSync } from 'node:child_process'
import { existsSync, lstatSync, mkdtempSync, realpathSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { basename, dirname, join } from 'node:path'
import { checkDirectory, newPrivateDir } from '../sign/io.mjs'
import { requireThat } from '../sign/json.mjs'

// Only this empty, freshly created directory is changed. Never adjust the user's temp directory.
function restrict(root, stat) {
  if (process.platform !== 'win32') {
    requireThat(stat.uid === BigInt(process.getuid()) && !(stat.mode & 0o077n), '临时目录权限不符')
    return
  }
  const script = [
    "$ErrorActionPreference='Stop'",
    '$sid=[Security.Principal.WindowsIdentity]::GetCurrent().User',
    '$dir=[IO.DirectoryInfo]::new([Environment]::CurrentDirectory)',
    'if ($dir.FullName -cne $env:FIT_TEMP) {exit 3}',
    '$acl=$dir.GetAccessControl()',
    'if ($acl.GetOwner([Security.Principal.SecurityIdentifier]) -ne $sid) {exit 2}',
    '$acl.SetAccessRuleProtection($true,$false)',
    "$rule=[Security.AccessControl.FileSystemAccessRule]::new($sid,'FullControl','ContainerInherit,ObjectInherit','None','Allow')",
    '$acl.SetAccessRule($rule)',
    '$dir.SetAccessControl($acl)',
    '$actual=$dir.GetAccessControl()',
    '$all=$actual.GetAccessRules($true,$true,[Security.Principal.SecurityIdentifier])',
    'if (!$actual.AreAccessRulesProtected -or $all.Count -ne 1 -or $all[0].IdentityReference -ne $sid -or',
    ' $all[0].InheritanceFlags -ne $rule.InheritanceFlags -or $all[0].FileSystemRights -ne $rule.FileSystemRights -or',
    ' $all[0].AccessControlType -ne $rule.AccessControlType) {exit 1}',
  ].join('\n')
  const exe = join(process.env.SystemRoot, 'System32/WindowsPowerShell/v1.0/powershell.exe')
  const result = spawnSync(exe, ['-NoProfile', '-NonInteractive', '-Command', script],
    { cwd: root, timeout: 15000, windowsHide: true, stdio: 'ignore', env: { SystemRoot: process.env.SystemRoot, FIT_TEMP: root } })
  requireThat(result.status === 0, '未能确认单机目录仅限当前操作人')
}

export async function withWorkspace(run) {
  const parent = realpathSync(tmpdir())
  for (let p = parent; dirname(p) !== p; p = dirname(p)) {
    requireThat(!existsSync(join(p, '.git')), '单机临时目录须在仓库外')
  }
  const root = mkdtempSync(join(parent, 'fit-s10-'))
  const stat = lstatSync(root, { bigint: true })
  try {
    checkDirectory(root)
    restrict(root, stat)
    const certs = join(root, 'tls'), pkg = join(root, 'pkg'), data = join(root, 'data')
    for (const path of [certs, pkg, data]) newPrivateDir(path)
    return await run({ certs, pkg, data })
  } finally {
    checkDirectory(root)
    const now = lstatSync(root, { bigint: true })
    requireThat(dirname(realpathSync(root)) === parent && /^fit-s10-[A-Za-z0-9]{6}$/.test(basename(root)) &&
      now.ino === stat.ino && now.dev === stat.dev, '单机临时目录已变化，停止清理')
    rmSync(root, { recursive: true, maxRetries: 5 })
  }
}
