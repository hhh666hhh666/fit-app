import { onBeforeUnmount, ref, shallowRef, watch, type Ref } from 'vue'
import { inspectMotion } from './motion-photo'

export interface MotionDetails {
  audio: boolean
  codec: string
  duration?: number
  dimensions?: string
}

// 只持有本页原件和一个原生 video，避开 uni-video 的全屏控件与触摸层。
export function useMotion(current: Ref<string | null>, report: (info?: MotionDetails) => void) {
  const original = shallowRef<Blob>()
  const details = shallowRef<MotionDetails>()
  const stage = ref<{ $el: HTMLElement }>()
  const muted = ref(true)
  const playing = ref(false)
  const unavailable = ref(false)
  let video: HTMLVideoElement | undefined
  let timer: ReturnType<typeof setTimeout> | undefined
  let held = false
  let attempt = 0

  function stop() {
    clearTimeout(timer)
    held = false
    playing.value = false
    attempt++
    video?.pause()
  }

  function failed() {
    stop()
    unavailable.value = true
  }

  watch(current, async (url, _, cleanup) => {
    original.value = undefined
    details.value = undefined
    report()
    unavailable.value = false
    muted.value = true
    if (!url) return
    let active = true
    let src: string | undefined
    cleanup(() => {
      active = false
      stop()
      if (video) {
        video.onended = video.onerror = video.onloadedmetadata = video.onplaying = null
        video.removeAttribute('src')
        video.load()
        video.remove()
        video = undefined
      }
      if (src) URL.revokeObjectURL(src)
    })
    try {
      const blob = await (await fetch(url)).blob()
      if (!active) return
      const motion = await inspectMotion(blob).catch(() => null)
      if (!active) return
      original.value = blob
      if (!motion || motion === 'unknown') return
      const info = { audio: motion.audio, codec: motion.codec }
      details.value = info
      report(info)
      const el = document.createElement('video')
      el.className = 'pv-video'
      video = el
      el.muted = true
      el.playsInline = true
      el.preload = 'metadata'
      el.disablePictureInPicture = true
      el.onloadedmetadata = () => {
        if (!active) return
        const { duration, videoWidth, videoHeight } = el
        details.value = {
          ...info,
          duration: Number.isFinite(duration) && duration > 0 ? duration : undefined,
          dimensions: videoWidth > 0 && videoHeight > 0 ? videoWidth + ' × ' + videoHeight : undefined
        }
        report(details.value)
      }
      el.onplaying = () => { if (!el.paused) playing.value = true }
      el.onended = stop
      el.onerror = failed
      stage.value?.$el.appendChild(el)
      src = URL.createObjectURL(motion.video)
      el.src = src
    } catch {
      if (active && !original.value) uni.showToast({ title: '照片已失效，请重新打开', icon: 'none' })
    }
  }, { immediate: true })

  function play(hold = false) {
    if (!video || unavailable.value) return
    stop()
    held = hold
    const id = attempt
    video.currentTime = 0
    video.muted = muted.value
    void video.play().catch(() => {
      if (id !== attempt) return
      stop()
      uni.showToast({ title: '播放失败，请点击实况重试', icon: 'none' })
    })
  }

  function press() {
    if (video && !playing.value) {
      clearTimeout(timer)
      timer = setTimeout(() => play(true), 350)
    }
  }
  function release() {
    clearTimeout(timer)
    if (held) stop()
  }
  function sound() {
    muted.value = !muted.value
    if (video) video.muted = muted.value
  }
  function visibility() {
    if (document.hidden) stop()
  }
  document.addEventListener('visibilitychange', visibility)
  window.addEventListener('blur', stop)
  onBeforeUnmount(() => {
    stop()
    document.removeEventListener('visibilitychange', visibility)
    window.removeEventListener('blur', stop)
  })
  return { original, details, stage, muted, playing, unavailable, play, stop, press, release, sound }
}
