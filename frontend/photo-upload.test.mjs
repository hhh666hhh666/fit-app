import assert from 'node:assert/strict'
import test from 'node:test'
import { prepareUpload, validThreshold } from './src/utils/photo-upload.ts'

const settings = { photoQuality: 'high', smallPhotoOriginal: true, smallPhotoMb: 2 }
const MB = 1024 * 1024
const file = (size, type = 'image/jpeg') => new Blob([new Uint8Array(size)], { type })
const skip = () => assert.fail('不应调用编码器')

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
