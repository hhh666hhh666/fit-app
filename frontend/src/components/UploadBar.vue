<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useBackWhile } from '@/utils/backStack'
import { uploads, MEAL_LABEL, uploadPercent, cancelUpload, retryUpload, type UploadItem } from '@/utils/upload-queue'
import FtIcon from './FtIcon.vue'

const single = computed(() => uploads.length === 1)
const active = computed(() => uploads.length > 0)
const icons = { meal: 'upload', diary: 'picture', avatar: 'user', food: 'bowl', ai: 'sparkle', mixed: 'upload' } as const
const titles = { meal: '餐照上传', diary: '日记图片', avatar: '头像上传', food: '食物图片', ai: 'AI 识别', mixed: '图片上传' }
const notes = { diary: '完成后插入日记', avatar: '完成后更新头像', food: '完成后更新食物封面' }
function itemLabel(item: UploadItem) {
  if (item.kind === 'meal') return MEAL_LABEL[item.meal]
  if (item.kind === 'ai') return item.label
  return single.value && !item.error ? notes[item.kind] : titles[item.kind]
}

const pending = computed(() => uploads.filter(item => item.stage !== '已保存'))
const saved = computed(() => uploads.length - pending.value.length)
const failures = computed(() => pending.value.filter(item => item.stage === '上传失败').length)
const done = computed(() => !pending.value.length)
const kind = computed(() => {
  const items = done.value ? uploads : pending.value
  const first = items[0]?.kind
  return first && items.every(item => item.kind === first) ? first : 'mixed'
})
const analyzing = computed(() => !done.value && pending.value.every(item => item.stage === 'AI 识别中'))
const singleAI = computed(() => pending.value.length === 1 && pending.value[0].kind === 'ai' ? pending.value[0] : undefined)
const hasAI = computed(() => uploads.some(item => item.kind === 'ai'))
// 保存确认偶尔会比最后一帧更早到，短时间内补完余下的动画，不阻塞队列补位。
const total = computed(() => uploadPercent(uploads))
const percent = ref(total.value)
let frame: number | undefined
watch(total, target => {
  if (target <= percent.value || window.matchMedia?.('(prefers-reduced-motion: reduce)').matches) {
    if (frame != null) cancelAnimationFrame(frame)
    frame = undefined
    percent.value = target
    return
  }
  if (frame != null) return
  if (target - percent.value < 1) {
    percent.value = target
    return
  }
  const from = percent.value
  const start = performance.now()
  function finish(now: number) {
    const t = Math.min(1, Math.max(0, (now - start) / 420))
    percent.value = from + (total.value - from) * t
    frame = t < 1 ? requestAnimationFrame(finish) : undefined
  }
  frame = requestAnimationFrame(finish)
})
onBeforeUnmount(() => { if (frame != null) cancelAnimationFrame(frame) })
const mini = ref(false)
const expanded = computed(() => active.value && !mini.value && !done.value)
// 只有一个识别任务时，展开与收起共用顶栏。混合队列展开后在各行显示当前阶段。
const headerProgress = computed(() => {
  if (!hasAI.value) return 'upload'
  if (done.value) return null
  if (singleAI.value) {
    if (singleAI.value.stage === '正在上传') return 'upload'
    return analyzing.value ? 'scan' : null
  }
  if (expanded.value) return null
  if (pending.value.some(item => item.stage === '正在上传')) return 'upload'
  return pending.value.some(item => item.stage === 'AI 识别中') ? 'scan' : null
})
function minimize() {
  mini.value = true
}
function toggle() {
  if (!done.value) mini.value = !mini.value
}
useBackWhile(expanded, minimize)
watch(active, visible => {
  if (visible) mini.value = false
}, { flush: 'sync' })
// 不铺遮罩，点浮层以外的位置仍能直接操作页面。
watch(expanded, (open, _, cleanup) => {
  if (!open) return
  const outside = (event: Event) => {
    if (!(event.target as Element)?.closest?.('.upload')) minimize()
  }
  document.addEventListener('pointerdown', outside, true)
  document.addEventListener('focusin', outside, true)
  cleanup(() => {
    document.removeEventListener('pointerdown', outside, true)
    document.removeEventListener('focusin', outside, true)
  })
})

