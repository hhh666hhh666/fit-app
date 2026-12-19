<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Copy, Search as SearchIcon } from '@lucide/vue'
import TimeRange from './TimeRange.vue'
import { api, ApiError } from '@/api'
import { bounds, recent, stamp, useLoad } from './logs'

interface Group {
  group: string; revision: number; state: string; latest: number; route: string
  source: 'SERVER' | 'CLIENT'; type: string; matches: number; total: number; server: string; client: string
}
interface Search<T> { page: { rows: T[]; more: boolean }; editable: boolean; dropped: number }
type Detail = Record<string, string | number>
const states: Record<string,string> = { PENDING:'待处理', RESOLVED:'已解决', IGNORED:'已忽略' }
const stateTones = { PENDING: 'warning', RESOLVED: 'success', IGNORED: 'info' } as const
const labels = { time:'北京时间', source:'来源', route:'接口', type:'异常类型', reason:'原因码',
  server:'服务端版本', client:'客户端版本', duration:'耗时 ms', http:'HTTP', biz:'业务码',
  traceId:'请求编号', errorId:'错误编号', operationId:'操作编号', frames:'栈摘要', actions:'最近操作' }
const query = useRoute().query
const jump = Number(query.start) > 0 && Number(query.end) > Number(query.start)
  ? { start:Number(query.start), end:Number(query.end) } : undefined
const initialRange = jump ? [stamp(jump.start), stamp(jump.end)] : recent(24)
const range = ref([...initialRange])
const form = reactive({ source:'', server:'', client:'', route:'', type:'', state:'' })
const { busy, message, run } = useLoad()
const list = ref<Search<Group>>()
const selected = ref<Group>()
const details = ref<Search<Detail>>()
const page = ref(1)
const detailPage = ref(1)
const manual = ref('')
const conflict = ref(false)
let applied = {}
const endpoint = '/admin/logs/errors'
function load(n = 1, paging = false) {
  void run(async () => {
    close()
    list.value = undefined
    if (!paging) {
      applied = {
        ...Object.fromEntries(Object.entries(form).filter(([, v]) => v)),
        // 日期控件只有秒精度，未改动的跳转区间仍按原始毫秒查询。
        ...(jump && initialRange.every((value, i) => value === range.value[i]) ? jump : bounds(range.value))
      }
    }
    page.value = n
    list.value = await api.post<Search<Group>>(endpoint, { ...applied, page:n })
  })
}
function close() {
  selected.value = undefined
  details.value = undefined
  manual.value = ''
  conflict.value = false
}
function detail(row: Group, n = 1) {
  void run(async () => {
    close()
    detailPage.value = n
    details.value = await api.post<Search<Detail>>(endpoint, { ...applied, group:row.group, page:n, size:5 })
    selected.value = row
  })
}
function change(row: Group, state: string) {
  void run(async () => {
    try {
      await api.post('/admin/logs/state', { group:row.group, revision:row.revision, state })
      close()
      list.value = undefined
      list.value = await api.post<Search<Group>>(endpoint, { ...applied, page:page.value })
      ElMessage.success('处理状态已更新')
    } catch (e) {
      if (e instanceof ApiError && e.code === 409) conflict.value = true
      throw e
    }
  })
}
function show(row: Detail, key: string) {
  return key === 'time' ? stamp(Number(row.time)) : row[key] ?? '未知'
}
function copy(row: Detail) {
  void run(async active => {
    manual.value = ''
    const group = selected.value?.group
    const fresh = await api.post<Search<Detail>>(endpoint, { ...applied, group, page:detailPage.value, size:5 })
    if (!active() || selected.value?.group !== group) return
    // 同毫秒可能有多条无 traceId 的客户端事件，复核所有将复制的字段。
    const verified = fresh.page.rows.find(x => Object.keys(labels).every(key => x[key] === row[key]))
    if (!verified) {
      conflict.value = true
      return
    }
    const text = Object.entries(labels).map(([k, label]) => label + '　' + show(verified, k)).join('\n')
    try {
      await navigator.clipboard.writeText(text)
      ElMessage.success('已复制脱敏报告')
    } catch { manual.value = text }
  })
}
onMounted(() => load())
</script>

