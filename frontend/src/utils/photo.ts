import { apiFetch, begin, readResult } from '@/api/diagnosis'
// ── 餐照：选择 / 压缩（四档）/ 上传 / 取图（H5 原生通道；<img> 带不了鉴权头，一律 fetch→blob）──
//    取图结果进 blob 缓存（ADR 0035）：页面卸载不释放，重复打开同一张不发请求。

import { getSettings } from '@/api/nutrition'
import { encodeJpeg, prepareUpload, readCameraInfo, type UploadSettings } from './photo-upload'
import { API_BASE } from '@/api/base'
import { invalidate } from '@/api/cache'
import {
  avatarKey,
  type AvatarImageKind,
  cachePhoto,
  diaryPhotoKey,
  invalidateDiaryPhoto,
  invalidatePhoto,
  isPhotoEmpty,
  markPhotoEmpty,
  peekPhoto,
  photoKey,
  readPhotoFromDisk,
  savePhotoToDisk,
  thumbKey
} from './photo-cache'

const TOKEN_KEY = 'fitapp_token'
/** 单张上限，与后端 fitapp.storage.photo-max-mb 一致（ADR 0051）。 */
export const MAX_PHOTO_MB = 50
const MAX_BYTES = MAX_PHOTO_MB * 1024 * 1024
/** 一次最多选几张。 */
const MAX_PICK = 9

function authHeader(): Record<string, string> {
  const token = (uni.getStorageSync(TOKEN_KEY) as string) || ''
  return token ? { Authorization: `Bearer ${token}` } : {}
}

/** 选图结果：path＝选到的临时路径；cancelled＝用户主动取消；error＝真失败的原因。 */
export interface ChoosePhotoResult {
  path: string | null
  fileName?: string
  cancelled: boolean
  error?: string
}

/**
 * 选一张照片（相册/相机）。
 *
 * ⚠️ 必须把「用户取消」与「真失败（权限被拒／浏览器拦截／环境不支持）」区分开：
 * 早先的实现把两者一并 resolve(null)，于是任何异常都表现为「点了没反应」，
 * 用户看不到任何提示、也无从排查（真机尤其容易踩到）。
 */
export function choosePhoto(): Promise<ChoosePhotoResult> {
  return new Promise((resolve) => {
    uni.chooseImage({
      count: 1,
      sizeType: ['original'],
      sourceType: ['album', 'camera'],
      success: (res) => {
        const path = (res.tempFilePaths && res.tempFilePaths[0]) || null
        // 空结果也算取消：部分环境用户取消时不给 cancel 事件、只回空数组，
        // 若按「失败」处理会平白弹一次错误提示。
        resolve({ path, fileName: pickedName(res.tempFiles, 0), cancelled: !path })
      },
      fail: (err) => {
        const msg = String((err as { errMsg?: string } | undefined)?.errMsg || '')
        // uni 约定：用户取消 → "chooseImage:fail cancel"；其余均为真失败
        resolve({ path: null, cancelled: msg.includes('cancel'), error: msg || 'chooseImage:fail' })
      }
    })
  })
}

/** AI 识别保持独立的长边限制，不读取相册设置。 */
export async function compress(blob: Blob, quality: number): Promise<Blob> {
  return (await encodeJpeg(blob, quality, 1600)).blob
}

function pickedName(files: unknown, index: number): string | undefined {
  const name = Array.isArray(files) ? files[index]?.name : undefined
  return typeof name === 'string' ? name.split(/[\\/]/).pop()?.slice(0, 255) : undefined
}

interface PickedPhoto {
  path: string
  fileName?: string
}

// 仅释放选择器给本次上传的临时地址，不触碰相册缓存里的 URL。
function releasePicked(path: string) {
  if (path.startsWith('blob:')) URL.revokeObjectURL(path)
}

async function photoForm(picked: PickedPhoto, settings: UploadSettings): Promise<FormData | null> {
  const original = await (await fetch(picked.path)).blob()
  const { blob, info } = await prepareUpload(original, settings)
  if (blob.size > MAX_BYTES) {
    uni.hideLoading()
    const suggestion = info.action === 'motionFallback' ? '实况原图过大，请换一张' : '请换更低的压缩档或其他照片'
    uni.showToast({ title: `照片超过 ${MAX_PHOTO_MB}MB，${suggestion}`, icon: 'none' })
    return null
  }
  // 原图仍含 EXIF，可在看图时读取。仅重编码时需在原图释放前摘录。
  const camera = info.action === 'jpeg' ? await readCameraInfo(original) : {}
  const data = { ...info, ...camera, fileName: picked.fileName }
  const fd = new FormData()
  fd.append('file', blob, 'photo.' + (blob.type.split('/')[1] || 'jpg'))
  fd.append('info', new Blob([JSON.stringify(data)], { type: 'application/json' }))
  return fd
}

