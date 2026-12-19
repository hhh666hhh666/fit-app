import assert from 'node:assert/strict'
import test from 'node:test'
import { prepareUpload, validThreshold } from './src/utils/photo-upload.ts'
import { inspectMotion, packMotion, photoMime } from './src/utils/motion-photo.ts'

const settings = { photoQuality: 'high', smallPhotoOriginal: true, smallPhotoMb: 2 }
const MB = 1024 * 1024
const file = (size, type = 'image/jpeg') => new Blob([new Uint8Array(size)], { type })
const skip = () => assert.fail('不应调用编码器')

function box(type, ...data) {
  const body = Buffer.concat(data)
  const header = Buffer.alloc(8)
  header.writeUInt32BE(body.length + 8)
  header.write(type, 4)
  return Buffer.concat([header, body])
}

const jpeg = n => new Blob([Buffer.from('ffd8ffda0002', 'hex'), Buffer.alloc(n), Buffer.from([255, 217])], { type: 'image/jpeg' })
const mdat = Buffer.from('000000016d646174000000000000001101', 'hex')
const video = new Blob([
  box('ftyp', Buffer.from('mp42')), mdat,
  box('moov',
    box('trak', box('mdia', box('hdlr', Buffer.alloc(8), Buffer.from('vide')),
      box('minf', box('stbl', box('stsd', Buffer.alloc(8), box('avc1')))))),
    box('trak', box('mdia', box('hdlr', Buffer.alloc(8), Buffer.from('soun')))))
])
const live = () => packMotion(jpeg(4000), { video, timestamp: '123456' })

test('JPEG 连续填充、TEM 和重启标记不占用段长，普通图仍压缩，实况仍保留原音视频', async () => {
  const prefix = Buffer.from('ffd8ffffe000040000ff01ffffd0ffd7ffff', 'hex')
  const src = await live()
  const options = { photoQuality: 'medium', smallPhotoOriginal: false }
  for (const motion of [false, true]) {
    const input = new Blob([
      prefix, motion ? src.slice(2, -video.size - 2) : Buffer.from('ffda0002', 'hex'),
      Buffer.alloc(60000), Buffer.from('ffd9', 'hex'), motion ? video : new Uint8Array()
    ], { type: 'image/jpeg' })
    const found = await inspectMotion(input)
    if (motion) assert.equal(found.audio, true)
    else assert.equal(found, null)
    const out = await prepareUpload(input, options, async cover => {
      assert.equal(cover.size, input.size - (motion ? video.size : 0))
      return { width: 3000, height: 4000, blob: jpeg(100) }
    })
    assert.equal(out.info.action, 'jpeg')
    const packed = await inspectMotion(out.blob)
    if (motion) assert.deepEqual(await packed.video.arrayBuffer(), await video.arrayBuffer())
    else assert.equal(packed, null)
  }
})

test('填充截断或 XMP 段覆盖视频时保留原件', async () => {
  const src = await live()
  const overlap = new Uint8Array(await src.arrayBuffer())
  new DataView(overlap.buffer).setUint16(4, overlap.length - 4)
  for (const data of [Buffer.from('ffd8ffffff', 'hex'), Buffer.from('ffd8ffffe100', 'hex'), overlap]) {
    const input = new Blob([data], { type: 'image/jpeg' })
    assert.equal(await inspectMotion(input), 'unknown')
    const out = await prepareUpload(input, { photoQuality: 'low', smallPhotoOriginal: false }, skip)
    assert.equal(out.info.action, 'motionFallback')
    assert.equal(out.blob, input)
  }
})

test('服务端图片带 charset 时仍能识别实况与保存格式', async () => {
  const response = new Blob([await live()], { type: 'image/jpeg;charset=UTF-8' })
  assert.equal(photoMime(response), 'image/jpeg')
  assert.equal((await inspectMotion(response)).audio, true)
  assert.equal(photoMime(file(12, 'image/png; charset=UTF-8')), 'image/png')
  assert.equal(await inspectMotion(new Blob([response], { type: 'text/plain; image/jpeg' })), null)
})

