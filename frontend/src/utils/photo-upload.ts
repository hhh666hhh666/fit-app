import { inspectMotion, packMotion } from './motion-photo.ts'

/** 餐照与日记共用。识别另走固定尺寸的 compress。 */
export type PhotoQuality = 'lossless' | 'high' | 'medium' | 'low'
export const DEFAULT_SMALL_MB = 2
export const JPEG_QUALITY = { high: 90, medium: 80, low: 70 }
export const LOW_EDGE = 1600
export const QUALITY_LABEL = { lossless: '无损', high: '高', medium: '中', low: '低' }
export interface UploadSettings {
  photoQuality: PhotoQuality
  smallPhotoOriginal: boolean
  smallPhotoMb: number
}

export interface CameraInfo {
  takenAt?: string
  camera?: string
  lens?: string
  exposure?: string
}

export interface UploadInfo extends CameraInfo {
  fileName?: string
  quality: PhotoQuality
  action: 'lossless' | 'small' | 'noSaving' | 'jpeg' | 'motionFallback'
  thresholdMb?: number
  originalBytes: number
  originalWidth?: number
  originalHeight?: number
  jpegQuality?: number
}

export function validThreshold(value: string): boolean {
  return /^\d{1,2}(\.\d{1,2})?$/.test(value) && Number(value) >= 0.1 && Number(value) <= 50
}

/** 只摘录可展示的拍摄参数，不转存定位、序列号等字段。损坏或没有 EXIF 时照常上传。 */
export async function readCameraInfo(blob: Blob): Promise<CameraInfo> {
  try {
    const { parseCameraInfo } = await import('./photo-exif')
    return await parseCameraInfo(blob)
  } catch {
    return {}
  }
}

export async function encodeJpeg(original: Blob, quality: number, edge: number) {
  const url = URL.createObjectURL(original)
  const img = new Image()
  const canvas = document.createElement('canvas')
  try {
    await new Promise<void>((resolve, reject) => {
      img.onload = () => resolve()
      img.onerror = () => reject(new Error('图片解码失败'))
      img.src = url
    })
    const width = img.naturalWidth
    const height = img.naturalHeight
    const scale = Math.min(1, edge / Math.max(width, height))
    canvas.width = Math.max(1, Math.round(width * scale))
    canvas.height = Math.max(1, Math.round(height * scale))
    const ctx = canvas.getContext('2d')
    if (!ctx) throw new Error('canvas 不可用')
    ctx.drawImage(img, 0, 0, canvas.width, canvas.height)
    const blob = await new Promise<Blob>((resolve, reject) => {
      canvas.toBlob((b) => b ? resolve(b) : reject(new Error('压缩失败')), 'image/jpeg', quality)
    })
    return { blob, width, height }
  } finally {
    canvas.width = canvas.height = 0
    img.removeAttribute('src')
    URL.revokeObjectURL(url)
  }
}

export async function prepareUpload(original: Blob, settings: UploadSettings, encode = encodeJpeg) {
  const quality = settings.photoQuality
  const thresholdMb = settings.smallPhotoMb ?? DEFAULT_SMALL_MB
  const canKeep = ['image/jpeg', 'image/png', 'image/webp'].includes(original.type)
  const base = { quality, originalBytes: original.size }
  const result = (blob: Blob, info: UploadInfo) => ({ blob, info })
  if (quality === 'lossless') return result(original, { ...base, action: 'lossless' })
  if (canKeep && settings.smallPhotoOriginal !== false && original.size <= thresholdMb * 1024 * 1024) {
    return result(original, { ...base, action: 'small', thresholdMb })
  }
  const edge = quality === 'low' ? LOW_EDGE : Infinity
  const jpegQuality = JPEG_QUALITY[quality]
  const fallback = () => result(original, { ...base, action: 'motionFallback' })
  const motion = await inspectMotion(original).catch(() => 'unknown' as const)
  if (motion === 'unknown') return fallback()
  let encoded
  try {
    const cover = await encode(motion?.cover ?? original, jpegQuality / 100, edge)
    encoded = motion ? { ...cover, blob: await packMotion(cover.blob, motion) } : cover
  } catch (error) {
    if (motion) return fallback()
    throw error
  }
  const { blob, width, height } = encoded
  if (canKeep && blob.size >= original.size && (motion || Math.max(width, height) <= edge)) {
    return result(original, { ...base, action: 'noSaving' })
  }
  return result(blob, {
    ...base, action: 'jpeg', originalWidth: width, originalHeight: height, jpegQuality
  })
}