/** 选多张照片；取消或失败返回空数组（失败已 toast）。 */
function choosePhotos(count: number): Promise<PickedPhoto[]> {
  return new Promise((resolve) => {
    uni.chooseImage({
      count,
      sizeType: ['original'],
      sourceType: ['album', 'camera'],
      success: (res) => {
        const paths = (res.tempFilePaths as string[] | undefined) ?? []
        resolve(paths.map((path, i) => ({ path, fileName: pickedName(res.tempFiles, i) })))
      },
      fail: (err) => {
        const msg = String((err as { errMsg?: string } | undefined)?.errMsg || '')
        if (!msg.includes('cancel')) {
          console.warn('[photo] 打开相机/相册失败')
          uni.showToast({ title: '没能打开相机或相册，请检查权限设置', icon: 'none' })
        }
        resolve([])
      }
    })
  })
}

/**
 * 选图 →（按档压缩）→ 逐张上传到这一餐（一餐可以有多张，ADR 0045）。
 * 返回传成功的张数；取消或全部失败时为 0（失败已 toast）。
 */
export async function pickAndUploadPhotos(date: string, meal: string): Promise<number> {
  const paths = await choosePhotos(MAX_PICK)
  if (paths.length === 0) return 0
  const op = begin('上传照片')
  const owner = uni.getStorageSync(TOKEN_KEY)
  let uploaded = 0
  uni.showLoading({ title: '上传中…' })
  try {
    const settings = await getSettings()
    for (const picked of paths) {
      const fd = await photoForm(picked, settings)
      if (!fd || owner !== uni.getStorageSync(TOKEN_KEY)) return uploaded
      const res = await apiFetch(
        `${API_BASE}/diet/photos?date=${encodeURIComponent(date)}&meal=${encodeURIComponent(meal)}`,
        { method: 'POST', headers: authHeader(), body: fd }, op
      )
      let body: { code?: number; message?: string } | null = null
      try {
        body = await readResult(res)
      } catch {
        /* 非 JSON（如 nginx 错误页） */
      }
      if (!res.ok || !body || body.code !== 0) {
        uni.hideLoading()
        uni.showToast({ title: (body && body.message) || '上传失败', icon: 'none' })
        return uploaded
      }
      uploaded++
    }
    uni.hideLoading()
    return uploaded
  } catch {
    uni.hideLoading()
    uni.showToast({ title: '照片处理失败', icon: 'none' })
    return uploaded
  } finally {
    for (const picked of paths) releasePicked(picked.path)
    // 哪怕只传成功一部分：这一餐的照片和存储占用都变了（ADR 0035）
    if (uploaded > 0) invalidate('diet')
  }
}

/** 取一张图：内存 → 磁盘 → 网络，命中前两层都零请求（ADR 0036）。 */
async function fetchCached(url: string, key: string): Promise<string | null> {
  const hit = peekPhoto(key)
  if (hit) return hit
  // 已知这张没有了：不再为它跑一次 404
  if (isPhotoEmpty(key)) return null
  // 磁盘里可能有上个进程留下的那张
  const fromDisk = await readPhotoFromDisk(key)
  if (fromDisk && fromDisk.size) return cachePhoto(key, fromDisk)
  try {
    const res = await apiFetch(url, { headers: authHeader() })
    if (res.status === 404) {
      markPhotoEmpty(key)
      return null
    }
    if (!res.ok) return null
    const blob = await res.blob()
    if (!blob.size) return null
    savePhotoToDisk(key, blob)
    return cachePhoto(key, blob)
  } catch {
    return null
  }
}

/**
 * 取一张餐照。deleted＝接口明确说没有这张，和网络失败区分开。
 * ⚠️ 调用方**不许 revoke** 拿到的地址——它归缓存所有（ADR 0035）；删图走 `invalidatePhoto`，
 * 缓存自己按 LRU 淘汰。撤销一个正在 `<img>` 上显示的地址会当场变裂图。
 */
export async function fetchMealPhoto(id: number, thumb: boolean): Promise<{ url: string | null; deleted: boolean }> {
  const key = thumb ? thumbKey(id) : photoKey(id)
  const url = await fetchCached(`${API_BASE}/diet/photos/${id}${thumb ? '/thumb' : ''}`, key)
  return { url, deleted: !url && isPhotoEmpty(key) }
}

/** 动作动图（ADR 0055）：文件不会变，同样走 blob 缓存；没有动图返回 null。 */
export function fetchExerciseMedia(id: number, kind: 'gif' | 'thumb' = 'gif'): Promise<string | null> {
  return fetchCached(`${API_BASE}/exercises/${id}/media?kind=${kind}`, `exercise-${kind}:${id}`)
}

