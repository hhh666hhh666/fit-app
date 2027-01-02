import { createInterface } from 'node:readline/promises'
import { setTimeout as delay } from 'node:timers/promises'
import { requireThat } from '../sign/json.mjs'
import { grantDeadline } from './guard.mjs'

export function terminal(control, input = process.stdin, output = process.stdout) {
  const rl = createInterface({ input, output, terminal: true, historySize: 0 })
  const stop = () => control.abort(new Error('本机操作人退出'))
  input.once('error', stop)
  output.once('error', stop)
  rl.once('error', stop)
  rl.once('SIGINT', stop)
  rl.once('close', stop)
  // readline sends complete lines here while no question is pending, including during LOGIN.
  rl.on('line', line => { if (line === 'STOP') stop() })
  async function read(message, signal) {
    signal.throwIfAborted()
    const answer = await rl.question(message, { signal })
    if (answer === 'STOP') stop()
    signal.throwIfAborted()
    return answer
  }
  const print = value => output.write(value + '\n')
  return {
    print,
    async deadline() {
      const until = grantDeadline(await read(
        '请输入已批准的本轮截止时间 YYYY-MM-DDTHH:mm:ss+08:00 或 YYYY-MM-DDTHH:mm:ssZ，退出输入 STOP\n',
        control.signal))
      print('本轮授权截止 UTC ' + new Date(until).toISOString())
      return until
    },
    async ask(message, commands, signal) {
      for (;;) {
        const answer = await read(message + '\n[' + [...commands, 'STOP'].join(' / ') + '] ', signal)
        if (commands.includes(answer)) return answer
        print('请输入列出的完整指令。')
      }
    },
    async show(credentials, signal) {
      signal.throwIfAborted()
      requireThat(output.isTTY && output.rows >= 6 && output.columns >= 50, '需要独立的本地终端')
      // Keep credentials out of normal scrollback. A trusted terminal with no transcript is required.
      output.write('\x1b[?1049h\x1b[2J\x1b[H')
      try {
        print('仅供本机登录，30 秒后隐藏。输入 STOP 回车退出。')
        print(credentials.username)
        print(credentials.password)
        await delay(30000, undefined, { signal })
      } finally {
        output.write('\x1b[2J\x1b[H\x1b[?1049l')
      }
    },
    close() {
      input.off('error', stop)
      output.off('error', stop)
      rl.off('close', stop)
      rl.close()
    },
  }
}
