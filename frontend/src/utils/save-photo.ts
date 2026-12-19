import { ask } from './confirm'
import { photoMime } from './motion-photo'

interface PhotoPort {
  postMessage(message: string): void
  onmessage: ((event: MessageEvent<string>) => void) | null
}

const formats: Record<string, string> = { 'image/jpeg': 'jpg', 'image/png': 'png', 'image/webp': 'webp' }
// 查看器关闭后原生写入仍可能在执行，后一次保存不能覆盖同一个消息端口的回调。
let transferring = false

// 每块得到壳端写入确认再继续，避免一次把大文件展开成几十 MB 的字符串。
async function send(port: PhotoPort, blob: Blob, ext: string, id: string) {
  if (transferring) throw new Error('上一张照片正在保存，请稍后再试')
  const owner = uni.getStorageSync('fitapp_token')
  transferring = true
  const exchange = (payload: string) => new Promise<string>((resolve, reject) => {
    const timeout = () => reject(new Error('保存超时，请重试'))
    let timer = setTimeout(timeout, 120000)
    port.onmessage = ({ data }) => {
      if (!data.startsWith(id + ':')) return
      clearTimeout(timer)
      const status = data.slice(id.length + 1)
      if (status === 'choosing') {
        // Android 8/9 选位置单独计时，不能消耗确认弹窗剩下的时间。
        timer = setTimeout(timeout, 120000)
        return
      }
      resolve(status)
    }
    try {
      port.postMessage(id + ':' + payload)
    } catch (error) {
      clearTimeout(timer)
      reject(error)
    }
  })
  try {
    const status = await exchange('start:' + ext + ':' + blob.size)
    if (status === 'cancel') return
    if (status !== 'ready') throw new Error('无法保存，请检查存储空间')
    const step = 192 * 1024
    for (let i = 0; i < blob.size; i += step) {
      const data = new Uint8Array(await blob.slice(i, i + step).arrayBuffer())
      if (!owner || owner !== uni.getStorageSync('fitapp_token')) throw new Error('账号已切换，保存已取消')
      let binary = ''
      for (let j = 0; j < data.length; j += 8192) binary += String.fromCharCode(...data.subarray(j, j + 8192))
      const reply = await exchange(i + ':' + btoa(binary))
      if (reply === 'saved' && i + data.length === blob.size) {
        uni.showToast({ title: '照片已保存', icon: 'success' })
        return
      }
      if (reply === 'cancel') return
      if (reply !== 'ready' || i + data.length === blob.size) throw new Error('保存失败，请检查存储空间')
    }
  } catch (error) {
    try {
      port.postMessage(id + ':abort')
    } catch {
      // 端口已失效时保留最初的失败原因，壳端会超时清理。
    }
    throw error
  } finally {
    transferring = false
    port.onmessage = null
  }
}

export async function savePhoto(blob: Blob, motion: boolean) {
  const host = window as Window & { FitPhoto?: PhotoPort; FitShell?: unknown }
  const ext = formats[photoMime(blob)]
  if (!ext || !blob.size) throw new Error('无法保存此格式的照片')
  const id = Array.from(crypto.getRandomValues(new Uint32Array(4)), n => n.toString(16).padStart(8, '0')).join('')
  if (host.FitPhoto) return send(host.FitPhoto, blob, motion && ext === 'jpg' ? 'mp' : ext, id)
  if (host.FitShell) throw new Error('请更新 App 和系统 WebView 后保存，或使用浏览器下载')
  const owner = uni.getStorageSync('fitapp_token')
  if (!await ask({ title: '下载照片？', content: '文件可能包含位置、实况视频和声音，退出账号后仍会保留。', confirmText: '下载' })) return
  if (!owner || owner !== uni.getStorageSync('fitapp_token')) return
  const a = document.createElement('a')
  a.href = URL.createObjectURL(blob)
  a.download = 'FitApp_' + Date.now() + (motion ? '.MP' : '') + '.' + ext
  a.click()
  setTimeout(() => URL.revokeObjectURL(a.href), 30000)
}