/** 回收站列表里的缩略图；取不到返回 null。 */
export function fetchTrashThumb(id: number): Promise<string | null> {
  return fetchCached(`${API_BASE}/trash/${id}/thumb`, `trash-thumb:${id}`)
}

// ── 日记图片（ADR 0044）：共用压缩、配额和 blob 缓存，按 id 取 ──

/** 选图 →（按档压缩）→ 上传，返回图片 id；取消或失败返回 null（失败已 toast）。 */
export async function pickAndUploadDiaryPhoto(): Promise<number | null> {
  const picked = await choosePhoto()
  if (picked.cancelled) return null
  if (!picked.path) {
    console.warn('[photo] 打开相机/相册失败')
    uni.showToast({ title: '没能打开相机或相册，请检查权限设置', icon: 'none' })
    return null
  }
  uni.showLoading({ title: '上传中…' })
  try {
    const fd = await photoForm({ path: picked.path, fileName: picked.fileName }, await getSettings())
    if (!fd) return null
    const res = await apiFetch(`${API_BASE}/diary/photos`, { method: 'POST', headers: authHeader(), body: fd })
    let body: { code?: number; message?: string; data?: number } | null = null
    try {
      body = await readResult(res)
    } catch {
      /* 非 JSON（如 nginx 错误页） */
    }
    uni.hideLoading()
    if (res.ok && body && body.code === 0 && body.data != null) {
      // 存储占用变了，相册也多了一张
      invalidate('diet', 'diary')
      return body.data
    }
    uni.showToast({ title: (body && body.message) || '上传失败', icon: 'none' })
    return null
  } catch {
    uni.hideLoading()
    // 断网时插不了图，但文字还能接着写（ADR 0044）
    uni.showToast({ title: '图片没传上去，文字可以先写', icon: 'none' })
    return null
  } finally {
    releasePicked(picked.path)
  }
}

/** 取一张日记图片。deleted＝接口明确说没有这张（要显示「图片已删除」），和网络失败区分开。 */
export async function fetchDiaryPhoto(id: number, thumb: boolean): Promise<{ url: string | null; deleted: boolean }> {
  const key = diaryPhotoKey(id, thumb)
  const url = await fetchCached(`${API_BASE}/diary/photos/${id}${thumb ? '/thumb' : ''}`, key)
  return { url, deleted: !url && isPhotoEmpty(key) }
}

/** 把一张日记图片移到回收站。成功返回 true；失败已 toast。 */
export async function deleteDiaryPhoto(id: number): Promise<boolean> {
  try {
    const res = await apiFetch(`${API_BASE}/diary/photos/${id}`, { method: 'DELETE', headers: authHeader() })
    let body: { code?: number; message?: string } | null = null
    try {
      body = await readResult(res)
    } catch {
      /* 非 JSON（如 nginx 错误页） */
    }
    if (res.ok && body && body.code === 0) {
      invalidateDiaryPhoto(id)
      invalidate('diet', 'diary')
      return true
    }
    uni.showToast({ title: (body && body.message) || '删除失败', icon: 'none' })
    return false
  } catch {
    uni.showToast({ title: '删除失败', icon: 'none' })
    return false
  }
}

/** 把一张餐照移到回收站。成功返回 true；失败已 toast。 */
export async function deletePhoto(id: number): Promise<boolean> {
  try {
    const res = await apiFetch(`${API_BASE}/diet/photos/${id}`, { method: 'DELETE', headers: authHeader() })
    let body: { code?: number; message?: string } | null = null
    try {
      body = await readResult(res)
    } catch {
      /* 非 JSON（如 nginx 错误页） */
    }
    if (res.ok && body && body.code === 0) {
      invalidatePhoto(id)
      invalidate('diet')
      return true
    }
    uni.showToast({ title: (body && body.message) || '删除失败', icon: 'none' })
    return false
  } catch {
    uni.showToast({ title: '删除失败', icon: 'none' })
    return false
  }
}

// ── 头像（ADR 0051）：原图原样上传，裁剪框随图一起传；取图走同一套 blob 缓存 ──

/** 服务端裁得动的格式：JDK 读不了 WebP。 */
const AVATAR_MIME = ['image/jpeg', 'image/png']

export interface CropBox {
  x: number
  y: number
  size: number
}

/** 选一张图当头像的原图：返回本机 blob（不压缩，原样保留）；取消或不合格返回 null（已 toast）。 */
export function pickAvatarOriginal(): Promise<Blob | null> {
  return pickCropOriginal('头像')
}

