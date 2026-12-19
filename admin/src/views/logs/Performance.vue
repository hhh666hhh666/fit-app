<script setup lang="ts">
import { onMounted, ref } from 'vue'
import RefreshButton from '@/components/RefreshButton.vue'
import { api } from '@/api'
import { useLoad } from './logs'

interface Endpoint { action: string; calls: number; failures: number; average: number; peak: number; slow: number }
const days = ref(7)
const rows = ref<Endpoint[]>([])
const { busy, message, run } = useLoad()
function load() {
  void run(async () => {
    rows.value = []
    rows.value = await api.get<Endpoint[]>('/admin/analytics/performance', { days: days.value })
  })
}
onMounted(load)
</script>

<template>
  <div class="toolbar">
    <el-radio-group v-model="days" :disabled="busy" aria-label="统计范围" @change="load">
      <el-radio-button :value="7">近 7 天</el-radio-button>
      <el-radio-button :value="30">近 30 天</el-radio-button>
    </el-radio-group>
    <span class="toolbar__spacer" />
    <RefreshButton :busy="busy" @click="load" />
  </div>
  <el-alert v-if="message" :title="message" type="warning" :closable="false" />
  <div v-else class="card">
    <p class="page__hint">北京时间 · 按接口模板汇总。业务拒绝也计入失败，慢请求耗时至少 1 秒。</p>
    <el-table v-loading="busy" :data="rows" empty-text="暂无接口记录">
      <el-table-column prop="action" label="接口" min-width="220" />
      <el-table-column prop="calls" label="调用" sortable align="right" width="100" />
      <el-table-column prop="failures" label="失败" sortable align="right" width="100">
        <template #default="{ row }"><el-text v-if="row.failures" type="danger">{{ row.failures }}</el-text><span v-else>0</span></template>
      </el-table-column>
      <el-table-column prop="slow" label="慢请求" sortable align="right" width="105" />
      <el-table-column prop="average" label="平均 (ms)" sortable align="right" width="125" />
      <el-table-column prop="peak" label="最长 (ms)" sortable align="right" width="125" />
    </el-table>
  </div>
</template>
