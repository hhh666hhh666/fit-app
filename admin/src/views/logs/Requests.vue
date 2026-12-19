<script setup lang="ts">
import { ref } from 'vue'
import { Search } from '@lucide/vue'
import TimeRange from './TimeRange.vue'
import { api } from '@/api'
import { bounds, recent, stamp, useLoad } from './logs'

interface Matches { code: string; rows: Record<string, unknown>[]; resume?: number }
const hints: Record<string, string> = {
  PARTIAL: '扫描不完整，可能发生轮转、损坏或达到上限。请缩短时段重查',
  UNVERIFIED: '无法确认唯一主体或扫描不完整，请改用完整请求编号',
  BUSY: '已有查询正在执行，请稍后重试',
  TIMEOUT: '扫描超时，请缩短时段或改用完整请求编号'
}
const kind = ref('TRACE')
const id = ref('')
const range = ref(recent(1))
const result = ref<Matches>()
const { busy, message, run } = useLoad()
function search() {
  if (!/^[0-9a-f]{32}$/.test(id.value)) return
  void run(async () => {
    result.value = undefined
    result.value = await api.post<Matches>('/admin/logs/requests', {
      kind: kind.value, id: id.value, ...bounds(range.value)
    })
  })
}
</script>

<template>
  <div class="card">
    <form class="toolbar log-filters" @submit.prevent="search">
      <el-select v-model="kind" aria-label="编号类型" style="width:9em">
        <el-option label="请求编号" value="TRACE" />
        <el-option label="错误编号" value="ERROR" />
        <el-option label="操作编号" value="OPERATION" />
      </el-select>
      <el-input v-model.trim="id" aria-label="完整编号" autocomplete="off" placeholder="32 位小写十六进制编号" style="width:24em" />
      <TimeRange v-model="range" />
      <el-button type="primary" :loading="busy" :disabled="!/^[0-9a-f]{32}$/.test(id)" native-type="submit"><Search v-if="!busy" />查询</el-button>
    </form>
    <p class="page__hint">按文件写入时间查询，北京时间，含起点不含终点。最多 24 小时、100 条。仅展示有记录的请求。</p>
    <el-alert v-if="message" type="warning" :closable="false" :title="message" />
    <el-skeleton v-if="busy" :rows="4" animated />
    <template v-if="result">
      <el-alert v-if="result.code !== 'OK'" type="warning" :closable="false"
        :title="(hints[result.code] ?? '查询未完成，请刷新后重试') + (result.resume ? ' · 扫描位置 ' + stamp(result.resume) : '')" />
      <el-table v-if="result.rows.length || result.code === 'OK'" :data="result.rows" empty-text="未找到匹配请求">
        <el-table-column label="写入时间" width="176"><template #default="{ row }">{{ stamp(row.time) }}</template></el-table-column>
        <el-table-column prop="route" label="环节" min-width="130" />
        <el-table-column prop="outcome" label="结果" width="132" />
        <el-table-column prop="duration" label="耗时 ms" width="96" />
        <el-table-column v-for="(label, key) in { http:'HTTP', biz:'业务码', retries:'重试', traceId:'请求编号', errorId:'错误编号', operationId:'操作编号' }"
          :key="key" :label="label" :min-width="key.endsWith('Id') ? 295 : 86">
          <template #default="{ row }">{{ row[key] ?? '未知' }}</template>
        </el-table-column>
      </el-table>
    </template>
  </div>
</template>
