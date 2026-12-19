<script setup lang="ts">
import { computed, ref } from 'vue'
import { onReachBottom, onShow } from '@dcloudio/uni-app'
import { listAlbum, type MealKey } from '@/api/nutrition'
import { listDiaryAlbum } from '@/api/diary'
import { deleteDiaryPhoto, deletePhoto, fetchDiaryPhoto, fetchMealPhoto } from '@/utils/photo'
import PhotoDetailsSheet from '@/components/PhotoDetailsSheet.vue'
import PhotoViewer from '@/components/PhotoViewer.vue'
import MotionBadge from '@/components/MotionBadge.vue'
import type { MotionDetails } from '@/utils/useMotion'
import FtEmpty from '@/components/FtEmpty.vue'
import FtPageHeader from '@/components/FtPageHeader.vue'
import { ensureLogin } from '@/utils/guard'
import { ask, TRASH_HINT } from '@/utils/confirm'

// ── 相册（ADR 0014）：全部照片按日期倒序的网格（每行 3 张、日期分组、触底加载）──
//    分「餐照」「日记」两栏（ADR 0044）：两者共用配额，都要能在这里看和清理。
//    列表只加载**缩略图**；点开看大图时才按需拉原图（走 PhotoViewer，可左右翻、可就地删）。
//    ⚠️ 图片地址归 utils/photo-cache.ts 的 LRU 所有（ADR 0035）：这里不 revoke，删图走 invalidatePhoto。

const PAGE_SIZE = 60

const MEAL_LABEL: Record<MealKey, string> = {
  breakfast: '早餐',
  lunch: '午餐',
  dinner: '晚餐',
  snack: '加餐'
}

type AlbumTab = 'meal' | 'diary'

const TABS: { key: AlbumTab; label: string }[] = [
  { key: 'meal', label: '餐照' },
  { key: 'diary', label: '日记' }
]

/** 一张照片；meal 为空的是日记图片（按上传日期分组）。 */
interface AlbumRow {
  motion?: boolean
  id: number
  date: string
  meal?: MealKey
}

const tab = ref<AlbumTab>('meal')
const rows = ref<AlbumRow[]>([])
const loading = ref(false)
const loadingMore = ref(false)
const finished = ref(false)

/** 缩略图地址：key 见 keyOf；'' ＝ 取不到（不反复重试）。 */
const thumbs = ref<Record<string, string>>({})

/** 看大图：urls 与 rows 一一对应，未加载的位置为 null。 */
const detailsOpen = ref(false)
const motion = ref<MotionDetails>()
const viewer = ref({ show: false, index: 0, urls: [] as (string | null)[] })

const currentPhoto = computed(() => rows.value[viewer.value.index])

onShow(() => {
  if (!ensureLogin() || viewer.value.show) return
  void reload()
})

function switchTab(t: AlbumTab) {
  if (tab.value === t) return
  tab.value = t
  rows.value = []
  void reload()
}

async function fetchPage(offset: number): Promise<AlbumRow[]> {
  if (tab.value === 'meal') {
    const list = await listAlbum(offset, PAGE_SIZE)
    return list.map((r) => ({ id: r.id, date: r.logDate, meal: r.meal, motion: r.motion }))
  }
  const list = await listDiaryAlbum(offset, PAGE_SIZE)
  return list.map((r) => ({ id: r.id, date: r.createdAt.slice(0, 10), motion: r.motion }))
}

function keyOf(r: AlbumRow) {
  return `${r.meal ? 'meal' : 'diary'}|${r.id}`
}

/** 只清本地索引，不释放地址——地址仍归照片缓存，下次进页还能直接命中。 */
function clearThumbs() {
  thumbs.value = {}
}

async function reload() {
  // 请求回来时可能已经切到另一栏：丢弃，不能把餐照塞进日记栏
  const current = tab.value
  loading.value = true
  finished.value = false
  clearThumbs()
  try {
    const list = await fetchPage(0)
    if (current !== tab.value) return
    rows.value = list
    finished.value = list.length < PAGE_SIZE
    loadThumbs()
  } catch {
    // request 层已统一提示
  } finally {
    if (current === tab.value) loading.value = false
  }
}

async function loadMore() {
  if (loading.value || loadingMore.value || finished.value) return
  const current = tab.value
  loadingMore.value = true
  try {
    const more = await fetchPage(rows.value.length)
    if (current !== tab.value) return
    rows.value = rows.value.concat(more)
    finished.value = more.length < PAGE_SIZE
    loadThumbs()
  } catch {
    // request 层已统一提示
  } finally {
    loadingMore.value = false
  }
}

