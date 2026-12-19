<script setup lang="ts">
import { computed, ref, useId, watch } from 'vue'
import { ChartSpline } from '@lucide/vue'
import { chartScale, count, metrics, valueOf, type Day, type Metric, type Report } from './analytics'

const props = defineProps<{ days: Day[]; firstEvent: Report['firstEvent']; metric: Metric }>()
const fillId = useId()
const cursor = ref<number>()
const values = computed(() => props.days.map(d => valueOf(d, props.metric, props.firstEvent)))
const peak = computed(() => Math.max(0, ...values.value.map(n => n ?? 0)))
const scale = computed(() => chartScale(peak.value))
const last = computed(() => props.days.length - 1)
const x = (i: number) => last.value > 0 ? 100 * i / last.value : 50
const y = (n: number) => 100 - 100 * n / scale.value.top
const points = computed(() => values.value.flatMap((n, i) => n == null ? [] : [{ x: x(i), y: y(n), n, i }]))
const labels = computed(() => {
  if (props.days.length <= 7 && peak.value < 100000) return points.value
  const firstPeak = values.value.indexOf(peak.value)
  return points.value.filter(p => p.i === firstPeak && peak.value > 0)
})
const line = computed(() => points.value.map((p, i) => (i ? 'L' : 'M') + p.x + ' ' + p.y).join(' '))
const dates = computed(() => {
  const steps = Math.min(6, last.value)
  return Array.from({ length: steps + 1 }, (_, step) => {
    const i = Math.round(step * last.value / (steps || 1))
    return { date: props.days[i].day.slice(5).replace('-', '/'), x: x(i) }
  })
})
const index = computed(() => cursor.value ?? last.value)
const current = computed(() => props.days[index.value])
const currentValue = computed(() => values.value[index.value])
const description = computed(() => current.value?.day + ' ' + metrics[props.metric] + ' ' +
  (currentValue.value == null ? '未采集' : count(currentValue.value)))

watch(() => [props.days, props.metric], () => { cursor.value = undefined })

function point(event: PointerEvent) {
  const rect = (event.currentTarget as HTMLElement).getBoundingClientRect()
  cursor.value = Math.max(0, Math.min(last.value, Math.round((event.clientX - rect.left) / rect.width * last.value)))
}

function navigate(event: KeyboardEvent) {
  switch (event.key) {
    case 'ArrowLeft': case 'ArrowDown': cursor.value = Math.max(0, index.value - 1); break
    case 'ArrowRight': case 'ArrowUp': cursor.value = Math.min(last.value, index.value + 1); break
    case 'Home': cursor.value = 0; break
    case 'End': cursor.value = last.value; break
    case 'Escape': cursor.value = undefined; break
    default: return
  }
  event.preventDefault()
}
</script>

<template>
  <div v-if="points.length" class="chart">
    <div class="chart__ticks num" aria-hidden="true">
      <span v-for="tick in scale.ticks" :key="tick">{{ count(tick) }}</span>
    </div>
    <div class="plot" role="slider" tabindex="0" :aria-label="metrics[metric] + '每日趋势，左右方向键查看日期'"
      :aria-valuemin="1" :aria-valuemax="days.length" :aria-valuenow="index + 1" :aria-valuetext="description"
      @pointermove="point" @pointerdown="point" @pointerleave="cursor = undefined"
      @focus="cursor ??= last" @blur="cursor = undefined" @keydown="navigate">
      <div v-if="points[0].x > 0" class="plot__gap" :style="{ width: points[0].x + '%' }">
        <span v-if="points[0].x >= 45">{{ days[points[0].i].day.slice(5).replace('-', '/') }} 起采集</span>
      </div>
      <svg viewBox="0 0 100 100" preserveAspectRatio="none" aria-hidden="true">
        <defs>
          <linearGradient :id="fillId" x1="0" x2="0" y1="0" y2="1">
            <stop offset="0" stop-color="currentColor" stop-opacity=".24" />
            <stop offset="1" stop-color="currentColor" stop-opacity=".015" />
          </linearGradient>
        </defs>
        <line v-for="tick in scale.ticks" :key="tick" class="grid-line" x1="0" x2="100" :y1="y(tick)" :y2="y(tick)" />
        <path v-if="points.length > 1" :d="line + ' V100 H' + points[0].x + ' Z'" :fill="'url(#' + fillId + ')'" />
        <path class="plot__line" :d="line" fill="none" />
      </svg>
      <div class="plot__dates num" aria-hidden="true">
        <span v-for="d in dates" :key="d.date" :style="{ left: d.x + '%' }">{{ d.date }}</span>
      </div>
      <template v-if="cursor == null">
        <span v-for="p in labels" :key="p.i" class="plot__value num" aria-hidden="true"
          :class="{ 'at-start': p.x < 12, 'at-end': p.x > 88, 'is-peak': p.n === peak }"
          :style="{ left: p.x + '%', top: p.y + '%' }">{{ count(p.n) }}</span>
      </template>
      <div v-if="cursor != null" class="plot__guide" :style="{ left: x(index) + '%' }" />
      <div v-if="currentValue != null" class="plot__dot" :style="{ left: x(index) + '%', top: y(currentValue) + '%' }" />
      <div v-if="cursor != null" class="plot__tooltip" aria-hidden="true"
        :class="{ 'is-right': x(index) > 50 }" :style="{ left: x(index) + '%' }">
        <strong class="num">{{ current.day }}</strong>
        <div v-for="(label, key) in metrics" :key="key" :class="{ 'is-chosen': metric === key }">
          <span>{{ label }}</span>
          <b class="num">{{ valueOf(current, key, firstEvent) == null ? '未采集' : count(current[key]) }}</b>
        </div>
      </div>
    </div>
  </div>
  <div v-else class="no-chart">
    <ChartSpline />
    <strong>尚未采集到访问数据</strong>
    <span>可切换到新增用户查看账号记录</span>
  </div>
