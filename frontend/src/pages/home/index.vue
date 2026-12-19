<script setup lang="ts">
import {computed, nextTick, onBeforeUnmount, onMounted, ref, watch} from 'vue'
import {onHide, onPullDownRefresh, onShow} from '@dcloudio/uni-app'
import FtIcon, { type FtIconName } from '@/components/FtIcon.vue'
import FtNutrientBars from '@/components/FtNutrientBars.vue'
import MealSheet from '@/components/MealSheet.vue'
import { onMealPhotosSaved } from '@/utils/upload-queue'
import EatCountBar from '@/components/EatCountBar.vue'
import WhatsNewSheet from '@/components/WhatsNewSheet.vue'
import HomeOverview from '@/components/HomeOverview.vue'
import { getBodyOverview, type BodyOverview } from '@/api/body'
import { getHomeStyle, weekDates } from '@/utils/home-overview'
import { getWeightUnit } from '@/utils/weight'
import {useScheduleStore} from '@/stores/schedule'
import {useDietStore} from '@/stores/diet'
import {addWater, type DayOverview, getDay, type MealKey} from '@/api/nutrition'
import {getMonthSummary, getWorkout, listWorkouts, type WorkoutListItem} from '@/api/workout'
import {clearAll} from '@/api/cache'
import {buildNutrientBars} from '@/utils/diet'
import {formatDateLabel, formatLoad, formatThousands, todayKey as localDate} from '@/utils/format'
import {ensureLogin} from '@/utils/guard'
import {openEatCount} from '@/utils/eatCount'
import FtTabPage from '@/components/FtTabPage.vue'
import { useTabPage } from '@/utils/tab-page'

// 切页入场与底栏接线（ADR 0038／0040）：onShow 里登录守卫之后调 tab.enter()
const tab = useTabPage('home')

// 页头：大标题是日期，上标是「周几 · 今天的安排」
const todayKey = ref(localDate())
const todayDate = computed(() => formatDateLabel(todayKey.value + 'T00:00:00'))
const todayWeek = computed(() => '周' + '日一二三四五六'[new Date(todayKey.value).getUTCDay()])
const overview = ref(getHomeStyle() === 'overview')
const weightUnit = ref(getWeightUnit())
const body = ref<BodyOverview | null>(null)
const weekWorkouts = ref<WorkoutListItem[]>([])

// 饮食记录（真数据：今日概览 → 大卡/四环/快捷；数字区点开「饮食」页）
const dietStore = useDietStore()
const dietDay = ref<DayOverview | null>(null)
// 入口各占一个色相：浅色底 ＋ 同色系图标（$meal-* token，ADR 0041）。
// 一页六格、左右滑动换页（ADR 0061 修订）：第一页是三餐／加餐／饮水／体重，第二页是边吃边数（ADR 0067）和排便；
// 长按四个餐次入口＝进那一餐的边吃边数
type Shortcut = { key: string; label: string; icon: FtIconName }
const shortcutPages: Shortcut[][] = [
  [
    {key: 'breakfast', label: '早餐', icon: 'breakfast'},
    {key: 'lunch', label: '午餐', icon: 'lunch'},
    {key: 'dinner', label: '晚餐', icon: 'dinner'},
    {key: 'snack', label: '加餐', icon: 'snack'},
    {key: 'water', label: '饮水', icon: 'water'},
    {key: 'weight', label: '记体重', icon: 'weight'}
  ],
  [
    {key: 'count', label: '边吃边数', icon: 'tally'},
    {key: 'bowel', label: '排便', icon: 'bowel'}
  ]
]
const shortcutPage = ref(0)

function onShortcutSwipe(e: { detail: { current: number } }) {
  shortcutPage.value = e.detail.current
}
const sheetMeal = ref<MealKey | null>(null)

onMealPhotosSaved(date => {
  if (date === todayKey.value) void refreshDiet()
})

async function refreshDiet() {
  try {
    dietDay.value = await getDay(todayKey.value)
    void dietStore.load(false)
  } catch {
    // request 层已统一提示
  }
}

