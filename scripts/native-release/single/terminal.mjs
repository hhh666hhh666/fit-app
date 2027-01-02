import { createInterface } from 'node:readline/promises'
import { setTimeout as delay } from 'node:timers/promises'
import { requireThat } from '../sign/json.mjs'

export function terminal(control) {
  const input = process.stdin, output = process.stdout
  const rl = createInterface({ input, output, terminal: true, historySize: 0 })
  const stop = () => control.abort(new Error('本机操作人退出'))
  input.once('error', stop)
  output.once('error', stop)
  rl.once('error', stop)
  rl.once('SIGINT', stop)
  rl.once('close', stop)
  const print = value => output.write(value + '\n')
  return {
    print,
    async ask(message, commands, signal) {
      signal.throwIfAborted()
      for (;;) {
        const answer = await rl.question(message + '\n[' + [...commands, 'STOP'].join(' / ') + '] ', { signal })
        if (answer === 'STOP') stop()
        signal.throwIfAborted()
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
        print('仅供本机登录，30 秒后隐藏。')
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
