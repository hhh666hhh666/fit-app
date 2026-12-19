// 小米 / Android Motion Photo 1.0。只有可验证的双项目 JPEG + MP4 才重封装。
const XMP = 'http://ns.adobe.com/xap/1.0/\0'
const ascii = new TextDecoder('latin1')
const bytes = async (blob: Blob) => new Uint8Array(await blob.arrayBuffer())
const view = (data: Uint8Array) => new DataView(data.buffer, data.byteOffset, data.byteLength)

export interface MotionPhoto {
  cover: Blob
  video: Blob
  timestamp: string
  codec: string
  audio: boolean
}

// 只遍历 MP4 的盒子边界。跳过 mdat，不把整段视频读进内存。
function boxes(data: Uint8Array, start = 0) {
  const found: { type: string; body: Uint8Array }[] = []
  for (let p = start; p + 8 <= data.length; ) {
    const n = view(data).getUint32(p)
    if (n < 8 || p + n > data.length || found.length >= 512) break
    found.push({ type: ascii.decode(data.subarray(p + 4, p + 8)), body: data.subarray(p + 8, p + n) })
    p += n
  }
  return found
}

function child(data: Uint8Array | undefined, type: string) {
  return data && boxes(data).find(b => b.type === type)?.body
}

async function tracks(video: Blob) {
  let moov: Uint8Array | undefined
  let media = false
  let offset = 0
  for (let i = 0; i < 128 && offset + 8 <= video.size; i++) {
    const header = await bytes(video.slice(offset, offset + 16))
    const size = view(header).getUint32(0)
    // 小米相机即使录制短片也会给 mdat 写 64 位长度。
    const prefix = size === 1 ? 16 : 8
    if (header.length < prefix) return
    const length = size === 1 ? Number(view(header).getBigUint64(8)) : size
    const type = ascii.decode(header.subarray(4, 8))
    if ((!i && type !== 'ftyp') || length < prefix || offset + length > video.size) return
    if (type === 'mdat' && length > prefix) media = true
    if (type === 'moov' && length <= 2 * 1024 * 1024) moov = await bytes(video.slice(offset + prefix, offset + length))
    offset += length
  }
  if (!media || !moov || offset !== video.size) return
  let audio = false
  let codec = ''
  for (const track of boxes(moov).filter(b => b.type === 'trak')) {
    const mdia = child(track.body, 'mdia')
    const handler = child(mdia, 'hdlr')
    if (!handler) continue
    const kind = ascii.decode(handler.subarray(8, 12))
    if (kind === 'soun') audio = true
    if (kind !== 'vide') continue
    const stsd = child(child(child(mdia, 'minf'), 'stbl'), 'stsd')
    const format = stsd && boxes(stsd, 8)[0]?.type
    if (format) codec = /^avc[13]$/.test(format) ? 'H.264' : /^(hvc1|hev1)$/.test(format) ? 'H.265' : format
  }
  if (codec) return { audio, codec }
}

function attr(tag: string, name: string) {
  return tag.match(new RegExp('(?:\\s|:)' + name + '\\s*=\\s*["\\x27]([^"\\x27]*)["\\x27]'))?.[1]
}

// 接口和旧缓存里的图片类型可能附带 charset，播放与保存只按媒体类型判断。
export function photoMime(file: Blob) {
  return file.type.split(';', 1)[0].trim()
}

// null 是普通图，unknown 是疑似实况但结构不支持或不完整，必须保护原件。
export async function inspectMotion(file: Blob): Promise<MotionPhoto | 'unknown' | null> {
  if (photoMime(file) !== 'image/jpeg') return null
  const head = await bytes(file.slice(0, 256 * 1024))
  if (head[0] !== 255 || head[1] !== 216) return null
  let xml = ''
  let p = 2
  let headerEnd = p
  while (true) {
    if (head[p++] !== 0xff) return 'unknown'
    // 标记前允许连续 FF 填充。TEM 与 RST0–7 没有长度字段。
    while (head[p] === 0xff) p++
    if (p >= head.length) return 'unknown'
    const marker = head[p++]
    if (marker === 0xda || marker === 0xd9) break
    if (marker === 0x01 || (marker >= 0xd0 && marker <= 0xd7)) continue
    if (marker === 0 || p + 2 > head.length) return 'unknown'
    const size = view(head).getUint16(p)
    if (size < 2 || p + size > head.length) return 'unknown'
    if (marker === 0xe1) {
      const payload = ascii.decode(head.subarray(p + 2, p + size))
      if (payload.startsWith(XMP) && /MotionPhoto|MicroVideo/.test(payload)) xml = payload
    }
    p += size
    headerEnd = p
  }
  if (!xml) return null
  const items = xml.match(/<[\w.-]+:Item\b[^>]*>/g) ?? []
  if (attr(xml, 'MotionPhoto') !== '1' || attr(xml, 'MotionPhotoVersion') !== '1' ||
      items.length !== 2 || attr(items[0], 'Semantic') !== 'Primary' ||
      attr(items[1], 'Semantic') !== 'MotionPhoto' || attr(items[1], 'Mime') !== 'video/mp4' ||
      items.some(item => (attr(item, 'Padding') ?? '0') !== '0')) return 'unknown'
  const timestamp = attr(xml, 'MotionPhotoPresentationTimestampUs') ?? '-1'
  const sizeText = attr(items[1], 'Length')
  if (!sizeText || !/^\d{1,9}$/.test(sizeText)) return 'unknown'
  const length = Number(sizeText)
  const split = file.size - length
  if (!/^(?:-1|\d{1,16})$/.test(timestamp) || !Number.isSafeInteger(length) ||
      length < 24 || split < headerEnd + 2) return 'unknown'
  const end = await bytes(file.slice(split - 2, split))
  if (end[0] !== 255 || end[1] !== 217) return 'unknown'
  const video = file.slice(split, file.size, 'video/mp4')
  const info = await tracks(video)
  return info ? { ...info, timestamp, video, cover: file.slice(0, split, 'image/jpeg') } : 'unknown'
}

// 重建最小 XMP，避免把旧封面的定位、尺寸或旋转方向带回画布导出的 JPEG。
export async function packMotion(jpeg: Blob, motion: MotionPhoto) {
  const payload = new TextEncoder().encode(XMP + '<x:xmpmeta xmlns:x="adobe:ns:meta/">' +
    '<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"><rdf:Description rdf:about="" ' +
    'xmlns:GCamera="http://ns.google.com/photos/1.0/camera/" xmlns:Container="http://ns.google.com/photos/1.0/container/" ' +
    'xmlns:Item="http://ns.google.com/photos/1.0/container/item/" GCamera:MotionPhoto="1" GCamera:MotionPhotoVersion="1" ' +
    'GCamera:MotionPhotoPresentationTimestampUs="' + motion.timestamp + '"><Container:Directory><rdf:Seq>' +
    '<rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary"/></rdf:li>' +
    '<rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="' +
    motion.video.size + '" Item:Padding="0"/></rdf:li></rdf:Seq></Container:Directory></rdf:Description></rdf:RDF></x:xmpmeta>')
  const n = payload.length + 2
  const app1 = new Uint8Array([255, 225, n >> 8, n & 255])
  const packed = new Blob([jpeg.slice(0, 2), app1, payload, jpeg.slice(2), motion.video], { type: 'image/jpeg' })
  const check = await inspectMotion(packed)
  if (!check || check === 'unknown' || check.video.size !== motion.video.size) throw new Error('实况封装失败')
  return packed
}