const dietKcal = computed(() => Math.round(Number(dietDay.value?.totals.kcal ?? 0)))
const dietTarget = computed(() => {
  const t = dietDay.value?.targets.kcal
  return t == null || Number(t) <= 0 ? null : Math.round(Number(t))
})
/** 卡头右侧：离目标还差多少／超了多少；没设目标就不说 */
const dietGapText = computed(() => {
  const t = dietTarget.value
  if (t == null) return ''
  const gap = t - dietKcal.value
  return gap >= 0 ? `还差 ${formatThousands(gap)} 大卡` : `超出 ${formatThousands(-gap)} 大卡`
})
const dietRatio = computed(() =>
  dietTarget.value == null ? 0 : Math.min(1, dietKcal.value / dietTarget.value)
)
const dietBars = computed(() => buildNutrientBars(dietDay.value))

function goDiet() {
  uni.navigateTo({url: '/pages/diet/index'})
}

/** 长按餐次入口：进那一餐的边吃边数；长按之后松手的那一下 click 不再开记一餐弹层。 */
let longPressed = false
function onShortcutLongPress(key: string) {
  if (!MEAL_KEYS.includes(key as MealKey)) return
  longPressed = true
  setTimeout(() => (longPressed = false), 600)
  openEatCount(key as MealKey)
}
const MEAL_KEYS: MealKey[] = ['breakfast', 'lunch', 'dinner', 'snack']

function onDietShortcut(key: string) {
  if (longPressed) return
  if (key === 'water') {
    void bumpWater()
  } else if (key === 'weight') {
    uni.navigateTo({url: '/pages/body/index?record=1'})
  } else if (key === 'bowel') {
    uni.navigateTo({url: '/pages/bowel/index'})
  } else if (key === 'count') {
    openEatCount(null)
  } else {
    sheetMeal.value = key as MealKey
  }
}

async function bumpWater() {
  const step = dietStore.settings?.waterStepMl ?? 250
  try {
    const ml = await addWater(todayKey.value, step)
    if (dietDay.value) dietDay.value.water = {...dietDay.value.water, ml}
    uni.showToast({title: `饮水 +${step} ml`, icon: 'none', duration: 800})
  } catch {
    // request 层已统一提示
  }
}

// ── 上次训练：显示各动作最后一组，PR 标记属于整个动作。──
type LastRow = { name: string; value: string; pr: boolean }
const lastWorkout = ref<{
  title: string
  date: string
  rows: LastRow[]
  footer: string
} | null>(null)
const lastLoaded = ref(false)

/** 爬楼块的行值＝该块各组层数合计；一层都没登记（历史数据）时返回 null，页面显示「—」。 */
function totalFloorsOf(sets: { floors?: number | null }[]): number | null {
  let seen = false
  let sum = 0
  for (const s of sets) {
    if (s.floors != null) {
      seen = true
      sum += s.floors
    }
  }
  return seen ? sum : null
}

// 与上次训练共用首屏。按时间倒序翻到周一，不按月份截断跨月周。
async function loadWeek(first: WorkoutListItem[], date: string, limit: number) {
  const start = weekDates(date)[0].date
  const rows = [...first]
  let page = first
  while (page.length === limit && page[limit - 1].createdAt.slice(0, 10) >= start) {
    page = await listWorkouts(limit, rows.length)
    rows.push(...page)
  }
  if (todayKey.value === date) weekWorkouts.value = rows.filter(r => r.createdAt.slice(0, 10) >= start)
}