onReachBottom(() => void loadMore())

/** 补齐还没取过的缩略图（用一个空串占位，避免同一张被并发取两次）。 */
function loadThumbs() {
  for (const r of rows.value) {
    const k = keyOf(r)
    if (thumbs.value[k] !== undefined) continue
    thumbs.value[k] = ''
    const fetched = r.meal ? fetchMealPhoto(r.id, true) : fetchDiaryPhoto(r.id, true)
    void fetched.then((d) => {
      thumbs.value[k] = d.url ?? ''
    })
  }
}

/** 按日期分组（Map 保持插入顺序＝日期倒序）。 */
const groups = computed(() => {
  const map = new Map<string, AlbumRow[]>()
  for (const r of rows.value) {
    const arr = map.get(r.date)
    if (arr) arr.push(r)
    else map.set(r.date, [r])
  }
  return [...map.entries()].map(([date, items]) => ({ date, items }))
})

// ── 看大图 ──

function openViewer(r: AlbumRow) {
  const i = rows.value.findIndex((x) => x.id === r.id)
  if (i < 0) return
  viewer.value = { show: true, index: i, urls: rows.value.map(() => null) }
  void loadOriginal(i)
}

/** 按需拉当前这张的原图（列表态的 url 为空，取到后填进对应位置）。 */
async function loadOriginal(i: number) {
  const r = rows.value[i]
  const current = viewer.value
  if (!r || !current.show) return
  const { url } = r.meal ? await fetchMealPhoto(r.id, false) : await fetchDiaryPhoto(r.id, false)
  if (viewer.value === current && current.show && current.index === i) current.urls[i] = url
}

function onViewerChange(i: number) {
  // 大图可能已被缓存淘汰，返回上一张时重新按 key 取有效地址。
  viewer.value.urls[viewer.value.index] = null
  viewer.value.index = i
  void loadOriginal(i)
}

function closeViewer() {
  detailsOpen.value = false
  viewer.value.show = false
  viewer.value.urls = []
}

const viewerCaption = computed(() => {
  const r = rows.value[viewer.value.index]
  if (!r) return ''
  return r.meal ? `${r.date} · ${MEAL_LABEL[r.meal]}` : `${r.date} · 日记`
})

/** 就地删除当前这张（二次确认，进回收站；饮食条目和日记正文都不受影响）。 */
function removeCurrent() {
  const r = rows.value[viewer.value.index]
  if (!r) return
  void ask({
    title: '删除这张照片？',
    content: r.meal
      ? `这一餐的饮食条目不受影响。${TRASH_HINT}`
      : `用到它的日记会显示「图片已删除」，恢复后回到原位。${TRASH_HINT}`,
    confirmText: '删除',
    danger: true
  }).then(async (confirm) => {
    if (!confirm) return
    const ok = r.meal ? await deletePhoto(r.id) : await deleteDiaryPhoto(r.id)
    if (!ok) return
    const k = keyOf(r)
    delete thumbs.value[k]
    rows.value = rows.value.filter((x) => x.id !== r.id)
    closeViewer()
    uni.showToast({ title: '已删除', icon: 'none' })
  })
}

/** 分组标题：今年的只写「10月21日 周二」，往年的带上年份。 */
function dateText(iso: string): string {
  const [y, m, d] = iso.split('-').map(Number)
  const week = '日一二三四五六'[new Date(y, m - 1, d).getDay()]
  const head = y === new Date().getFullYear() ? '' : `${y}年`
  return `${head}${m}月${d}日 周${week}`
}
</script>