test('实况只编码封面，保留时间点和包含 64 位 mdat 的完整音视频', async () => {
  const src = await live()
  for (const photoQuality of ['low', 'medium', 'high']) {
    const result = await prepareUpload(src, { photoQuality, smallPhotoOriginal: false }, async cover => {
      assert.equal(cover.size + video.size, src.size)
      return { width: 3000, height: 4000, blob: jpeg(100) }
    })
    assert.ok(result.blob.size < src.size)
    const m = await inspectMotion(result.blob)
    assert.equal(m.timestamp, '123456')
    assert.equal(m.codec, 'H.264')
    assert.equal(m.audio, true)
    assert.deepEqual(await m.video.arrayBuffer(), await video.arrayBuffer())
  }
  assert.equal((await prepareUpload(src, settings, skip)).blob, src)
  assert.equal((await prepareUpload(src, { photoQuality: 'lossless' }, skip)).blob, src)
})

test('损坏的实况、封装失败或低档增大保留原件', async () => {
  const src = await live()
  const broken = src.slice(0, -1, 'image/jpeg')
  const options = { photoQuality: 'low', smallPhotoOriginal: false }
  assert.equal(await inspectMotion(broken), 'unknown')
  assert.equal((await prepareUpload(broken, options, skip)).info.action, 'motionFallback')
  for (const blob of [jpeg(5000), file(20)]) {
    const r = await prepareUpload(src, options, async () => ({ width: 4000, height: 3000, blob }))
    assert.equal(r.blob, src)
  }
})

test('原图与阈值优先，包含等于 2 MB 和自定义阈值', async () => {
  for (const quality of ['low', 'medium', 'high', 'lossless']) {
    const src = file(2 * MB, 'image/webp')
    const r = await prepareUpload(src, { ...settings, photoQuality: quality }, skip)
    assert.equal(r.blob, src)
    assert.equal(r.info.action, quality === 'lossless' ? 'lossless' : 'small')
  }
  const r = await prepareUpload(file(MB / 2), { ...settings, smallPhotoMb: 0.5 }, skip)
  assert.equal(r.info.thresholdMb, 0.5)
})

test('超过阈值一字节，三档分辨率与质量独立', async () => {
  for (const [photoQuality, q, edge] of [['high', 90, Infinity], ['medium', 80, Infinity], ['low', 70, 1600]]) {
    const r = await prepareUpload(file(2 * MB + 1), { ...settings, photoQuality }, async (_, quality, max) => {
      assert.equal(quality, q / 100)
      assert.equal(max, edge)
      return { width: 3072, height: 4096, blob: file(100) }
    })
    assert.equal(r.info.action, 'jpeg')
    assert.equal(r.info.originalWidth, 3072)
    assert.equal(r.info.jpegQuality, q)
  }
})

test('关闭直传后等大或变大保留原件，不能绕过低档尺寸或格式限制', async () => {
  const options = { ...settings, smallPhotoOriginal: false }
  const src = file(200)
  for (const size of [200, 201]) {
    const encode = async () => ({ width: 1800, height: 1600, blob: file(size) })
    const r = await prepareUpload(src, options, encode)
    assert.equal(r.blob, src)
    assert.equal(r.info.action, 'noSaving')
    assert.equal((await prepareUpload(src, { ...options, photoQuality: 'low' }, encode)).info.action, 'jpeg')
    assert.equal((await prepareUpload(file(200, 'image/bmp'), settings, encode)).info.action, 'jpeg')
  }
})

test('阈值允许 0.1 至 50 MB，最多两位小数', () => {
  for (const value of ['0.1', '2', '1.25', '50.00']) assert.ok(validThreshold(value))
  for (const value of ['', '-1', '0', '0.09', '2.001', '50.01', '1e1']) assert.ok(!validThreshold(value))
})