async function refreshLastWorkout() {
  try {
    const limit = overview.value ? 20 : 1
    const list = await listWorkouts(limit)
    if (overview.value) void loadWeek(list, todayKey.value, limit).catch(() => { /* 请求层已提示 */ })
    if (list.length === 0) {
      lastWorkout.value = null
      lastLoaded.value = true
      return
    }
    const summary = list[0]
    const detail = await getWorkout(summary.id)
    lastWorkout.value = {
      title: `上次训练 · ${summary.title}`,
      date: formatDateLabel(summary.createdAt),
      rows: detail.blocks.map((b) => {
        const lastSet = b.sets[b.sets.length - 1]
        // 爬楼（ADR 0025／0031）：一行给整块总层数——层数没有「最后一组有意义」这回事；
        // 力量动作仍读最后一组，那是看渐进超负荷的依据。
        const floors = b.metric === 'floors' ? totalFloorsOf(b.sets) : null
        return {
          name: b.name,
          value:
              b.metric === 'floors'
                  ? floors != null
                      ? `${formatThousands(floors)} 层`
                      : '—'
                  : lastSet
                      ? formatLoad(lastSet.weight, lastSet.reps)
                      : '—',
          pr: b.sets.some((s) => s.pr)
        }
      }),
      // 底部口径（2026-10-19 拍定）：消耗（手填，未填写「—」）＋ 时长，不再给总容量
      footer: `消耗 ${summary.calories != null ? `${summary.calories} 大卡` : '—'} · ${Math.max(
          1,
          Math.round(summary.durationSec / 60)
      )} 分钟`
    }
    lastLoaded.value = true
  } catch {
    // request 层已统一提示
  }
}

// ── 上次训练卡片的折叠（2026-11-23）──
// 按屏幕实际高度测量，收起时至少保留两行动作，尽量让首页所有卡片都露在底栏上方。
// 最后一行渐隐、正中压一个向下箭头。点卡片原地展开全部，再点收起；不记住——离开首页就恢复收起。
// 本来就放得下的不截、不渐隐，点了也没反应。
const MIN_ROWS = 2
const bodyRef = ref<unknown>(null)
const lastRowsRef = ref<unknown>(null)
/** 收起时动作区的高度（px）；null ＝ 不用收（放得下，或正在量） */
const lastCutH = ref<number | null>(null)
/** 展开后动作区的完整高度（px），给高度过渡一个终点 */
const lastFullH = ref<number | null>(null)
const lastExpanded = ref(false)
const tight = ref(false)
const lastCollapsible = computed(() => lastCutH.value != null)

function elOf(r: unknown): HTMLElement | null {
  const raw = r as { $el?: HTMLElement } | HTMLElement | null
  return ((raw as { $el?: HTMLElement } | null)?.$el ?? raw) as HTMLElement | null
}

/** 先把全部行摆出来，量「整页超出一屏多少」，再从动作区里扣掉这么多 */
async function measureLastRows() {
  if (lastExpanded.value) return
  tight.value = false
  lastCutH.value = null
  if (!lastWorkout.value) return
  await nextTick()
  const rowsEl = elOf(lastRowsRef.value)
  const pageEl = elOf(bodyRef.value)?.parentElement ?? null
  if (!rowsEl || !pageEl || typeof window === 'undefined') return
  let rowsRect = rowsEl.getBoundingClientRect()
  // 页面藏着（切到别的 tab）时量不到，等下次 onShow 再量
  if (rowsRect.height === 0) return
  let overflow = pageEl.getBoundingClientRect().height - window.innerHeight
  if (overflow <= 0.5) return
  const rows = Array.from(rowsEl.children) as HTMLElement[]
  // 只留两行仍放不下时，先收紧上下留白；再小的屏幕允许自然滚动。
  const minimum = rows[Math.min(rows.length, MIN_ROWS) - 1]
  if (overview.value && minimum && minimum.getBoundingClientRect().bottom > rowsRect.bottom - overflow + 0.5) {
    tight.value = true
    await nextTick()
    rowsRect = rowsEl.getBoundingClientRect()
    overflow = pageEl.getBoundingClientRect().height - window.innerHeight
  }
  const room = rowsRect.height - overflow
  let fit = 0
  for (const row of rows) {
    if (row.getBoundingClientRect().bottom - rowsRect.top <= room + 0.5) fit += 1
    else break
  }
  const keep = Math.max(MIN_ROWS, fit)
  if (keep >= rows.length) return
  lastCutH.value = rows[keep - 1].getBoundingClientRect().bottom - rowsRect.top
  lastFullH.value = rowsRect.height
}

function toggleLast() {
  if (!lastCollapsible.value) return
  if (!lastExpanded.value) {
    const rowsEl = elOf(lastRowsRef.value)
    if (rowsEl) lastFullH.value = rowsEl.scrollHeight
  }
  lastExpanded.value = !lastExpanded.value
}