<template>
  <view class="album">
    <view class="album__body">
      <FtPageHeader title="照片" back>
        <template #right>
          <view class="seg" role="tablist">
            <view
              v-for="t in TABS"
              :key="t.key"
              class="seg__item"
              :class="{ 'seg__item--on': tab === t.key }"
              role="tab"
              :aria-selected="tab === t.key"
              @click="switchTab(t.key)"
            >
              {{ t.label }}
            </view>
          </view>
        </template>
      </FtPageHeader>

      <view v-if="loading" class="album__hint">加载中…</view>

      <template v-else>
        <view v-for="g in groups" :key="g.date" class="glass grp">
          <text class="grp__date ft-num">{{ dateText(g.date) }}</text>
          <view class="grid">
            <view v-for="r in g.items" :key="r.id" class="cell" role="button" @click="openViewer(r)">
              <image v-if="thumbs[keyOf(r)]" class="cell__img" :src="thumbs[keyOf(r)]" mode="aspectFill" />
              <MotionBadge v-if="r.motion" />
              <text v-if="r.meal" class="cell__tag" :class="'cell__tag--' + r.meal">{{ MEAL_LABEL[r.meal] }}</text>
            </view>
          </view>
        </view>

        <view v-if="rows.length === 0" class="glass">
          <FtEmpty v-if="tab === 'meal'" title="还没有照片" sub="记录一餐时拍一张，就会出现在这里。" />
          <FtEmpty v-else title="还没有日记图片" sub="写日记时插一张图，就会出现在这里。" />
        </view>
        <view v-else-if="loadingMore" class="album__hint">加载中…</view>
        <view v-else-if="finished" class="album__hint ft-num">共 {{ rows.length }} 张</view>
      </template>
    </view>

    <Transition name="ft-sheet">
      <PhotoViewer
        v-if="viewer.show"
        :urls="viewer.urls"
        :index="viewer.index"
        :caption="viewerCaption"
        @close="closeViewer"
        @change="onViewerChange"
        @motion="motion = $event"
        :obscured="detailsOpen"
      >
        <view class="vw-action" role="button" @click="detailsOpen = true">详情</view>
        <view class="vw-action" role="button" @click="removeCurrent">删除</view>
      </PhotoViewer>
    </Transition>
    <Transition name="ft-sheet">
      <PhotoDetailsSheet
        v-if="detailsOpen && currentPhoto"
        :key="keyOf(currentPhoto)"
        :kind="currentPhoto.meal ? 'diet' : 'diary'"
        :id="currentPhoto.id"
        :url="viewer.urls[viewer.index]"
        :motion="motion"
        @close="detailsOpen = false"
      />
    </Transition>
  </view>
</template>

<style lang="scss" scoped>
.album__body {
  display: flex;
  flex-direction: column;
  gap: 24rpx;
  padding: 28rpx 40rpx calc(64rpx + env(safe-area-inset-bottom));
}

.glass {
  @include glass-card;
}

.seg {
  @include seg-track;
  display: flex;
  flex-shrink: 0;
  margin-bottom: 8rpx;
}

.seg__item {
  @include seg-item;
  text-align: center;
}

.seg__item--on {
  @include seg-item-on;
}

.album__hint {
  padding: 16rpx 0;
  text-align: center;
  font-size: $text-sm;
  color: $app-ink-muted;
}

/* ── 日期分组：一天一张玻璃卡 ── */
.grp {
  padding: 24rpx;
}

.grp__date {
  display: block;
  padding: 0 8rpx 16rpx;
  font-size: $text-md;
  color: $app-ink;
}

.grid {
  display: flex;
  flex-wrap: wrap;
  gap: 12rpx;
}

.cell {
  position: relative;
  width: calc((100% - 24rpx) / 3);
  aspect-ratio: 1;
  border-radius: $radius-sm;
  overflow: hidden;
  background: $app-surface-2;
  @include press(dim);
}

.cell__img {
  width: 100%;
  height: 100%;
}

/* 角标：餐次，用各餐自己的颜色（与首页、饮食页的餐次图标同一套） */
.cell__tag {
  position: absolute;
  left: 8rpx;
  bottom: 8rpx;
  padding: 2rpx 12rpx;
  border-radius: $radius-pill;
  font-size: $text-xs;
  line-height: 1.6;
}

.cell__tag--breakfast {
  background: $meal-breakfast-bg;
  color: $meal-breakfast-fg;
}

.cell__tag--lunch {
  background: $meal-lunch-bg;
  color: $meal-lunch-fg;
}

.cell__tag--dinner {
  background: $meal-dinner-bg;
  color: $meal-dinner-fg;
}

.cell__tag--snack {
  background: $meal-snack-bg;
  color: $meal-snack-fg;
}

/* 看图浮层操作与说明胶囊并排 */
.vw-action {
  flex-shrink: 0;
  height: 80rpx;
  padding: 0 24rpx;
  display: flex;
  align-items: center;
  border-radius: $radius-pill;
  background: $viewer-scrim;
  font-size: $text-base;
  font-weight: $weight-bold;
  color: $viewer-ink;
  @include press(dim);
}

</style>