// 明细保持展开时的排版宽度，只改变外壳的裁剪范围。排队、完成和错误换行时跟随真实高度。
const list = ref<{ $el: HTMLElement } | HTMLElement | null>(null)
const listHeight = ref(typeof ResizeObserver === 'undefined' ? undefined : 0)
watch(list, (node, _, cleanup) => {
  if (!node) {
    if (listHeight.value != null) listHeight.value = 0
    return
  }
  const el = '$el' in node ? node.$el : node
  if (typeof ResizeObserver === 'undefined') return
  const observer = new ResizeObserver(() => { listHeight.value = el.offsetHeight })
  observer.observe(el)
  cleanup(() => observer.disconnect())
}, { flush: 'post' })
const height = computed(() => !expanded.value ? '0px' : listHeight.value == null ? 'auto' : listHeight.value + 'px')
const label = computed(() => {
  if (done.value) return kind.value === 'ai' ? '识别完成' : '上传完成'
  if (singleAI.value) {
    const item = singleAI.value
    if (item.error) return item.fraction === 1 ? '识别失败' : '上传失败'
    return item.stage === 'AI 识别中' ? 'AI 正在识别' : item.stage === '正在上传' ? '图片上传' : item.stage
  }
  if (failures.value) return failures.value + ' 张失败'
  if (analyzing.value || headerProgress.value === 'scan') return 'AI 正在识别'
  if (kind.value === 'ai') return '图片上传'
  if (pending.value.every(item => item.stage === '正在保存' && item.fraction >= 0.9999)) return '正在保存'
  return titles[kind.value]
})
const visiblePercent = computed(() => singleAI.value ? uploadPercent([singleAI.value]) : percent.value)
const displayPercent = computed(() => visiblePercent.value === 100 ? '100%' : Math.min(99.99, visiblePercent.value).toFixed(2) + '%')
</script>