const lastRowsStyle = computed(() => {
  if (lastCutH.value == null) return {}
  const h = lastExpanded.value ? lastFullH.value : lastCutH.value
  return h == null ? {} : { maxHeight: `${h}px` }
})

// 数据回来、「今天吃了」变高变矮，都会改变放得下几行：DOM 更新之后重量
watch([lastWorkout, dietDay, overview, body], () => void measureLastRows(), { flush: 'post' })

function onResize() {
  void measureLastRows()
}
onMounted(() => window.addEventListener('resize', onResize))
onBeforeUnmount(() => window.removeEventListener('resize', onResize))

// ── 统计条（真数据：本周 / 本月训练次数）──
const weekCount = ref(0)
const monthCount = ref(0)

/**
 * 统计条：本周／本月次数走服务端聚合（`/workouts/month-summary` 不传月份＝当月）。
 * ⚠️ 别改回「拉 200 条在前端过滤」——记录超过 200 条后会静默少算（ADR 0023：累计类数字必须走全量聚合）。
 */
async function refreshCounts() {
  try {
    const summary = await getMonthSummary()
    weekCount.value = summary.weekCount
    monthCount.value = summary.count
  } catch {
    // request 层已统一提示
  }
}

// ── 今天的安排（页头一行小字；开练入口与选计划弹层在底栏中间圆钮里，ADR 0041）──
const schedule = useScheduleStore()

function refreshOverview() {
  todayKey.value = localDate()
  overview.value = getHomeStyle() === 'overview'
  if (!overview.value) return
  weightUnit.value = getWeightUnit()
  void getBodyOverview().then(data => { body.value = data }).catch(() => { /* 请求层已提示 */ })
}

onShow(() => {
  if (!ensureLogin()) return
  tab.enter()
  refreshOverview()
  void measureLastRows()
  schedule.load()
  refreshLastWorkout()
  refreshCounts()
  void refreshDiet()
})

/**
 * 下拉刷新＝「就要最新」的逃生门（ADR 0035）：先清掉数据缓存再整套重取。
 * 日常切页不会走这里——命中缓存时干脆不发请求。
 */
onPullDownRefresh(async () => {
  clearAll()
  refreshOverview()
  schedule.load()
  refreshLastWorkout()
  refreshCounts()
  await refreshDiet()
  uni.stopPullDownRefresh()
})

// 离开首页（切 tab、进二级页）就恢复收起，展开不记住
onHide(() => {
  lastExpanded.value = false
})

const todayHint = computed(() => {
  if (schedule.todayPlan) return `今天 · ${schedule.todayPlan.name}`
  if (schedule.isRest) return '今天休息'
  return '今天没有安排'
})

function goDiary() {
  uni.navigateTo({url: '/pages/diary/index'})
}
</script>

