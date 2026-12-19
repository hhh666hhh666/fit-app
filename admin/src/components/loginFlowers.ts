// 花冠和叶片只绘制一次，每帧只需把整枝花接到随风弯曲的茎上。
export function createFlowers(color: (name: string) => string) {
  let c: CanvasRenderingContext2D
  const tau = 2 * Math.PI
  const mint = color('mint'), leafy = color('sprig'), deep = color('stalk'), spring = color('spring')
  const cream = color('sun'), butter = color('butter'), orange = color('gold'), bluegray = color('petal-shade')
  const white = color('daylight'), shade = color('leaf-shade')

  function sprig(base: number, paint: () => void) {
    const canvas = document.createElement('canvas')
    canvas.width = 230
    canvas.height = 212
    const context = canvas.getContext('2d')
    if (context) {
      c = context
      c.lineCap = 'round'
      c.lineJoin = 'round'
      paint()
    }
    return { canvas, base }
  }

  function at(x: number, y: number, angle: number, w: number, h: number, draw: () => void) {
    c.save()
    c.translate(x, y)
    c.rotate(angle)
    c.scale(w, h)
    draw()
    c.restore()
  }

  function fill(path: string, ink: string) {
    c.fillStyle = ink
    c.fill(new Path2D(path))
  }

  function line(path: string, ink: string, width: number) {
    c.strokeStyle = ink
    c.lineWidth = width
    c.stroke(new Path2D(path))
  }

  function oval(x: number, y: number, w: number, h: number, ink: string, angle = 0) {
    c.fillStyle = ink
    c.beginPath()
    c.ellipse(x, y, w, h, angle, 0, tau)
    c.fill()
  }

  const dot = (x: number, y: number, r: number, ink: string) => oval(x, y, r, r, ink)
  const stem = (path: string, width = 7) => line(path, deep, width)

  function leaf(x: number, y: number, s: number, a: number, pale = false) {
    at(x, y, a, s, Math.abs(s), () => {
      fill('M0 0 C-2 -27 20 -50 54 -45 C61 -44 61 -41 60 -34 C54 -4 24 7 0 0Z', pale ? spring : mint)
      fill('M0 0 C14 -6 44 -26 59 -42 Q62 -39 59 -29 C52 -1 19 8 0 0Z', pale ? shade : leafy)
    })
  }

  function turn(n: number, start: number, draw: (i: number) => void) {
    for (let i = 0; i < n; i++) at(0, 0, start + i * tau / n, 1, 1, () => draw(i))
  }

  function puff(n: number, distance: number, r: number, ink: string, phase = 0) {
    dot(0, 0, distance + 1, ink)
    turn(n, phase, () => dot(0, -distance, r, ink))
  }

  function yolk(x: number, y: number, s: number) {
    at(x, y, 0.08, s, s, () => {
      oval(0, 2, 24, 22, orange)
      oval(-1, -1, 23, 20, butter)
      oval(-8, -9, 6.4, 3.5, color('honey'), -0.42)
    })
  }

  function daisy() {
    stem('M122 193 Q129 146 100 79', 8)
    leaf(122, 183, -0.86, -0.13, true)
    leaf(121, 167, 0.99, -0.14)
    at(101, 80, -0.19, 0.95, 0.9, () => {
      const petal = 'M-5 -6 C-19 -16 -26 -51 -14 -61 C-4 -71 13 -68 17 -57 C24 -39 12 -12 6 -6Z'
      at(0, 4, 0, 1.035, 1.035, () => turn(8, 0, () => fill(petal, bluegray)))
      turn(8, 0, i => fill(petal, i % 2 === 0 ? white : cream))
      yolk(-1, 0, 1.02)
    })
  }

  function cosmos() {
    stem('M105 193 Q98 147 125 84')
    leaf(107, 183, 0.85, 0.23, true)
    leaf(106, 164, -0.82, 0.22)
    at(126, 81, 0.24, 1, 0.91, () => {
      const p = 'M0 1 C-16 -5 -33 -38 -25 -55 Q-20 -67 -9 -63 Q-5 -62 -2 -57 Q0 -54 2 -57 C11 -69 25 -64 27 -52 C31 -33 18 -9 0 1Z'
      turn(4, Math.PI / 4, () => fill(p, color('cosmos-shade')))
      turn(4, 0, i => fill(p, i % 2 ? color('cosmos') : color('cosmos-light')))
      turn(8, 0, () => oval(0, -21, 4.5, 10, color('cosmos-eye')))
      yolk(0, 0, 0.77)
    })
  }

  function forget() {
    stem('M111 193 Q121 118 115 60')
    stem('M116 152 Q105 119 67 97 M116 165 Q134 130 162 107', 5)
    leaf(112, 184, -0.88, -0.19)
    leaf(113, 182, 0.94, 0.23, true)
    function blossom(x: number, y: number, r: number, a: number, sky: string) {
      at(x, y, a, r, r, () => {
        at(0, 4, 0, 1, 1, () => puff(5, 24, 21, color('forget-shade')))
        puff(5, 24, 21, sky)
        puff(5, 9, 6.7, cream)
        dot(0, 0, 8.5, butter)
      })
    }
    blossom(112, 58, 0.92, 0.14, color('forget'))
    blossom(66, 100, 0.75, -0.41, color('forget-sky'))
    blossom(163, 98, 0.79, 0.31, color('forget-blue'))
    blossom(111, 117, 0.56, 0.03, color('forget-light'))
  }

  function ranunculus() {
    stem('M115 193 Q129 141 111 82', 8)
    leaf(119, 167, -0.88, 0.06)
    leaf(117, 182, 0.86, 0.02, true)
    at(111, 81, -0.34, 1, 0.98, () => {
      puff(6, 34, 30, color('apricot-shade'), 0.06)
      at(0, -4, 0, 1, 1, () => puff(6, 34, 29, color('apricot'), 0.06))
      dot(0, -2, 46, color('apricot-shade'))
      turn(5, 0.03, () => fill('M-36 -20 Q-28 -59 6 -46 Q29 -37 30 -14 Q3 -35 -36 -20Z', color('apricot-light')))
      dot(0, -2, 29, color('gold'))
      turn(4, 0.31, () => fill('M-25 -11 C-16 -40 12 -32 18 -12 Q-5 -21 -25 -11Z', color('apricot-core')))
      fill('M-13 2 C-14 -19 12 -19 12 -4 C12 5 1 7 -2 0 Q5 1 4 -4 C-1 -9 -10 -1 -4 6 Q1 13 12 8 C3 21 -13 15 -13 2Z', color('honey'))
    })
  }

  function bell(x: number, y: number, a: number, s: number) {
    at(x, y, a, s, s, () => {
      oval(0, 51, 31, 13, color('bell-inside'))
      line('M0 47 L0 70', butter, 5)
      dot(0, 71, 6, color('seed'))
      const head = 'M0 0 C-31 -1 -26 31 -36 43 C-43 53 -30 59 -21 54 Q-16 51 -11 55 Q0 65 11 55 Q15 51 22 54 C32 59 43 52 35 42 C25 28 31 1 0 0Z'
      fill(head, color('bell'))
      fill('M8 1 C34 9 24 28 35 42 C43 52 32 59 22 54 Q17 52 14 53 Q22 17 8 1Z', color('bell-shade'))
      line('M-15 28 Q-15 21 -10 16', color('bell-light'), 5.5)
      fill('M-16 9 Q-13 -5 0 -3 Q13 -4 17 9 Q8 11 4 7 Q-1 17 -7 7 Q-11 10 -16 9Z', leafy)
    })
  }

  function bells() {
    stem('M110 193 C103 141 96 44 133 31 Q145 26 154 35')
    stem('M105 112 Q91 38 63 62 M106 149 Q123 84 151 102', 5.5)
    leaf(108, 179, -0.88, -0.12, true)
    leaf(110, 191, 0.73, 0.22)
    bell(154, 35, -0.59, 0.71)
    bell(63, 62, 0.27, 0.98)
    bell(151, 101, -0.36, 0.82)
  }

  function lace() {
    stem('M119 193 Q119 146 111 114', 7)
    stem('M112 128 Q80 106 57 87 M113 129 Q148 115 174 89 M112 119 L95 65 M112 122 L140 63 M113 123 L112 101', 4.5)
    leaf(118, 183, -0.9, -0.13)
    leaf(117, 169, 0.96, 0.01, true)
    function floret(x: number, y: number, r: number, a: number, pale: boolean) {
      at(x, y, a, r, r, () => {
        at(0, 3, 0, 1.03, 1.03, () => puff(5, 16, 14, bluegray))
        puff(5, 16, 14, pale ? color('haze') : white)
        dot(0, 0, 7.6, color('seed'))
      })
    }
    floret(50, 80, 0.86, -0.32, true)
    floret(88, 54, 1.10, -0.17, false)
    floret(137, 52, 0.98, 0.23, true)
    floret(176, 84, 0.87, 0.28, false)
    floret(80, 102, 0.67, 0.33, false)
    floret(145, 98, 0.78, -0.13, true)
    floret(113, 88, 0.93, 0.11, false)
  }

  return {
    daisy: sprig(122, daisy),
    cosmos: sprig(105, cosmos),
    forget: sprig(111, forget),
    ranunculus: sprig(115, ranunculus),
    bells: sprig(110, bells),
    lace: sprig(119, lace)
  }
}

export type Flower = keyof ReturnType<typeof createFlowers>