<template>
  <div class="card">
    <form class="log-filters error-filters" @submit.prevent="load()">
      <TimeRange v-model="range" />
      <el-select v-model="form.source" clearable placeholder="来源" aria-label="来源">
        <el-option label="服务端" value="SERVER" /><el-option label="客户端" value="CLIENT" />
      </el-select>
      <el-input v-model.trim="form.server" clearable placeholder="服务端版本" aria-label="服务端版本" />
      <el-input v-model.trim="form.client" clearable placeholder="客户端版本" aria-label="客户端版本" />
      <el-input v-model.trim="form.route" clearable placeholder="完整接口标识" aria-label="完整接口标识" />
      <el-select v-model="form.type" clearable placeholder="异常类型" aria-label="异常类型">
        <el-option v-for="t in ['DATABASE','TIMEOUT','IO','APPLICATION','UNKNOWN','RENDER','SCRIPT','UNHANDLED_REJECTION']" :key="t" :value="t" />
      </el-select>
      <el-select v-model="form.state" clearable placeholder="处理状态" aria-label="处理状态">
        <el-option v-for="(label, key) in states" :key="key" :value="key" :label="label" />
      </el-select>
      <el-button type="primary" native-type="submit" :loading="busy"><SearchIcon v-if="!busy" />查询</el-button>
    </form>
    <p class="page__hint">北京时间，含起点不含终点，最长 14 天。命中按筛选后的明细统计，累计含已手动清理的明细。停写、清理与恢复会造成缺口。</p>
    <p v-if="jump" class="page__hint">概览跳转时段统计 {{ Number(query.count) }} 次系统异常，可能与可查明细不同。</p>
    <el-alert v-if="message" type="warning" :title="message" :closable="false" />
    <el-skeleton v-if="busy && !list" :rows="5" animated />
    <template v-if="list">
      <el-alert v-if="list.dropped" type="warning" :closable="false"
        :title="'本进程丢弃 ' + list.dropped + ' 条'" />
      <el-table :data="list.page.rows" empty-text="未找到匹配的异常">
        <el-table-column prop="route" label="接口标识" min-width="192" />
        <el-table-column label="来源" width="78">
          <template #default="{ row }">{{ row.source === 'CLIENT' ? '客户端' : '服务端' }}</template>
        </el-table-column>
        <el-table-column prop="type" label="类型" width="132" />
        <el-table-column label="命中 / 累计" width="110"><template #default="{ row }">{{ row.matches }} / {{ row.total }}</template></el-table-column>
        <el-table-column label="最近命中" width="176"><template #default="{ row }">{{ stamp(row.latest) }}</template></el-table-column>
        <el-table-column label="服务端 / 客户端" min-width="148"><template #default="{ row }">{{ row.server }} / {{ row.client }}</template></el-table-column>
        <el-table-column label="状态" width="92">
          <template #default="{ row }">
            <el-tag :type="stateTones[row.state as keyof typeof stateTones]" size="small">{{ states[row.state] }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="72" fixed="right"><template #default="{ row }">
          <el-button link type="primary" :disabled="busy" @click="detail(row as Group)">详情</el-button>
        </template></el-table-column>
      </el-table>
      <div class="toolbar">
        <span class="toolbar__spacer" />
        <el-button :disabled="busy || page === 1" @click="load(page - 1, true)">上一页</el-button>
        第 {{ page }} 页
        <el-button :disabled="busy || !list.page.more" @click="load(page + 1, true)">下一页</el-button>
      </div>
    </template>
  </div>
  <el-drawer :model-value="!!selected" title="异常详情" size="min(100%, 640px)" destroy-on-close @close="close">
    <template v-if="selected && details">
      <div v-if="details.editable" class="toolbar">
        <el-button v-for="(label, state) in states" :key="state" :disabled="busy || state === selected.state || conflict"
          @click="change(selected, String(state))">{{ label }}</el-button>
      </div>
      <el-alert v-if="conflict" type="warning" :closable="false" title="记录已变化，请关闭详情后重新查询" />
      <template v-if="manual">
        <p>复制失败，请手动选取下方报告</p>
        <el-input type="textarea" :rows="8" :model-value="manual" readonly aria-label="脱敏报告" />
      </template>
      <el-empty v-if="!details.page.rows.length" description="明细已变化，请重新查询" />
      <div v-for="(row, index) in details.page.rows" :key="row.traceId || index" class="error-report">
        <el-descriptions :column="1" border label-width="110">
          <el-descriptions-item v-for="(label, key) in labels" :key="key" :label="label">{{ show(row, key) }}</el-descriptions-item>
        </el-descriptions>
        <el-button type="primary" text :disabled="busy || conflict" @click="copy(row)"><Copy />复制脱敏报告</el-button>
      </div>
      <el-button :disabled="busy || detailPage === 1" @click="detail(selected, detailPage - 1)">上一页</el-button>
      <el-button :disabled="busy || !details.page.more" @click="detail(selected, detailPage + 1)">下一页</el-button>
    </template>
  </el-drawer>
</template>

<style scoped lang="scss">
@use '@/app' as *;

.error-filters {
  display: grid;
  grid-template-columns: minmax(388px, 2fr) repeat(3, minmax(115px, 1fr));
  gap: admin-space(3);
  margin-bottom: admin-space(4);

  :deep(.el-date-editor) { width: 100%; }
}

.error-report {
  margin-bottom: admin-space(4);
  .el-button { margin-top: admin-space(2); }
}

@media (max-width: 1070px) {
  .error-filters {
    grid-template-columns: repeat(3, minmax(0, 1fr));
    :deep(.el-date-editor) { grid-column: span 2; }
  }
}

@media (max-width: 760px) {
  .error-filters {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: admin-space(2);
    .el-button { grid-column: 1 / -1; }
  }
}
</style>
