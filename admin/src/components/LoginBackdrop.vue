<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { createLandscape } from './loginLandscape'

const surface = ref<HTMLCanvasElement>()
let dispose: (() => void) | undefined

function mountBackdrop(canvas: HTMLCanvasElement) {
  const page = canvas.parentElement
  const context = canvas.getContext('2d')
  if (!context || !page) return

  const style = getComputedStyle(canvas)
  const response = Number(style.getPropertyValue('--response-ms'))
  const settle = Number(style.getPropertyValue('--settle-ms'))
  const motion = matchMedia('(prefers-reduced-motion: reduce)')
  const scene = createLandscape(context, style)
  const events = new AbortController()
  const options = { passive: true, signal: events.signal }
  let frame = 0, previous = 0, moved = -Infinity
  let x = 0, y = 0, targetX = 0, targetY = 0, strength = 0

  // 草地平时以约 30 帧轻摆，交互时跟随屏幕刷新率。
  function animate(now: number) {
    frame = requestAnimationFrame(animate)
    const elapsed = Math.max(1, now - previous)
    if (!strength && now - moved >= settle && elapsed < 32) return
    previous = now
    const follow = 1 - Math.exp(-elapsed * 2 / response)
    x += (targetX - x) * follow
    y += (targetY - y) * follow
    if (now - moved < settle) strength += (1 - strength) * follow
    else strength *= Math.exp(-elapsed / settle)
    if (strength < 0.005) strength = 0
    scene.draw(x, y, strength, now / 1000)
  }

  function move(event: PointerEvent) {
    if (motion.matches || document.hidden || !event.isPrimary) return
    targetX = event.pageX
    targetY = event.pageY
    moved = performance.now()
    if (!strength) {
      x = targetX
      y = targetY
    }
    if (!frame) frame = requestAnimationFrame(animate)
  }

  function leave(event: PointerEvent) {
    // 触屏轻触后会立即收到 pointerleave，仍让这一次反馈播完。
    if (event.pointerType !== 'touch') moved = -Infinity
  }

  function rest() {
    cancelAnimationFrame(frame)
    frame = 0
    moved = -Infinity
    strength = 0
    scene.draw()
  }

  function resume() {
    if (motion.matches || document.hidden) return rest()
    if (!frame) frame = requestAnimationFrame(animate)
  }

  const observer = new ResizeObserver(([entry]) => {
    const { width, height } = entry.contentRect
    if (width && height) scene.resize(width, height)
  })
  observer.observe(canvas)
  resume()
  page.addEventListener('pointermove', move, options)
  page.addEventListener('pointerdown', move, options)
  page.addEventListener('pointerleave', leave, options)
  window.addEventListener('blur', rest, options)
  window.addEventListener('focus', resume, options)
  motion.addEventListener('change', resume, options)
  document.addEventListener('visibilitychange', resume, options)
  return () => {
    events.abort()
    cancelAnimationFrame(frame)
    observer.disconnect()
  }
}

onMounted(() => { if (surface.value) dispose = mountBackdrop(surface.value) })
onBeforeUnmount(() => dispose?.())
</script>

<template>
  <canvas ref="surface" class="landscape" aria-hidden="true" />
</template>

<style lang="scss" scoped>
@use '@/app' as *;

.landscape {
  @include admin-login-landscape;
  position: absolute;
  z-index: -1;
  inset: 0;
  width: 100%;
  height: 100%;
  pointer-events: none;
}
</style>
