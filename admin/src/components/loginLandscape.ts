import { createMeadow } from './loginMeadow'

// 归一化山脊只生成一次。各层在画布内平移，左右预留足够的裁切范围。
function ridge(layer: number) {
  const path = new Path2D()
  path.moveTo(-0.1, 1.2)
  for (let i = -100; i <= 1100; i++) {
    const u = i / 1000
    const t = u - 0.28
    let height = 0.045 * Math.cos((13 - layer * 3) * t - layer * 0.3) + 0.015 * Math.cos(27 * t + layer * 2)
    for (let j = 0; j < 6; j++) {
      height += (0.012 - layer * 0.004) * Math.sin((u + layer) * 59 * 2.15 ** j) / 1.9 ** j
    }
    path.lineTo(u, height - 0.06 + layer * 0.058)
  }
  path.lineTo(1.1, 1.2)
  path.closePath()
  return path
}

export function createLandscape(ctx: CanvasRenderingContext2D, style: CSSStyleDeclaration) {
  const color = (name: string) => style.getPropertyValue('--' + name).trim()
  const light = color('daylight')
  const fade = color('fade')
  const sun = color('sun')
  const glow = color('glow')
  const pollen = color('pollen')
  const mist = color('mist')
  const ridges = ['distant', 'middle', 'near'].map((name, i) => ({ path: ridge(i), ink: color(name) }))
  const meadow = createMeadow(ctx, color)
  // 固定每个光点的初始位置和景深，避免重绘时随机闪烁。
  const sparks = Array.from({ length: 220 }, (_, i) => ({
    u: ((i + 1) * 0.754877666) % 1, v: ((i + 1) * 0.569840291) % 1, depth: ((i + 1) * 0.414213562) % 1
  }))
  const swarm = sparks.slice(0, 18).map(s => ({ ...s, x: 0, y: 0, active: false }))
  let last = 0
  let width = 0, height = 0, horizon = 0, range = 0

  function resize(w: number, h: number) {
    width = w
    height = h
    horizon = height * parseFloat(style.getPropertyValue('--horizon')) / 100
    range = Math.min(width * 0.32, height * 0.35) * 0.5
    // 限制高分屏的像素总量，避免在宽屏上反复绘制超大画布。
    const ratio = Math.min(devicePixelRatio, 2, Math.sqrt(4_000_000 / (w * h)))
    ctx.canvas.width = Math.round(w * ratio)
    ctx.canvas.height = Math.round(h * ratio)
    ctx.setTransform(ctx.canvas.width / w, 0, 0, ctx.canvas.height / h, 0, 0)
    meadow.resize(w, h, horizon)
    draw()
  }

  function halo(x: number, y: number, radius: number, ink: string, opacity: number) {
    const paint = ctx.createRadialGradient(x, y, 0, x, y, radius)
    paint.addColorStop(0, ink)
    paint.addColorStop(1, fade)
    ctx.globalAlpha = opacity
    ctx.fillStyle = paint
    ctx.fillRect(x - radius, y - radius, radius * 2, radius * 2)
  }

  function draw(px = 0, py = 0, power = 0, time = 0) {
    if (!width || !height) return
    ctx.clearRect(0, 0, width, height)
    const dx = (px - width / 2) * power
    const dy = (py - height / 2) * power
    const radius = Math.min(height * 0.079, width * 0.085)
    const sx = width * 0.27 + dx * 0.055
    const sy = horizon - radius * 0.9 + dy * 0.035
    halo(sx, sy, radius * 4, sun, 0.52)
    halo(sx, sy, radius * 1.6, glow, 0.65)
    ctx.globalAlpha = 1
    const disk = ctx.createLinearGradient(sx, sy - radius, sx, sy + radius)
    disk.addColorStop(0, light)
    disk.addColorStop(1, sun)
    ctx.fillStyle = disk
    ctx.beginPath()
    ctx.arc(sx, sy, radius, 0, Math.PI * 2)
    ctx.fill()

    ridges.forEach(({ path, ink }, i) => {
      ctx.save()
      ctx.translate(-dx * (i + 1) * 0.023, horizon - dy * (i + 1) * 0.026)
      ctx.scale(width, Math.min(height, width * 0.95))
      const paint = ctx.createLinearGradient(0, -0.13 + i * 0.058, 0, 0.085 + i * 0.058)
      paint.addColorStop(0, ink)
      paint.addColorStop(1, mist)
      ctx.fillStyle = paint
      ctx.fill(path)
      ctx.restore()
    })
    halo(sx, horizon, radius * 4.5, glow, 0.4)
    halo(sx, horizon * 1.38, radius * 5, sun, 0.46)

    ctx.globalAlpha = 1
    meadow.draw(time, px, py, power, range)
    if (power) halo(px, py, range, glow, power * 0.29)
    fireflies(px, py, power, time)
    ctx.globalAlpha = 1
  }

  function firefly(x: number, y: number, size: number, alpha: number) {
    if (size > 1) halo(x, y, size * 4.5, pollen, alpha * 0.68)
    ctx.globalAlpha = alpha
    ctx.fillStyle = sun
    ctx.beginPath()
    ctx.arc(x, y, size, 0, Math.PI * 2)
    ctx.fill()
  }

  // 萤火随指针聚拢，错开跟随速度形成短尾迹。指针停止后向外飘散。
  function fireflies(px: number, py: number, power: number, time: number) {
    const elapsed = Math.max(0, Math.min(0.08, time - last))
    last = time
    const count = Math.min(sparks.length, Math.round(width * height / 14500))
    for (let i = 0; i < count; i++) {
      const { u, v, depth } = sparks[i]
      const x = u * width + 12 * Math.sin(time * 0.56 + depth * 22)
      const y = horizon + v * (height - horizon) + 7 * Math.cos(time * 0.75 + u * 43)
      const pull = power * Math.max(0, 1 - Math.hypot(px - x, py - y) / range)
      firefly(x + (px - x) * pull, y + (py - y) * pull, 0.45 + depth ** 4 * 1.15 + pull,
        Math.min(1, 0.21 + depth * 0.49 + pull))
    }
    for (const point of swarm) {
      if (!power) {
        point.active = false
        continue
      }
      const { u, v, depth } = point
      const angle = u * Math.PI * 2 + time * (1.2 + depth * 2)
      const radius = range * (0.1 + v * 0.65) * (1.35 - power * 0.65)
      const follow = point.active ? 1 - Math.exp(-elapsed * (5 + 16 * depth)) : 1
      point.active = true
      point.x += (px + radius * Math.cos(angle) - point.x) * follow
      point.y += (py + radius * Math.sin(angle) * 0.82 - (1 - power) * range * 0.4 - point.y) * follow
      firefly(point.x, point.y, 1 + depth * 1.9, power * (0.8 + 0.2 * Math.cos(angle * 3)))
    }
  }

  return { resize, draw }
}