<template>
  <FtTabPage :page="tab" class="home">
    <view ref="bodyRef" class="home__body" :class="{ 'home__body--overview': overview, 'is-tight': tight }">
      <!-- 页头：上标＝周几 · 今天的安排，大标题＝日期；右侧胶囊进日记 -->
      <view class="home__head">
        <view class="home__head-main">
          <text class="home__hint">{{ todayWeek }} · {{ todayHint }}</text>
          <text class="home__date">{{ todayDate }}</text>
        </view>
        <view class="home__pill" role="button" @click="goDiary">日记</view>
      </view>

      <EatCountBar />

      <!-- 今天吃了：数字区与条形点开「饮食」页，下面的入口直接记（左右滑换页） -->
      <view class="glass diet">
        <view class="diet__tap" @click="goDiet">
          <view class="diet__head">
            <text class="card-title">今天吃了</text>
            <text v-if="dietGapText" class="diet__gap ft-num">{{ dietGapText }}</text>
          </view>
          <view class="diet__kcal">
            <text class="diet__kcal-num ft-num">{{ formatThousands(dietKcal) }}</text>
            <text class="diet__kcal-unit ft-num">
              / {{ dietTarget == null ? '--' : formatThousands(dietTarget) }} 大卡
            </text>
          </view>
          <view class="diet__bar">
            <view class="diet__bar-fill" :style="{ width: Math.round(dietRatio * 100) + '%' }" />
          </view>
          <FtNutrientBars :bars="dietBars" class="diet__bars" />
        </view>

        <view class="diet__shortcuts">
          <swiper
            class="diet__swiper"
            :current="shortcutPage"
            @change="onShortcutSwipe"
          >
            <swiper-item v-for="(pg, i) in shortcutPages" :key="i">
              <view class="diet__grid">
                <view
                  v-for="s in pg"
                  :key="s.key"
                  class="diet__shortcut"
                  role="button"
                  @click="onDietShortcut(s.key)"
                  @longpress="onShortcutLongPress(s.key)"
                >
                  <view class="diet__ico" :class="'diet__ico--' + s.key">
                    <FtIcon :name="s.icon" :size="22" />
                  </view>
                  <text class="diet__shortcut-label">{{ s.label }}</text>
                </view>
              </view>
            </swiper-item>
          </swiper>
          <!-- 页码点：告诉人「还能往左滑」；点一下也能换页 -->
          <view class="diet__dots">
            <view
              v-for="(_, i) in shortcutPages"
              :key="i"
              class="diet__dot"
              :class="{ 'is-on': i === shortcutPage }"
              role="button"
              :aria-label="`第 ${i + 1} 页入口`"
              @click="shortcutPage = i"
            />
          </view>
        </view>
      </view>

      <HomeOverview v-if="overview" :today="todayKey" :workouts="weekWorkouts"
        :week-count="weekCount" :month-count="monthCount" :body="body" :unit="weightUnit" />

      <!-- 上次训练 -->
      <!-- 动作多时收起到一屏放得下（最后一行渐隐 ＋ 居中箭头），点卡片原地展开／收起 -->
      <view
        v-if="lastWorkout"
        class="glass last"
        :class="{ 'is-collapsible': lastCollapsible }"
        :role="lastCollapsible ? 'button' : undefined"
        :aria-expanded="lastCollapsible ? lastExpanded : undefined"
        @click="toggleLast"
      >
        <view class="last__head">
          <text class="card-title">{{ lastWorkout.title }}</text>
          <text class="last__date ft-num">{{ lastWorkout.date }}</text>
        </view>
        <view class="last__rows-wrap">
          <view
            ref="lastRowsRef"
            class="last__rows"
            :class="{ 'is-cut': lastCollapsible && !lastExpanded }"
            :style="lastRowsStyle"
          >
            <view v-for="(row, i) in lastWorkout.rows" :key="i" class="last__row">
              <text class="last__name">{{ row.name }}</text>
              <text v-if="overview && row.pr" class="last__pr" aria-label="本次刷新个人纪录">PR</text>
              <text class="last__value ft-num">{{ row.value }}</text>
            </view>
          </view>
          <view v-if="lastCollapsible && !lastExpanded" class="last__more" aria-hidden="true">
            <FtIcon name="chevron-down" :size="18" :stroke="2" />
          </view>
        </view>
        <view v-if="lastCollapsible && lastExpanded" class="last__less" aria-hidden="true">
          <FtIcon name="chevron-up" :size="18" :stroke="2" />
        </view>
        <view class="last__foot ft-num">{{ lastWorkout.footer }}</view>
      </view>

      <view v-else-if="lastLoaded" class="glass last">
        <text class="card-title">上次训练</text>
        <text class="last__none">还没有训练记录。点底栏中间的按钮，从今天开始。</text>
      </view>

      <view v-if="!overview" class="strip">
        <view class="glass strip__item">
          <text class="strip__label">本周</text>
          <text class="strip__num ft-num">{{ weekCount }}</text>
          <text class="strip__label">次</text>
        </view>
        <view class="glass strip__item">
          <text class="strip__label">本月</text>
          <text class="strip__num ft-num">{{ monthCount }}</text>
          <text class="strip__label">次</text>
        </view>
      </view>
    </view>

    <!-- 自动更新后第一次打开：这次更新了什么（ADR 0068） -->
    <WhatsNewSheet />

    <!-- 饮食记录弹层 -->
    <Transition name="ft-sheet">
      <MealSheet
          v-if="sheetMeal"
          :date="todayKey"
          :meal="sheetMeal"
          @close="sheetMeal = null"
          @changed="refreshDiet"
      />
    </Transition>
  </FtTabPage>