</template>

<style lang="scss" scoped>
@use '@/app' as *;

.chart, .no-chart { min-height: 230px; flex: 1; }
.chart {
  display: grid;
  grid-template-columns: max-content minmax(0, 1fr);
  gap: admin-space(3);
  padding: admin-space(6) admin-space(1) admin-space(9) 0;
  font-size: px($text-sm);
  color: $admin-muted;
  container-type: inline-size;
}

.chart__ticks {
  display: flex;
  flex-direction: column-reverse;
  justify-content: space-between;
  align-items: end;
  line-height: 0;
}

.plot {
  position: relative;
  touch-action: pan-y;
  cursor: crosshair;
  svg {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    color: $admin-chart;
    overflow: visible;
  }
  path, line { vector-effect: non-scaling-stroke; }
}

.plot__gap {
  position: absolute;
  inset-block: 0;
  display: grid;
  place-items: center;
  text-align: center;
  background: repeating-linear-gradient(135deg, $app-line-soft 0 1px, transparent 1px 9px);
  border-inline-end: 1px dashed $app-line-dash;
  span {
    background: $app-surface;
    padding: admin-space(1) admin-space(2);
    border-radius: px($radius-xs);
  }
}

.plot__value {
  position: absolute;
  transform: translate(-50%, calc(-100% - #{admin-space(2)}));
  color: $admin-secondary;
  white-space: nowrap;
  &.at-start { transform: translate(0, calc(-100% - #{admin-space(2)})); }
  &.at-end { transform: translate(-100%, calc(-100% - #{admin-space(2)})); }
}

.grid-line {
  stroke: $app-line;
  stroke-dasharray: 4 4;
}

.plot__line {
  stroke: currentColor;
  stroke-width: 2.75;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.plot__dates {
  position: absolute;
  width: 100%;
  top: calc(100% + #{admin-space(2.5)});

  span {
    position: absolute;
    transform: translateX(-50%);
    &:first-child { transform: none; }
    &:last-child { transform: translateX(-100%); }
  }
}

.plot__dot {
  position: absolute;
  width: 12px;
  height: 12px;
  transform: translate(-50%, -50%);
  border-radius: px($radius-pill);
  background: $admin-chart;
  border: 2px solid $app-surface;
  box-shadow: $admin-panel-shadow;
  pointer-events: none;
}

.plot__guide {
  position: absolute;
  inset-block: 0;
  border-inline-start: 1px dashed $admin-chart;
}

.plot__tooltip {
  position: absolute;
  top: 50%;
  transform: translate(admin-space(3), -50%);
  background: $admin-ink;
  color: $app-surface;
  box-shadow: $admin-float-shadow;
  padding: admin-space(3) admin-space(4);
  width: max-content;
  min-width: 154px;
  border-radius: px($radius-md);
  pointer-events: none;

  &.is-right { transform: translate(calc(-100% - #{admin-space(3)}), -50%); }
  > strong { display: block; margin-bottom: admin-space(1); }
  > div {
    display: flex;
    justify-content: space-between;
    gap: admin-space(3);
    color: $admin-selection;
    line-height: 2;
  }
  .is-chosen { color: $app-surface; font-weight: $weight-bold; }
}

.no-chart {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-direction: column;
  gap: admin-space(1);
  font-size: px($text-base);
  color: $admin-muted;
  strong { color: $admin-ink; }
  .lucide { width: 34px; height: 34px; margin-bottom: admin-space(2); }
}

@container (max-width: 465px) {
  .plot__dates span:nth-child(even) { display: none; }
  .plot__value:not(.is-peak) { display: none; }
  .plot__tooltip, .plot__tooltip.is-right {
    left: auto !important;
    right: 0;
    top: 0;
    transform: none;
  }
  .plot__tooltip.is-right { left: 0 !important; right: auto; }
}
</style>
