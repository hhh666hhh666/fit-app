import assert from 'node:assert/strict'
import test from 'node:test'
import { prepareUpload, validThreshold } from './src/utils/photo-upload.ts'
import { inspectMotion, packMotion, photoMime } from './src/utils/motion-photo.ts'
import { DiaryInsertions } from './src/utils/diary-insert.ts'
import { advanceProgress, cancelUpload, enqueueUpload, onMealPhotosSaved, resetUploads,
  retryUpload, uploadPercent, uploads } from './src/utils/upload-queue.ts'

const settle = () => new Promise(resolve => setImmediate(resolve))
function add(meal, name, calls, releases, date = '2026-12-19') {
  enqueueUpload({ kind: 'meal', date, meal }, (signal, progress) => new Promise((resolve, reject) => {
    calls.push({ name, signal, progress, resolve, reject })
    progress(0)
  }), {
    release: () => releases.push(name)
  })
}

test('餐照并发两张，跨餐次追加，按顺序补位，保存后才到 100%', async t => {
  const calls = [], releases = [], refreshes = []
  t.after(resetUploads)
  t.after(onMealPhotosSaved((...args) => refreshes.push(args)))
  add('breakfast', 'a', calls, releases)
  add('lunch', 'b', calls, releases)
  add('dinner', 'c', calls, releases, '2026-12-20')
  assert.deepEqual(calls.map(c => c.name), ['a', 'b'])
  assert.equal(uploads[2].stage, '排队中')
  calls[0].progress(0.5)
  assert.equal(uploadPercent(uploads), 16.66)
  calls[1].progress(1)
  assert.equal(uploads[1].stage, '正在保存')
  assert.equal(calls.length, 2)
  calls[1].resolve()
  await settle()
  assert.equal(calls[2].name, 'c')
  calls[0].progress(1)
  calls[2].progress(1)
  assert.ok(uploadPercent(uploads) < 100)
  calls[0].resolve()
  calls[2].resolve()
  await settle()
  assert.equal(uploadPercent(uploads), 100)
  assert.deepEqual(releases, ['b', 'a', 'c'])
  assert.deepEqual(refreshes, [['2026-12-19', 'lunch'], ['2026-12-19', 'breakfast'], ['2026-12-20', 'dinner']])
})

test('取消排队和在传照片、失败排尾重试、换账号后旧回调失效', async t => {
  const calls = [], releases = [], saved = []
  t.after(resetUploads)
  t.after(onMealPhotosSaved((...args) => saved.push(args)))
  for (const name of 'abcde') add('lunch', name, calls, releases)
  cancelUpload(uploads[2])
  cancelUpload(uploads[0])
  assert.ok(calls[0].signal.aborted)
  assert.equal(calls[2].name, 'd')
  calls[1].reject(new Error('空间不足'))
  await settle()
  assert.equal(calls[3].name, 'e')
  assert.deepEqual(releases, ['c', 'a'])
  const failed = uploads[0]
  assert.equal(failed.error, '空间不足')
  retryUpload(failed)
  retryUpload(failed)
  assert.equal(failed.stage, '排队中')
  cancelUpload(uploads[0])
  assert.equal(calls[4].name, 'b')
  resetUploads()
  assert.ok(calls.every(c => c.signal.aborted))
  assert.deepEqual(releases.sort(), [...'abcde'])
  add('snack', 'new', calls, releases)
  for (const job of calls.slice(0, 5)) job.resolve()
  await settle()
  assert.deepEqual(saved, [])
  assert.deepEqual(uploads.map(i => i.meal), ['snack'])
})

test('跨入口共用两个名额，AI 分析不假报完成，关闭识别页不影响日记或头像', async t => {
  t.after(resetUploads)
  const scope = new AbortController()
  let finish
  const ai = enqueueUpload({ kind: 'ai', label: '早餐识别' }, (_, progress) => {
    progress(1)
    return new Promise(resolve => { finish = resolve })
  }, { scope: scope.signal })
  const diary = enqueueUpload({ kind: 'diary' }, async (_, progress) => { progress(1); return 42 })
  const avatar = enqueueUpload({ kind: 'avatar' }, async () => true)
  assert.deepEqual(uploads.map(item => item.stage), ['AI 识别中', '正在保存', '排队中'])
  assert.ok(uploadPercent(uploads) < 100)
  scope.abort()
  finish('过期的识别结果')
  assert.deepEqual(await Promise.all([ai, diary, avatar]), [null, 42, true])
  assert.deepEqual(uploads.map(item => item.kind), ['diary', 'avatar'])
})