/** 选一张要在服务端裁成方图的原图（头像、食物图片）；label 用在提示里。 */
export async function pickCropOriginal(label: string): Promise<Blob | null> {
  const picked = await choosePhoto()
  if (picked.cancelled) return null
  if (!picked.path) {
    console.warn('[photo] 打开相机/相册失败')
    uni.showToast({ title: '没能打开相机或相册，请检查权限设置', icon: 'none' })
    return null
  }
  try {
    const blob = await (await fetch(picked.path)).blob()
    if (!AVATAR_MIME.includes(blob.type)) {
      uni.showToast({ title: `${label}只支持 JPEG/PNG 图片`, icon: 'none' })
      return null
    }
    if (blob.size > MAX_BYTES) {
      uni.showToast({ title: `图片超过 ${MAX_PHOTO_MB}MB`, icon: 'none' })
      return null
    }
    return blob
  } catch {
    uni.showToast({ title: '这张图读不出来，换一张试试', icon: 'none' })
    return null
  }
}

/** 上传新头像（原图 ＋ 裁剪框），成功返回 true；失败已 toast。 */
export async function uploadAvatar(blob: Blob, crop: CropBox): Promise<boolean> {
  uni.showLoading({ title: '上传中…' })
  try {
    const fd = new FormData()
    fd.append('file', blob, blob.type === 'image/png' ? 'avatar.png' : 'avatar.jpg')
    fd.append('x', String(crop.x))
    fd.append('y', String(crop.y))
    fd.append('size', String(crop.size))
    const res = await apiFetch(`${API_BASE}/account/avatars`, { method: 'POST', headers: authHeader(), body: fd })
    let body: { code?: number; message?: string } | null = null
    try {
      body = await readResult(res)
    } catch {
      /* 非 JSON（如 nginx 错误页） */
    }
    uni.hideLoading()
    if (res.ok && body && body.code === 0) {
      // 账号（当前头像）和存储占用都变了
      invalidate('account', 'diet')
      return true
    }
    uni.showToast({ title: (body && body.message) || '上传失败', icon: 'none' })
    return false
  } catch {
    uni.hideLoading()
    uni.showToast({ title: '上传失败，请检查网络', icon: 'none' })
    return false
  }
}

/** 取头像的一种图；取不到返回 null。 */
export function fetchAvatar(id: number, kind: AvatarImageKind = 'crop'): Promise<string | null> {
  return fetchCached(`${API_BASE}/account/avatars/${id}/image?kind=${kind}`, avatarKey(id, kind))
}

// ── 食物图片（ADR 0057）：每条食物一张方图，裁剪框和头像共用；缓存键带 imageKey，换图自然换键，不用手动作废 ──

export type FoodImageKind = 'thumb' | 'full'

/** 取一条食物的图片；没有图或取不到返回 null。imageKey 是食物上的版本号。 */
export function fetchFoodImage(id: number, imageKey: string, kind: FoodImageKind = 'thumb'): Promise<string | null> {
  return fetchCached(`${API_BASE}/foods/${id}/image?kind=${kind}&v=${imageKey}`, `food-${kind}:${id}:${imageKey}`)
}

/** 给自建食物设图（本机原图 ＋ 裁剪框，服务端截方图），成功返回新的 imageKey；失败已 toast、返回 null。 */
export async function uploadFoodImage(foodId: number, blob: Blob, crop: CropBox): Promise<string | null> {
  uni.showLoading({ title: '上传中…' })
  try {
    const fd = new FormData()
    fd.append('file', blob, blob.type === 'image/png' ? 'food.png' : 'food.jpg')
    fd.append('x', String(crop.x))
    fd.append('y', String(crop.y))
    fd.append('size', String(crop.size))
    const res = await apiFetch(`${API_BASE}/foods/${foodId}/image`, { method: 'POST', headers: authHeader(), body: fd })
    let body: { code?: number; message?: string; data?: { imageKey?: string | null } } | null = null
    try {
      body = await readResult(res)
    } catch {
      /* 非 JSON（如 nginx 错误页） */
    }
    uni.hideLoading()
    if (res.ok && body && body.code === 0) {
      // 食物列表（缩略图版本号）和存储占用都变了
      invalidate('food', 'diet')
      return body.data?.imageKey ?? null
    }
    uni.showToast({ title: (body && body.message) || '上传失败', icon: 'none' })
    return null
  } catch {
    uni.hideLoading()
    uni.showToast({ title: '上传失败，请检查网络', icon: 'none' })
    return null
  }
}

/** 去掉自建食物的图片（旧图直接删，不进回收站）。成功返回 true；失败已 toast。 */
export async function removeFoodImage(foodId: number): Promise<boolean> {
  try {
    const res = await apiFetch(`${API_BASE}/foods/${foodId}/image`, { method: 'DELETE', headers: authHeader() })
    const body = (await readResult(res).catch(() => null)) as { code?: number; message?: string } | null
    if (res.ok && body && body.code === 0) {
      invalidate('food', 'diet')
      return true
    }
    uni.showToast({ title: (body && body.message) || '操作失败', icon: 'none' })
    return false
  } catch {
    uni.showToast({ title: '操作失败，请检查网络', icon: 'none' })
    return false
  }
}