</template>

<style lang="scss" scoped>
.home__body {
  display: flex;
  flex-direction: column;
  gap: 28rpx;
  padding: calc(40rpx + #{$safe-top}) 40rpx 0;
}

.glass {
  @include glass-card;
}

.card-title {
  @include card-title;
}

/* ── 页头 ── */
.home__head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16rpx;
  padding: 12rpx 8rpx 4rpx;
}

.home__head-main {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.home__hint {
  font-size: $text-base;
  color: $app-ink-muted;
}

.home__date {
  font-family: $font-num;
  font-size: $text-hero;
  font-weight: $weight-heavy;
  letter-spacing: -0.02em;
  line-height: 1.2;
  color: $app-ink;
}

.home__pill {
  @include glass;
  flex-shrink: 0;
  padding: 16rpx 28rpx;
  border: 1rpx solid $glass-edge;
  border-radius: $radius-pill;
  box-shadow: $shadow-sm;
  font-size: $text-base;
  font-weight: $weight-bold;
  color: $app-ink-2;
  @include press(dim);
}

/* ── 今天吃了 ── */
.diet {
  padding: 36rpx 36rpx 32rpx;
}

.diet__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.diet__gap {
  font-size: $text-sm;
  color: $app-ink-muted;
}

.diet__kcal {
  display: flex;
  align-items: baseline;
  gap: 12rpx;
  margin-top: 12rpx;
}

.diet__kcal-num {
  font-size: $text-display;
  font-weight: $weight-heavy;
  letter-spacing: -0.03em;
  line-height: 1.05;
  color: $app-ink;
}

.diet__kcal-unit {
  font-size: $text-md;
  color: $app-ink-muted;
}

.diet__bar {
  height: 20rpx;
  margin-top: 20rpx;
  border-radius: $radius-pill;
  background: $app-surface-2;
  overflow: hidden;
}

.diet__bar-fill {
  height: 100%;
  border-radius: $radius-pill;
  background: $ring-kcal;
}

.diet__bars {
  margin-top: 24rpx;
}

.diet__shortcuts {
  margin-top: 28rpx;
  padding-top: 24rpx;
  border-top: 1rpx solid $app-line-soft;
}

/* swiper 要写死高度：一格＝图标块 88 ＋ 间距 12 ＋ 一行小字 */
.diet__swiper {
  height: 148rpx;
}

.diet__grid {
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
}

.diet__dots {
  display: flex;
  justify-content: center;
  gap: 12rpx;
  padding-top: 12rpx;
}

.diet__dot {
  width: 12rpx;
  height: 12rpx;
  border-radius: $radius-pill;
  background: $app-line;
  transition: width $dur-fast $ease-out, background-color $dur-fast $ease-out;

  &.is-on {
    width: 28rpx;
    background: $app-ink-muted;
  }
}

.diet__shortcut {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12rpx;
}

/* 按的是整格、缩的是图标块：press(shrink) 的同一套数值，只是作用在子元素上 */
.diet__shortcut:active .diet__ico {
  transform: scale(0.96);
  transition-duration: 0s;
}

.diet__ico {
  width: 88rpx;
  height: 88rpx;
  border-radius: $radius-md;
  display: flex;
  align-items: center;
  justify-content: center;
  transition: transform $dur-fast $ease-out;
}

.diet__ico--breakfast {
  background: $meal-breakfast-bg;
  color: $meal-breakfast-fg;
}

.diet__ico--lunch {
  background: $meal-lunch-bg;
  color: $meal-lunch-fg;
}

.diet__ico--dinner {
  background: $meal-dinner-bg;
  color: $meal-dinner-fg;
}

.diet__ico--snack {
  background: $meal-snack-bg;
  color: $meal-snack-fg;
}

.diet__ico--water {
  background: $meal-water-bg;
  color: $meal-water-fg;
}

.diet__ico--weight {
  background: $meal-weight-bg;
  color: $meal-weight-fg;
}

.diet__ico--bowel {
  background: $meal-bowel-bg;
  color: $meal-bowel-fg;
}

.diet__ico--count {
  background: $meal-count-bg;
  color: $meal-count-fg;
}

.diet__shortcut-label {
  font-size: $text-sm;
  color: $app-ink-2;
}

/* ── 上次训练 ── */
.last {
  padding: 32rpx 36rpx 28rpx;
}

.last__head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16rpx;
  padding-bottom: 8rpx;
}

