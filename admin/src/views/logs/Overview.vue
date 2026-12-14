<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '@/api'
import { stamp, useLoad } from './logs'

interface Hour { start: number; end: number; errors: number }
interface Today extends Hour { requests: number; slow: number; hours: Hour[] }
const today = ref<Today>()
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
    <el-button :loading="busy" @click="load">刷新</el-button>
  </div>
  <el-alert v-if="message" :title="message" type="warning" :closable="false" />
  <el-space v-if="today" direction="vertical" fill style="width:100%">
    <el-alert v-if="stamp(today.start).slice(11) !== '00:00:00'" type="warning" :closable="false"
      :title="'仅覆盖 ' + stamp(today.start) + ' 至 ' + stamp(today.end) + '，更早时段缺测'" />
    <div class="card">
      <el-row>
        <el-col :span="8"><el-statistic title="请求量" :value="today.requests" /></el-col>
        <el-col :span="8">
          <el-statistic title="系统异常" :value="today.errors">
            <template #suffix><el-button link type="primary" @click="open(today)">查看</el-button></template>
          </el-statistic>
        </el-col>
        <el-col :span="8"><el-statistic title="慢请求" :value="today.slow" /></el-col>
      </el-row>
    </div>
    <div class="card">
      <strong>逐小时异常次数</strong>
      <el-row v-for="hour in today.hours" :key="hour.start" align="middle">
        <el-col :span="6" class="num">{{ stamp(hour.start).slice(11, 16) }} – {{ stamp(hour.end).slice(11,16) }}</el-col>
        <el-col :span="14">
          <el-progress :show-text="false" :percentage="100 * hour.errors / Math.max(1, ...today.hours.map(h => h.errors))" />
        </el-col>
        <el-col :span="4">
          <el-button text type="primary" @click="open(hour)">{{ hour.errors }} 次 ›</el-button>
        </el-col>
      </el-row>
    </div>
  </el-space>
</template>
