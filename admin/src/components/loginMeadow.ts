import { createFlowers, type Flower } from './loginFlowers'

type Plant = {
  x: number, y: number, h: number, lean: number, phase: number, ink: string,
  opacity: number, kind: 'blade' | 'ear' | Flower, radius: number, bend: number, speed: number
}

// 只在尺寸变化时重画远坡，近处的花草按各自的风向和受力逐帧绘制。
export function createMeadow(ctx: CanvasRenderingContext2D, color: (name: string) => string) {
  const field = document.createElement('canvas')
  const hill = color('hill'), haze = color('haze'), sun = color('sun')
  const grass = color('grass'), leaf = color('leaf'), stem = color('stem'), awn = color('awn')
  const stalk = color('stalk')
  const flowers = createFlowers(color)
  const plants: Plant[] = []
  let width = 0, height = 0, unit = 0, last = 0, horizon = 0
  let state = 0
  const rand = () => (state = state * 16807 % 2147483647) / 2147483647

  // 芒穗由细长分枝组成。共用轮廓，绘制时随茎的末端切线旋转。
  const plume = new Path2D()
  plume.moveTo(-0.012, 0)
  plume.lineTo(0, -1.12)
  plume.lineTo(0.012, 0)
  for (let i = 0; i < 32; i++) {
    const y = i / 32, side = i % 2 ? 1 : -1
    const x = side * (0.009 + Math.sin(y * Math.PI) * (0.035 + 0.022 * Math.cos(i * 7)))
    plume.moveTo(0, -y)
    plume.quadraticCurveTo(x, -y - 0.08, x * 1.5, -y - 0.17 - 0.065 * Math.sin(i * 4))
    plume.lineTo(0, -y - 0.052)
  }

  function resize(w: number, h: number, skyline: number) {
    width = w
    height = h
    horizon = skyline
    unit = Math.min(h, w * 1.25)
    const depth = h - skyline
    state = 1327
    plants.length = 0
    field.width = ctx.canvas.width
    field.height = Math.ceil(ctx.canvas.height * depth / h)
    const brush = field.getContext('2d')
    if (!brush) return
    brush.scale(field.width / w, field.height / depth)
    const slopes = [
      (u: number) => 0.32 - 0.15 * u + 0.064 * Math.sin(5.6 * u - 0.65),
      (u: number) => 0.27 + 0.25 * u - 0.041 * Math.cos(9 * u),
      (u: number) => 0.54 - 0.16 * u + 0.067 * Math.sin(5.2 * u + 0.26),
      (u: number) => 0.48 + 0.31 * u + 0.072 * Math.sin(7 * u - 0.58)
    ]
    const shades = [[hill, haze], [leaf, haze], [grass, leaf], [grass, stem]]
    slopes.forEach((slope, i) => {
      const ridge = (u: number) => depth * (slope(u) + 0.007 * Math.sin(u * 34 + i)
        + 0.004 * Math.sin(u * 57 + i * 3) + 0.0016 * Math.cos(u * 144 + i))
      const paint = brush.createLinearGradient(0, 0, 0, depth)
      paint.addColorStop(0, shades[i][0])
      paint.addColorStop([0.32, 0.48, 0.55, 0.68][i], shades[i][0])
      paint.addColorStop([0.55, 0.67, 0.95, 1][i], shades[i][1])
      brush.beginPath()
      brush.moveTo(0, depth)
      for (let x = 0; x <= w; x++) brush.lineTo(x, ridge(x / w) - rand() * unit * 0.002)
      brush.lineTo(w, depth)
      brush.save()
      brush.clip()
      brush.globalAlpha = [0.33, 0.45, 1, 1][i]
      brush.fillStyle = paint
      brush.fillRect(0, 0, w, depth)
      // 在坡面上铺一层沿地势弯曲的明暗细纹，远处更淡、更细。
      const light = brush.createLinearGradient(0, 0, w, 0)
      light.addColorStop(0, leaf)
      light.addColorStop(0.28, haze)
      light.addColorStop(0.53, grass)
      light.addColorStop(1, hill)
      brush.globalAlpha = i < 2 ? 0.26 : 0.38
      brush.fillStyle = light
      brush.fillRect(0, 0, w, depth)
      if (i >= 2) {
        for (let j = 0; j < 36; j++) {
          brush.globalAlpha = 0.033
          brush.fillStyle = j < 15 ? awn : stem
          brush.beginPath()
          for (let x = 0; x <= w + 3; x += 3) {
            const u = x / w
            const band = j * 0.009 + 0.025 * Math.sin(13 * u + j * 0.09)
            brush.lineTo(x, ridge(u) + depth * band)
          }
          brush.lineTo(w, j < 15 ? 0 : depth)
          brush.lineTo(0, j < 15 ? 0 : depth)
          brush.fill()
        }
      }
      brush.restore()

      const count = Math.min(22000, Math.round(w / unit * (i < 2 ? 1250 : 10000)))
      for (let j = 0; j < count; j++) {
        const u = rand(), x = u * w, v = rand() ** 1.5
        const y = ridge(u) + v * depth * (i < 2 ? 0.18 : 0.52)
        const size = unit * (i < 2 ? 0.002 : 0.006 + v * 0.04) * (0.2 + rand())
        const dx = (0.25 + 0.55 * rand() + 0.32 * Math.sin(u * 42 + v * 12)) * size
        brush.globalAlpha = (0.04 + 0.24 * rand()) * (i < 2 ? 0.5 : 1)
        brush.fillStyle = rand() < 0.6 - v * 0.35 ? haze : stem
        brush.beginPath()
        brush.moveTo(x, y)
        brush.quadraticCurveTo(x + dx * 0.25, y - size * 0.58, x + dx, y - size)
        brush.quadraticCurveTo(x + dx * 0.25 + 0.65 + size * 0.08, y - size * 0.45, x, y)
        brush.fill()
      }
    })

    const glow = brush.createRadialGradient(w * 0.27, depth * 0.28, 0, w * 0.27, depth * 0.28, unit * 0.49)
    glow.addColorStop(0, sun)
    glow.addColorStop(0.4, awn)
    glow.addColorStop(1, color('fade'))
    brush.globalCompositeOperation = 'source-atop'
    brush.globalAlpha = 0.5
    brush.fillStyle = glow
    brush.fillRect(0, 0, w, depth)

    const count = Math.min(1550, Math.floor(765 * w / unit))
    for (let j = 0; j < count; j++) {
      const u = rand() * 1.15 - 0.12, v = rand()
      const start = Math.min(slopes[2](u), slopes[3](u)) + 0.1
      const y = skyline + depth * (start + v * (1.19 - start))
      const cluster = 0.78 + 0.19 * Math.sin(21 * u + v * 2) + 0.18 * Math.sin(53 * u - v * 5)
      const ear = rand() < 0.105
      const size = (0.028 + v * v * 0.25) * cluster * unit * (0.45 + rand() * 0.8) * (ear ? 1.4 : 1)
      const lit = rand() < (0.72 - v * 0.49 + 0.18 * Math.cos((u - 0.28) * 10))
      const ink = lit ? (ear || rand() < 0.5 ? awn : grass) : (rand() < 0.5 ? leaf : stem)
      plants.push({ x: u * w, y, h: size, lean: (rand() - 0.35) * 0.98, phase: rand() * 6.28,
        ink, opacity: 0.22 + rand() * 0.56, kind: ear ? 'ear' : 'blade', radius: 0, bend: 0, speed: 0 })
    }
    // 同一种花聚在一起，坡上的小花更淡，近处留出风吹动花枝的空间。
    state = 2311
    const scale = Math.min(unit, w * 0.72)
    function plant(kind: Flower, u: number, y: number, size: number, radius: number, opacity: number) {
      plants.push({ x: u * w, y, h: size, lean: (rand() - 0.5) * 0.32 - 0.24, phase: rand() * Math.PI * 2,
        kind, ink: stalk, radius, opacity, bend: 0, speed: 0 })
    }

    function cluster(kind: Flower, center: number, spread: number, near: number, count: number) {
      for (let i = 0; i < count; i++) {
        const u = center + (rand() + rand() - 1) * spread
        const v = near * (0.63 + 0.53 * rand())
        const base = Math.min(slopes[2](u), slopes[3](u))
        const y = skyline + depth * (base + (1.07 - base) * v)
        const size = scale * (0.004 + 0.11 * v * v) * (0.42 + 0.81 * rand())
        const radius = scale * (0.002 + v * v * 0.018) * (0.65 + 0.56 * rand())
        plant(kind, u, y, size, radius, Math.min(0.96, 0.38 + v * 0.84))
      }
    }
    cluster('daisy', 0.056, 0.12, 0.3, 25)
    cluster('cosmos', 0.14, 0.1, 0.22, 15)
    cluster('ranunculus', 0.35, 0.08, 0.29, 18)
    cluster('daisy', 0.54, 0.16, 0.22, 35)
    cluster('cosmos', 0.87, 0.13, 0.31, 23)
    cluster('daisy', 0.94, 0.08, 0.27, 20)
    cluster('cosmos', 0.092, 0.068, 0.51, 7)
    cluster('lace', 0.12, 0.083, 0.57, 7)
    cluster('daisy', 0.207, 0.063, 0.71, 5)
    cluster('forget', 0.339, 0.07, 0.52, 6)
    cluster('daisy', 0.428, 0.095, 0.62, 9)
    cluster('ranunculus', 0.55, 0.079, 0.71, 5)
    cluster('lace', 0.68, 0.136, 0.75, 8)
    cluster('cosmos', 0.82, 0.068, 0.58, 5)
    cluster('daisy', 0.929, 0.11, 0.67, 11)

    // 以花心到画布底边的距离定位前景，换屏幕比例时仍能看到完整的花冠。
    function foreground(kind: Flower, u: number, bottom: number, radius: number) {
      const r = scale * radius
      const size = scale * (bottom * 0.65 + 0.022 + rand() * 0.036)
      plant(kind, u, h - scale * bottom + size + r * 1.65, size, r, 1)
    }
    foreground('bells', 0.039, 0.103, 0.027)
    foreground('daisy', 0.084, 0.054, 0.03)
    foreground('daisy', 0.092, 0.13, 0.017)
    foreground('cosmos', 0.136, 0.16, 0.036)
    foreground('cosmos', 0.168, 0.085, 0.024)
    foreground('lace', 0.214, 0.058, 0.018)
    foreground('forget', 0.324, 0.105, 0.028)
    foreground('forget', 0.361, 0.048, 0.017)
    foreground('daisy', 0.398, 0.124, 0.024)
    foreground('ranunculus', 0.473, 0.049, 0.022)
    foreground('ranunculus', 0.501, 0.118, 0.031)
    foreground('lace', 0.562, 0.059, 0.017)
    foreground('daisy', 0.697, 0.085, 0.021)
    foreground('bells', 0.753, 0.113, 0.027)
    foreground('lace', 0.815, 0.076, 0.023)
    foreground('daisy', 0.872, 0.051, 0.021)
    foreground('cosmos', 0.907, 0.133, 0.034)
    foreground('forget', 0.955, 0.06, 0.023)
    plants.sort((a, b) => a.y - b.y)
  }

  function draw(time: number, px: number, py: number, power: number, range: number) {
    ctx.drawImage(field, 0, horizon, width, height - horizon)
    const dt = Math.min(0.04, Math.max(0, time - last))
    last = time
    for (const p of plants) {
      const { x, y, h, phase, ink, kind } = p
      const wind = 0.24 + 0.17 * Math.sin(time * 1.65 - 8 * x / unit + y / unit * 5)
        + 0.075 * Math.sin(time * 2.67 - 16 * x / unit + phase * 0.45)
      const reach = h + p.radius * 1.65
      const dx = (x + reach * Math.sin(p.lean + wind) - px) / range, dy = (y - reach - py) / range
      const push = power * Math.max(0, 1 - dx * dx - dy * dy) ** 2 * Math.tanh(dx * 6)
      if (!time) p.bend = p.speed = 0
      p.speed += ((push - p.bend) * 145 - p.speed * 13) * dt
      p.bend += p.speed * dt
      const angle = p.lean + wind + p.bend
      const tip = x + Math.sin(angle) * h, top = y - Math.cos(angle) * h
      const mid = x + (tip - x) * 0.22, rise = y - h * 0.57
      const breadth = 0.85 + h * 0.026
      ctx.globalAlpha = p.opacity
      ctx.fillStyle = ink
      ctx.beginPath()
      ctx.moveTo(x, y)
      ctx.quadraticCurveTo(mid, rise, tip, top)
      if (kind === 'blade') {
        ctx.quadraticCurveTo(mid + breadth, rise, x + breadth * 0.09, y)
        ctx.fill()
        continue
      }
      if (kind === 'ear') {
        ctx.strokeStyle = ink === awn ? awn : leaf
        ctx.lineWidth = 0.38 + h * 0.004
      } else {
        ctx.strokeStyle = ink
        ctx.lineWidth = 0.3 + p.radius * 0.095
        ctx.globalAlpha *= Math.min(1, 0.12 + p.radius / unit * 43)
      }
      ctx.stroke()
      ctx.save()
      ctx.translate(tip, top)
      if (kind === 'ear') {
        ctx.rotate(Math.atan2(tip - mid, rise - top))
        ctx.scale(h * 0.21, h * 0.21)
        ctx.globalAlpha = 0.33 + p.opacity * 0.58
        ctx.fillStyle = ink === awn ? sun : awn
        ctx.fill(plume)
      } else {
        const { canvas, base } = flowers[kind]
        const scale = p.radius / 64
        ctx.globalAlpha = p.opacity
        ctx.imageSmoothingQuality = 'medium'
        ctx.rotate(angle * 0.9 + 0.14 * Math.sin(phase))
        ctx.scale(Math.cos(phase) > 0 ? scale : -scale, scale)
        ctx.drawImage(canvas, -base, -193)
      }
      ctx.restore()
    }
    ctx.globalAlpha = 1
  }

  return { resize, draw }
}
