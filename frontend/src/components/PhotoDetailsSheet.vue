<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import FtSheet from '@/components/FtSheet.vue'
import { getPhotoDetails, type PhotoDetails } from '@/api/nutrition'
import { QUALITY_LABEL, readCameraInfo, type CameraInfo } from '@/utils/photo-upload'

import type { MotionDetails } from '@/utils/useMotion'
const props = defineProps<{ kind: 'diet' | 'diary'; id: number; url?: string | null; motion?: MotionDetails }>()
defineEmits<{ close: [] }>()
const detail = ref<PhotoDetails>()
const camera = ref<CameraInfo>({})
const dimensions = ref<{ width: number; height: number }>()
const failed = ref(false)

async function load() {
  failed.value = false
  try {
    detail.value = await getPhotoDetails(props.kind, props.id)
  } catch {
    failed.value = true
  }
}
onMounted(load)

// 大图由相册按需加载。复用本地 blob（包括历史照片），不再下载一遍。
watch(() => props.url, (url, _, cleanup) => {
  if (!url) return
  const img = new Image()
  img.onload = () => { dimensions.value = { width: img.naturalWidth, height: img.naturalHeight } }
  img.src = url
  cleanup(() => { img.onload = null })
}, { immediate: true })

watch([() => props.url, detail], async ([url, data]) => {
  if (!url || !data || data.uploadInfo?.action === 'jpeg') return
  try {
    camera.value = await readCameraInfo(await (await fetch(url)).blob())
  } catch {
    // 缓存释放时仍可展示服务器上的文件属性。
  }
}, { immediate: true })

function bytes(n: number) {
  if (n < 1024) return n + ' B'
  return n < 1048576 ? (n / 1024).toFixed(1) + ' KB' : (n / 1048576).toFixed(2) + ' MB'
}

type Group = { title: string; rows: [string, string | null | undefined][] }
const groups = computed<Group[]>(() => {
  const data = detail.value
  if (!data) return []
  const info = data.uploadInfo
  const meta = info?.action === 'jpeg' ? info : camera.value
  const dim = dimensions.value
  const saved = dim ? `${dim.width} × ${dim.height}` : ''
  const original = info?.originalWidth && info.originalHeight
    ? `${info.originalWidth} × ${info.originalHeight}` : info && info.action !== 'jpeg' ? saved : ''
  const delta = info ? info.originalBytes - data.sizeBytes : 0
  const savings = info ? (delta < 0 ? '增加 ' : '') + bytes(Math.abs(delta))
    + '（' + (Math.abs(delta) / info.originalBytes * 100).toFixed(2) + '%）' : ''
  const reason = {
    lossless: '无损档',
    small: `未超过 ${info?.thresholdMb} MB`,
    noSaving: '压缩后体积未减小',
    motionFallback: '保护实况，保留原件',
    jpeg: '未跳过'
  }
  const m = props.motion
  const live: Group[] = m ? [{ title: '实况照片', rows: [
    ['实况时长', m.duration ? m.duration.toFixed(2) + ' 秒' : undefined],
    ['视频分辨率', m.dimensions], ['视频编码', m.codec], ['音轨', m.audio ? '有' : '无']
  ] }] : []
  return [
    { title: '文件', rows: [
      ['原文件名', info?.fileName],
      ['保存格式', data.mime.split('/').pop()?.toUpperCase()],
      ['保存大小', bytes(data.sizeBytes) + '（' + data.sizeBytes.toLocaleString() + ' 字节）'],
      ['保存分辨率', saved],
      ['像素数', dim && (dim.width * dim.height).toLocaleString()],
      ['上传时间', data.createdAt?.replace('T', ' ').slice(0, 19)]
    ] },
    ...live,
    { title: '上传处理', rows: [
      ['画质档位', info && QUALITY_LABEL[info.quality]],
      ['实际处理', info && (info.action === 'jpeg' ? (m ? '仅压缩封面' : 'JPEG 压缩') : '原图直传')],
      ['跳过压缩原因', info && reason[info.action]],
      ['JPEG 参数', info && (info.jpegQuality ? (info.jpegQuality / 100).toFixed(2) : '不适用')],
      ['原始分辨率', original],
      ['原始大小', info && bytes(info.originalBytes) + '（' + info.originalBytes.toLocaleString() + ' 字节）'],
      ['节省空间', savings]
    ] },
    { title: '拍摄信息 · EXIF', rows: [
      ['拍摄时间', meta.takenAt], ['设备', meta.camera], ['镜头', meta.lens], ['曝光参数', meta.exposure]
    ] }
  ]
})
</script>

<template>
  <FtSheet class="photo-detail" title="照片详情" @close="$emit('close')">
    <view v-if="failed" class="status" role="button" @click="load">加载失败，点击重试</view>
    <view v-else-if="!detail" class="status">加载中…</view>
    <view v-else class="sections">
      <view v-for="group in groups" :key="group.title" class="group">
        <text class="heading">{{ group.title }}</text>
        <view v-for="row in group.rows" :key="row[0]" class="line">
          <text class="label">{{ row[0] }}</text>
          <text class="value ft-num" selectable>{{ row[1] || '未知' }}</text>
        </view>
      </view>
    </view>
  </FtSheet>
</template>

<style lang="scss" scoped>
.photo-detail.ft-sheet-mask { z-index: 210; }
.sections {
  overflow-y: auto;
  min-height: 0;
  padding: 0 20rpx 24rpx 0;
}
.group {
  padding: 16rpx 0;
  & + & { border-top: 1rpx solid $app-line; }
}
.heading {
  display: block;
  margin-bottom: 8rpx;
  font-size: $text-md;
  font-weight: $weight-bold;
  color: $app-ink;
}
.line {
  display: flex;
  justify-content: space-between;
  gap: 20rpx;
  padding: 9rpx 0;
  font-size: $text-base;
}
.label, .status { color: $app-ink-muted; flex-shrink: 0; }
.value { text-align: right; overflow-wrap: anywhere; color: $app-ink; }
</style>
