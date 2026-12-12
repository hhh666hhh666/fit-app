import { parse } from 'exifr'
import type { CameraInfo } from './photo-upload'

// 本地模块作为异步入口，避免 uni 将第三方包编译成浏览器无法解析的裸模块路径。
export async function parseCameraInfo(blob: Blob): Promise<CameraInfo> {
  const tags = await parse(blob, {
    pick: ['DateTimeOriginal', 'Make', 'Model', 'LensModel', 'FNumber', 'ExposureTime', 'ISO', 'FocalLength'],
    gps: false, reviveValues: false
  })
  if (!tags) return {}
  const text = (value: unknown) => typeof value === 'string' ? value.trim().slice(0, 128) : ''
  const time = text(tags.DateTimeOriginal).replace(/^(\d{4}):(\d{2}):(\d{2})/, '$1-$2-$3')
  const seconds = Number(tags.ExposureTime)
  const exposure = [
    tags.FocalLength && `${tags.FocalLength} mm`,
    tags.FNumber && `f/${tags.FNumber}`,
    seconds > 0 && (seconds < 1 ? `1/${Math.round(1 / seconds)} s` : `${seconds} s`),
    tags.ISO && `ISO ${tags.ISO}`
  ].filter(Boolean).join(' · ')
  return {
    takenAt: time.slice(0, 40) || undefined,
    camera: [text(tags.Make), text(tags.Model)].filter(Boolean).join(' ').slice(0, 128) || undefined,
    lens: text(tags.LensModel) || undefined,
    exposure: exposure.slice(0, 128) || undefined
  }
}