test('AI 上传完成独立于识别，迟到的进度不回退，识别失败后重试重新传图', async t => {
  t.after(resetUploads)
  const calls = []
  const result = enqueueUpload({ kind: 'ai', label: '营养成分表' }, (_, progress) =>
    new Promise((resolve, reject) => calls.push({ progress, resolve, reject })))
  const item = uploads[0]
  calls[0].progress(0.32)
  assert.equal(item.fraction, 0.32)
  calls[0].progress(1)
  calls[0].progress(0.5)
  assert.equal(item.fraction, 1)
  assert.equal(item.stage, 'AI 识别中')
  assert.ok(uploadPercent(uploads) < 100)
  calls[0].reject(new Error('识别服务暂时不可用'))
  await settle()
  assert.equal(item.fraction, 1)
  retryUpload(item)
  assert.equal(item.fraction, 0)
  calls[1].progress(0.12)
  calls[1].reject(new Error('网络异常'))
  await settle()
  assert.equal(item.fraction, 0)
  retryUpload(item)
  calls[2].progress(1)
  calls[2].resolve('草稿')
  assert.equal(await result, '草稿')
  assert.equal(uploadPercent(uploads), 100)
})

test('手动重试把结果交回原调用方，登出会结束尚未处理的失败任务', async t => {
  t.after(resetUploads)
  let attempts = 0
  const cover = enqueueUpload({ kind: 'food', foodId: 5 }, async () => {
    if (!attempts++) throw new Error('请重试')
    return 'new-key'
  })
  const diary = enqueueUpload({ kind: 'diary' }, async () => { throw new Error('网络异常') })
  await settle()
  retryUpload(uploads[0])
  assert.equal(await cover, 'new-key')
  resetUploads()
  assert.equal(await diary, null)
})

test('日记在插图前后继续编辑，后选的图先传完，移除中间一张仍按选择顺序插入', () => {
  const inserts = new DiaryInsertions()
  inserts.sync('开头结尾')
  const [first, second, last] = [1, 2, 3].map(() => inserts.reserve(2))
  inserts.sync('修改开头结尾')
  inserts.sync('修改开头结尾补充')
  const patch = last(33)
  assert.equal(patch.content, '修改开头\n![图片](diary-photo:33)\n结尾补充')
  second(null)
  inserts.sync(patch.content.slice(2))
  assert.equal(first(11).content, '开头\n![图片](diary-photo:11)\n![图片](diary-photo:33)\n结尾补充')
  assert.equal(inserts.pending, false)
})

test('日记多次追加保留各自的插入位置，不覆盖同一位置的新文字', () => {
  const inserts = new DiaryInsertions()
  inserts.sync('甲乙')
  const a = inserts.reserve(0)
  const b = inserts.reserve(2)
  inserts.sync('甲乙丙')
  a(1)
  assert.equal(b(2).content, '![图片](diary-photo:1)\n甲乙\n![图片](diary-photo:2)\n丙')
})

test('追加选图时第一张回填，后选图片留在原文末尾，倒序完成也不拆开图片引用', () => {
  const positions = new DiaryInsertions()
  positions.sync('你好世界')
  const first = positions.reserve(2)
  const picker = positions.track(4)
  const previous = first(101).content
  assert.equal(picker.pos, previous.length)
  assert.equal(positions.pending, false)
  const second = positions.reserve(picker.pos)
  const third = positions.reserve(picker.pos)
  picker.release()
  third(103)
  assert.equal(second(102).content, '你好\n![图片](diary-photo:101)\n世界\n![图片](diary-photo:102)\n![图片](diary-photo:103)\n')
  assert.equal(positions.pending, false)
})

test('相册或引用弹层位置跟随同位置的回填和两侧编辑，取消后不再移动或阻塞保存', () => {
  const positions = new DiaryInsertions()
  positions.sync('你好世界')
  const first = positions.reserve(2)
  const picker = positions.track(2)
  const content = first(101).content
  assert.equal(content.slice(picker.pos), '世界')
  positions.sync('## ' + content)
  positions.sync('## ' + content + '！')
  assert.equal(('## ' + content + '！').slice(picker.pos), '世界！')
  const end = picker.pos
  picker.release()
  positions.sync('清空重写')
  assert.equal(picker.pos, end)
  assert.equal(positions.pending, false)
})

test('大跨度进度分帧推进，停顿不虚增，单帧耗时过长也不突然跳满', () => {
  let value = 0
  for (let n = 0; n < 180; n++) {
    const next = advanceProgress(value, 0.45, 16)
    assert.ok(next >= value && next <= 0.45 && next - value < 0.006)
    value = next
  }
  assert.equal(value, 0.45)
  assert.equal(advanceProgress(value, value, 5000), value)
  assert.ok(advanceProgress(value, 0.99, 5000) < 0.47)
})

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