<template>
  <Transition name="upload-float">
    <view v-if="active" class="upload" :class="{ 'upload--mini': !expanded, 'upload--done': done, 'upload--wide': uploads.length > 9 }"
      role="region" aria-label="图片上传队列">
      <view class="upload__toggle" :role="done ? undefined : 'button'" :tabindex="done ? -1 : 0"
        :aria-expanded="expanded" :aria-label="done ? label : expanded ? '最小化上传进度' : '展开上传进度'"
        @click="toggle" @keydown.enter.prevent="toggle" @keydown.space.prevent="toggle">
        <view class="upload__icon" :class="'upload__icon--' + kind">
          <FtIcon :name="done ? 'check' : icons[kind]" :size="19" :stroke="2.2" />
        </view>
        <view class="upload__body">
          <view class="upload__line">
            <text role="status" :class="{ 'upload__error': failures }">{{ label }}</text>
            <text v-if="uploads.length > 1" class="upload__count ft-num">{{ saved }}/{{ uploads.length }}</text>
            <text v-if="headerProgress === 'upload'" class="upload__value ft-num">{{ displayPercent }}</text>
          </view>
          <view v-if="headerProgress === 'upload'" class="upload__track" role="progressbar" aria-label="图片上传进度"
            aria-valuemin="0" aria-valuemax="100" :aria-valuenow="visiblePercent">
            <view class="upload__fill" :style="{ transform: 'scaleX(' + visiblePercent / 100 + ')' }" />
          </view>
          <view v-else-if="headerProgress === 'scan'" class="upload__track" role="progressbar" aria-label="AI 识别进度">
            <view class="upload__scan" />
          </view>
        </view>
        <view v-if="!done" class="upload__chevron">
          <FtIcon name="chevron-down" :size="16" :stroke="2.2" />
        </view>
      </view>
      <view class="upload__details" :style="{ height }" :aria-hidden="!expanded">
        <view ref="list" class="upload__list">
          <view v-for="item in pending" :key="item.id" class="upload__item">
            <view v-if="(!single && !singleAI) || item.kind === 'meal'" class="upload__badge" :class="'upload__badge--' + (item.kind === 'meal' ? item.meal : item.kind)">
              <FtIcon :name="item.kind === 'meal' ? item.meal : icons[item.kind]" :size="18" />
            </view>
            <view class="upload__body">
              <view class="upload__line">
                <text>{{ itemLabel(item) }}<template v-if="item.kind === 'meal' || (item.kind === 'diary' && !single)"> · {{ item.number }}</template></text>
                <text v-if="item.kind === 'meal'" class="upload__date ft-num">{{ item.date.slice(5) }}</text>
                <text v-if="!singleAI && !single && (item.stage === '正在上传' || (item.stage === '正在保存' && item.fraction < 0.9999))"
                  class="ft-num upload__value">{{ uploadPercent([item]).toFixed(2) }}%</text>
                <text v-else-if="!singleAI && !item.error && (!single || item.stage === '准备照片' || item.stage === '排队中')" class="upload__note">{{ item.stage }}</text>
              </view>
              <view v-if="!singleAI && item.stage === 'AI 识别中'" class="upload__track" role="progressbar" aria-label="AI 识别进度">
                <view class="upload__scan" />
              </view>
              <view v-else-if="!singleAI && !single && !item.error && (item.stage === '正在上传' || item.stage === '正在保存')" class="upload__track">
                <view class="upload__fill" :style="{ transform: 'scaleX(' + item.fraction + ')' }" />
              </view>
              <text v-if="item.error" class="upload__error">{{ item.error }}</text>
            </view>
            <view v-if="item.error" role="button" :tabindex="expanded ? 0 : -1" class="upload__action upload__retry"
              @click="retryUpload(item)" @keydown.enter.prevent="retryUpload(item)"
              @keydown.space.prevent="retryUpload(item)">重试</view>
            <view v-if="item.stage !== '正在保存'" role="button" :tabindex="expanded ? 0 : -1" class="upload__action"
              :aria-label="(item.error ? '移除' : '取消') + (item.kind === 'meal' ? MEAL_LABEL[item.meal] : titles[item.kind]) + item.number"
              @click="cancelUpload(item)" @keydown.enter.prevent="cancelUpload(item)"
              @keydown.space.prevent="cancelUpload(item)">
              {{ item.error ? '移除' : '取消' }}
            </view>
          </view>
        </view>
      </view>
    </view>
  </Transition>
</template>

