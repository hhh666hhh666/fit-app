<script setup lang="ts">
import { computed, ref } from 'vue'
import type { WorkoutListItem } from '@/api/workout'
import type { BodyOverview } from '@/api/body'
import { weekDates, weightTrend } from '@/utils/home-overview'
import { formatTimeLabel } from '@/utils/format'
import { formatWeight, weightUnitShort, type WeightUnit } from '@/utils/weight'
import FtSheet from './FtSheet.vue'
import FtIcon from './FtIcon.vue'

const props = defineProps<{
  today: string
  workouts: WorkoutListItem[]
  weekCount: number
  monthCount: number
  body: BodyOverview | null
  unit: WeightUnit
}>()

const calendar = ref(false)
const days = computed(() => weekDates(props.today).map(day => ({
  ...day, rows: props.workouts.filter(w => w.createdAt.slice(0, 10) === day.date)
})))
const trend = computed(() => weightTrend(props.body?.weightSeries ?? [], props.today))
const unitLabel = computed(() => weightUnitShort(props.unit))
const comparison = computed(() => {
  const diff = trend.value.diff
  if (diff === null) return ''
  const change = formatWeight(Math.abs(diff), props.unit)
  return Number(change) === 0 ? '周均持平' : `周均 ${diff > 0 ? '↑' : '↓'} ${change} ${unitLabel.value}`
})

function openBody() {
  uni.navigateTo({ url: '/pages/body/index' + (props.body && !props.body.latest ? '?record=1' : '') })
}

function openWorkout(id: number) {
  calendar.value = false
  uni.navigateTo({ url: `/pages/detail/index?id=${id}` })
}
</script>

<template>
  <view class="overview">
    <view class="tile" role="button" tabindex="0" aria-label="查看本周训练日历"
      @click="calendar = true" @keydown.enter.prevent="calendar = true">
      <view class="tile__head">
        <text>本周训练</text>
        <text class="tile__hint">本月 {{ monthCount }} 次</text>
      </view>
      <view class="tile__metric"><text class="tile__num ft-num">{{ weekCount }}</text> 次</view>
      <view class="week">
        <view v-for="day in days" :key="day.date" class="week__day">
          <view class="week__dot" :class="{ trained: day.rows.length, today: day.date === today }" />
          <text>{{ day.label }}</text>
        </view>
      </view>
    </view>

    <view class="tile" role="button" tabindex="0" @click="openBody" @keydown.enter.prevent="openBody">
      <view class="tile__head">
        <text>最新体重</text>
        <text v-if="trend.line" class="tile__hint">近 14 天</text>
      </view>
      <template v-if="body?.latest">
        <view class="tile__metric">
          <text class="tile__num ft-num">{{ formatWeight(body.latest.weight, unit) }}</text> {{ unitLabel }}
        </view>
        <svg v-if="trend.line" class="spark" viewBox="0 0 130 26" preserveAspectRatio="none" aria-hidden="true">
          <defs>
            <linearGradient id="weight-shade" x1="0" x2="0" y1="0" y2="1">
              <stop offset="0%" stop-color="currentColor" stop-opacity=".24" />
              <stop offset="100%" stop-color="currentColor" stop-opacity="0" />
            </linearGradient>
          </defs>
          <path :d="trend.area" fill="url(#weight-shade)" />
          <path :d="trend.line" fill="none" stroke="currentColor" stroke-width="2" stroke-linejoin="round"
            vector-effect="non-scaling-stroke" />
        </svg>
        <text class="tile__hint">{{ comparison || '记录于 ' + body.latest.date.slice(0, 10) }}</text>
      </template>
      <view v-else-if="body" class="record"><FtIcon name="plus" :size="16" />记录体重</view>
      <text v-else class="tile__hint">查看身体档案</text>
    </view>
  </view>

  <Transition name="ft-sheet">
    <FtSheet v-if="calendar" title="本周训练日历" :sub="`本周 ${weekCount} 次 · 本月 ${monthCount} 次`" @close="calendar = false">
      <scroll-view scroll-y class="calendar">
        <view v-for="day in days" :key="day.date" class="calendar__day">
          <text class="calendar__date" :class="{ current: day.date === today }">
            {{ day.date.slice(5).replace('-', '/') }} {{ day.date === today ? '今天' : '周' + day.label }}
          </text>
          <view class="calendar__rows">
            <text v-if="!day.rows.length" class="calendar__empty">{{ day.date > today ? '—' : '无训练记录' }}</text>
            <view v-for="w in day.rows" :key="w.id" role="button" class="calendar__link" @click="openWorkout(w.id)">
              <text>{{ formatTimeLabel(w.createdAt) }} · {{ w.title }}</text>
              <FtIcon name="chevron-right" :size="16" />
            </view>
          </view>
        </view>
      </scroll-view>
    </FtSheet>
  </Transition>
</template>

<style scoped lang="scss">
.overview {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: $home-gap;
}
.tile {
  @include glass-card;
  @include press(dim);
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  padding: $home-tile-padding;
  font-size: $text-sm;
  color: $app-ink-2;
  line-height: 1.35;
}
.tile__head, .calendar__link {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-weight: $weight-bold;
}
.tile__head { flex-wrap: wrap; }
.tile__hint, .week {
  font-size: $text-xs;
  font-weight: $weight-regular;
  color: $app-ink-muted;
}
.tile__metric {
  display: flex;
  align-items: baseline;
  gap: $home-detail-gap;
}
.tile__num {
  font-size: $text-2xl;
  font-weight: $weight-heavy;
  color: $app-ink;
}
.week {
  display: flex;
  justify-content: space-between;
  padding-top: $home-detail-gap;
}
.week__day {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: $home-detail-gap;
}
.week__dot {
  width: 16rpx;
  height: 16rpx;
  border-radius: $radius-pill;
  background: $home-day-track;
  &.trained { background: $accent; }
  &.today { outline: 2rpx solid $accent; outline-offset: $home-today-gap; }
}
.spark { width: 100%; height: 40rpx; color: $meal-dinner-fg; }
.record {
  display: flex;
  align-items: center;
  gap: $home-detail-gap;
  margin-block: auto;
  color: $accent-strong;
  font-size: $text-md;
  font-weight: $weight-bold;
}
.calendar { max-height: 60vh; font-size: $text-md; }
.calendar__day {
  display: flex;
  align-items: baseline;
  gap: $home-gap;
  border-bottom: 1rpx solid $app-line-soft;
}
.calendar__date { flex: none; }
.current { color: $accent-strong; font-weight: $weight-bold; }
.calendar__rows { flex: 1; min-width: 0; }
.calendar__empty, .calendar__link { padding-block: $home-gap; }
.calendar__empty { display: block; color: $app-ink-muted; }
.calendar__link { @include press(dim); }
</style>