.last__date {
  flex-shrink: 0;
  font-size: $text-sm;
  color: $app-ink-muted;
}

.last__row {
  display: flex;
  align-items: center;
  gap: 16rpx;
  padding: 18rpx 0;
}

.last__row + .last__row {
  border-top: 1rpx solid $app-line-soft;
}

.last__name {
  flex: 1;
  min-width: 0;
  font-size: $text-md;
  color: $app-ink;
}

.home__body--overview .last__name {
  flex: 0 1 auto;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.home__body--overview .last__value { margin-left: auto; flex: none; }
.last__pr {
  flex: none;
  padding: $home-pr-padding;
  border-radius: $radius-pill;
  background: $meal-lunch-bg;
  font-size: $text-xs;
  font-weight: $weight-bold;
  color: $home-pr-ink;
}

.last__value {
  font-size: $text-md;
  color: $app-ink;
}

/* 动作区：收起时限高 ＋ 底部渐隐，展开时把高度过渡到完整高度 */
.last__rows-wrap {
  position: relative;
}

.last__rows {
  overflow: hidden;
  transition: max-height $dur-slide $ease-out;
}

/* 最后一行往下淡到透明：卡片的玻璃底和圆角不动，看得出「下面还有」 */
.last__rows.is-cut {
  -webkit-mask-image: linear-gradient(180deg, $mask-keep calc(100% - 72rpx), transparent);
  mask-image: linear-gradient(180deg, $mask-keep calc(100% - 72rpx), transparent);
}

/* 居中箭头压在渐隐的那一行上，不额外占高度 */
.last__more {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 4rpx;
  display: flex;
  justify-content: center;
  color: $app-ink-muted;
  pointer-events: none;
}

.last__less {
  display: flex;
  justify-content: center;
  padding: 8rpx 0 4rpx;
  border-top: 1rpx solid $app-line-soft;
  color: $app-ink-muted;
}

@media (prefers-reduced-motion: reduce) {
  .last__rows {
    transition: none;
  }
}

.last__foot {
  padding-top: 8rpx;
  font-size: $text-sm;
  color: $app-ink-muted;
}

.last__none {
  display: block;
  padding-top: 12rpx;
  font-size: $text-sm;
  line-height: 1.6;
  color: $app-ink-muted;
}

/* ── 本周 / 本月 ── */
.home__body--overview {
  gap: $home-gap;
  padding-top: calc(#{$safe-top} + #{$home-top});
  .diet, .last { padding-block: $home-card-y; }
  .diet__shortcuts { margin-top: $home-gap; padding-top: $home-row-y; }
  .last__row { padding-block: $home-row-y; }
  .last__head .card-title { min-width: 0; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
}
.home__body--overview.is-tight {
  padding-top: calc(#{$safe-top} + #{$home-row-y});
  gap: $home-row-y;
  .diet, .last { padding-block: $home-compact-y; }
  .diet__bar, .diet__bars, .diet__shortcuts, .diet__kcal { margin-top: $home-detail-gap; }
  .last__row { padding-block: $home-detail-gap; }
  .home__head { padding-block: 0; }
}

.strip {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 20rpx;
}

.strip__item {
  display: flex;
  align-items: baseline;
  gap: 12rpx;
  padding: 24rpx 32rpx;
}

.strip__label {
  font-size: $text-sm;
  color: $app-ink-muted;
}

.strip__num {
  font-size: 52rpx;
  font-weight: $weight-heavy;
  color: $app-ink;
}

@media (prefers-reduced-motion: reduce) {
  .diet__ico {
    transition: none;
  }
}
</style>