<style scoped lang="scss">
.upload {
  position: fixed;
  z-index: 900;
  top: $upload-top;
  left: 50%;
  transform: translateX(-50%);
  transform-origin: top center;
  width: $upload-width;
  overflow: hidden;
  border-radius: $upload-radius;
  background: $upload-bg;
  box-shadow: $upload-shadow;
  font: 600 14px/1.35 $font-text;
  color: $upload-ink;
  transition: width 380ms $upload-ease;
  user-select: none;
}
.upload__toggle, .upload__item {
  box-sizing: border-box;
  display: flex;
  align-items: center;
  gap: $upload-control-gap;
}
.upload__toggle {
  height: 66px;
  padding-inline: $upload-inset;
  cursor: pointer;
  transition: height 340ms $upload-ease;
  &:active { opacity: 0.82; }
}
.upload__icon, .upload__badge, .upload__chevron, .upload__action {
  display: flex;
  align-items: center;
  justify-content: center;
  flex: none;
}
.upload__icon, .upload__badge {
  width: 34px;
  height: 34px;
}
.upload__badge {
  border-radius: $radius-sm;
  &--breakfast { background: $meal-breakfast-bg; color: $meal-breakfast-fg; }
  &--lunch { background: $meal-lunch-bg; color: $meal-lunch-fg; }
  &--dinner { background: $meal-dinner-bg; color: $meal-dinner-fg; }
  &--snack { background: $meal-snack-bg; color: $meal-snack-fg; }
}
.upload__icon {
  border-radius: $radius-pill;
  background: $upload-icon-bg;
  color: $upload-accent;
  transition: width $dur-slide $ease-out, height $dur-slide $ease-out, color $dur-base, background-color $dur-base;
}
.upload__icon, .upload__badge {
  &--diary { background: $upload-diary-bg; color: $upload-diary-ink; }
  &--avatar { background: $meal-dinner-bg; color: $meal-dinner-fg; }
  &--food { background: $meal-breakfast-bg; color: $meal-breakfast-fg; }
  &--ai { background: $upload-ai-bg; color: $upload-ai-ink; }
}
.upload__chevron {
  color: $upload-muted;
  transform: rotate(180deg);
  transition: transform 330ms $upload-ease;
}
.upload__body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: $upload-row-gap;
}
.upload__line {
  display: flex;
  align-items: baseline;
  white-space: nowrap;
  gap: $upload-row-gap;
  color: $upload-ink;
}
.upload__date, .upload__count, .upload__note {
  color: $upload-muted;
  font-size: 12px;
}
.upload__value, .upload__note { margin-left: auto; }
.upload__value { color: $upload-accent; }
.upload__track {
  height: 5px;
  border-radius: $radius-pill;
  background: $upload-track;
  overflow: hidden;
}
.upload__fill {
  height: 100%;
  border-radius: inherit;
  background: $ring-kcal;
  transform-origin: left;
}
.upload__scan {
  height: 100%;
  width: 60%;
  background: $upload-scan;
  animation: scan 1.45s ease-in-out infinite;
}
@keyframes scan {
  from { transform: translateX(-100%); }
  to { transform: translateX(167%); }
}
.upload__details {
  display: flex;
  justify-content: center;
  overflow: hidden;
  transition: height 380ms $upload-ease, opacity $dur-base $ease-out 65ms, transform 320ms $ease-out 45ms;
}
.upload__list {
  flex: none;
  box-sizing: border-box;
  align-self: flex-start;
  width: $upload-width;
  max-height: min(38vh, 310px);
  padding: 0 $upload-inset $upload-bottom;
  overflow-y: auto;
  overscroll-behavior: contain;
  scrollbar-width: thin;
  scrollbar-color: $upload-track transparent;
}
.upload__item {
  min-height: 56px;
  border-top: 1px solid $upload-divider;
  font-size: 13px;
  font-weight: $weight-regular;
  color: $upload-muted;
  .upload__value { color: $app-ink-2; }
  .upload__track { height: 3px; }
  .upload__error { padding-bottom: $upload-row-gap; font-weight: $weight-regular; }
}
.upload__action {
  min-height: 44px;
  min-width: 40px;
  cursor: pointer;
  @include press(dim);
}
.upload__retry { color: $upload-accent; font-weight: $weight-bold; }
.upload__error { color: $app-danger; overflow-wrap: anywhere; }
.upload__toggle:focus-visible, .upload__action:focus-visible {
  outline: 2px solid $upload-accent;
  outline-offset: -3px;
  border-radius: inherit;
}

.upload--mini {
  width: $upload-mini-width;
  &.upload--wide { width: $upload-mini-wide; }
  transition-duration: 320ms;
  .upload__toggle { height: 52px; font-size: 13px; }
  .upload__icon { width: 26px; height: 26px; }
  .upload__chevron { transform: rotate(0deg); }
  .upload__details {
    opacity: 0;
    transform: translateY(-8px);
    pointer-events: none;
    transition: height 285ms $upload-ease, opacity 115ms $ease-out, transform $dur-leave $ease-out;
  }
}
.upload--done {
  .upload__toggle { cursor: default; }
  .upload__icon, .upload__value { color: $upload-success; }
  .upload__icon { background: $meal-weight-bg; }
  .upload__fill { background: $upload-success; }
}
.upload-float-enter-active { transition: transform 360ms $upload-ease, opacity $dur-fast $ease-out; }
.upload-float-leave-active {
  transition: transform $dur-base $ease-in, opacity $dur-leave $ease-in;
  pointer-events: none;
}
.upload-float-enter-from, .upload-float-leave-to {
  transform: translate(-50%, -10px) scale(0.92);
  opacity: 0;
}
@media (prefers-reduced-motion: reduce) {
  .upload__scan { animation: none; width: 100%; }
  .upload, .upload__toggle, .upload__icon, .upload__chevron, .upload .upload__details {
    transition: opacity 100ms linear;
  }
  .upload-float-enter-from, .upload-float-leave-to { transform: translateX(-50%); }
}
</style>
