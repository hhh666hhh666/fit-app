<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { Activity, ChevronRight, CircleAlert, Timer } from '@lucide/vue'
import MetricStrip from '@/components/MetricStrip.vue'
import RefreshButton from '@/components/RefreshButton.vue'
import { api } from '@/api'
import { stamp, useLoad } from './logs'

interface Hour { start: number; end: number; errors: number }
interface Today extends Hour { requests: number; slow: number; hours: Hour[] }
const today = ref<Today>()
const peak = computed(() => Math.max(1, ...(today.value?.hours.map(h => h.errors) ?? [])))
const interval = (hour: Hour) => stamp(hour.start).slice(11, 16) + ' 至 ' + stamp(hour.end).slice(11, 16)
const { busy, message, run } = useLoad()
const router = useRouter()
function load() {
  void run(async () => {
    today.value = undefined
    today.value = await api.get<Today>('/admin/logs/overview')
  })
}
function open(hour: Hour) {
  void router.push({ path: '/logs/errors', query: { start: hour.start, end: hour.end, count: hour.errors } })
}
onMounted(load)
</script>

<template>
  <div class="toolbar">
    <span class="page__hint">今日 · 北京时间。仅统计本次启动以来的终态，慢请求可能同时计入异常。</span>
    <span class="toolbar__spacer" />
    <RefreshButton :busy="busy" @click="load" />
  </div>
  <el-alert v-if="message" :title="message" type="warning" :closable="false" />
  <el-skeleton v-if="busy" class="card" :rows="6" animated />
  <div v-if="today" class="stack">
    <el-alert v-if="stamp(today.start).slice(11) !== '00:00:00'" type="warning" :closable="false"
      :title="'仅覆盖 ' + stamp(today.start) + ' 至 ' + stamp(today.end) + '，更早时段缺测'" />
    <MetricStrip :items="[
      { label: '请求量', value: today.requests, icon: Activity },
      { label: '系统异常', value: today.errors, icon: CircleAlert },
      { label: '慢请求', value: today.slow, icon: Timer }
    ]" />
    <section class="card">
      <div class="card__head">
        <div>
          <h2 class="card__title">逐小时异常次数</h2>
          <p class="page__hint">{{ interval(today) }} · 选择时段查看异常明细</p>
        </div>
        <button class="text-link" @click="open(today)">查看全部异常<ChevronRight /></button>
      </div>
      <div class="hours">
        <button v-for="hour in today.hours" :key="hour.start" class="hour num" :title="interval(hour)" @click="open(hour)">
          <span class="hour__count">{{ hour.errors }}<span class="sr-only"> 次异常，</span></span>
          <span class="hour__bar" :style="{ height: hour.errors / peak * 70 + '%' }" />
          <span class="hour__time">{{ stamp(hour.start).slice(11, 16) }}<span class="sr-only"> 至 {{ stamp(hour.end).slice(11, 16) }}，查看明细</span></span>
        </button>
      </div>
    </section>
  </div>
</template>

<style scoped lang="scss">
@use '@/app' as *;

.hours {
  display: flex;
  overflow-x: auto;
  gap: admin-space(1);
  padding: admin-space(1);
}

.hour {
  position: relative;
  width: 100%;
  min-width: 42px;
  max-width: 130px;
  height: 240px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: end;
  cursor: pointer;
  background: transparent;
  border: 0;
  padding: 0;
  border-radius: px($radius-xs);
  @include press(fill);

  &:hover, &:focus-visible { background: $app-surface-2; }
  &:hover .hour__bar { background: $meal-count-fg; }
}

.hour__count { margin-bottom: admin-space(2); }

.hour__bar {
  width: 58%;
  max-width: 36px;
  min-height: 2px;
  background: $admin-chart;
  border-radius: px($radius-xs) px($radius-xs) 0 0;
}

.hour__time {
  color: $admin-muted;
  border-top: 1px solid $app-line;
  width: 100%;
  padding: admin-space(2) 0;
  font-size: px($text-sm);
}
</style>
