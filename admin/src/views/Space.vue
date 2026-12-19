<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { Clock3, Database, FileText, Image as ImageIcon, Info, Trash2 } from '@lucide/vue'
import MetricStrip from '@/components/MetricStrip.vue'
import { calendarPopup } from '@/components/calendar'
import RefreshButton from '@/components/RefreshButton.vue'
import { api, getToken } from '@/api'
import { ElMessage } from 'element-plus'
import { useLoad } from './logs/logs'

interface Table { name: string; dataBytes: number; indexBytes: number; estimatedRows: number }
interface Directory { files: number; bytes: number; available: number; total: number }
interface Usage { measured: string; tables: Table[]; uploads?: Directory; logs?: Directory; limiting: boolean; history: { day: string; used: number }[] }

const names: Record<string, string> = {
  user: '用户', user_profile: '个人资料', user_setting: '偏好设置', agent_token: '访问令牌',
  avatar: '头像', body_record: '身体记录', bowel_record: '排便记录', diet_daily: '每日饮食',
  diary_entry: '日记', diary_photo: '日记图片', diary_photo_ref: '日记图片引用',
  exercise: '训练动作', food: '食物', food_combo: '食物组合', food_combo_item: '组合明细',
  food_recognition: '食物识别', meal_log: '餐次记录', meal_photo: '餐照', water_log: '饮水',
  meal_pick_hidden: '隐藏的常用食物', preset_hidden: '隐藏的预置项', plan: '训练计划',
  plan_exercise: '计划动作', plan_exercise_set: '计划组', week_schedule: '周安排',
  workout: '训练记录', workout_block: '训练动作块', workout_set: '训练组',
  traffic_event: '访问与安全记录', ip_block: 'IP 黑名单', trash_item: '回收站',
  log_error_group: '异常分组', log_error_event: '异常明细', log_audit: '日志审计',
  flyway_schema_history: '数据库迁移', flyway_log_history: '日志库迁移'
}
function size(bytes: number) {
  const i = Math.min(4, Math.floor(Math.log2(Math.max(1, bytes)) / 10))
  return (bytes / 1024 ** i).toLocaleString('zh-CN', { maximumFractionDigits: 2 }) + ' ' +
    ['B', 'KiB', 'MiB', 'GiB', 'TiB'][i]
}

const data = ref<Usage>()
const { busy, message, run } = useLoad()
const capacity = computed(() => {
  const logs = data.value?.logs
  if (!logs?.total) return
  const free = logs.available / 2 ** 30
  if (free < 1) return { type: 'error', text: '不足 1 GiB，请立即释放空间。部分采集将暂停。' } as const
  if (free < 2) return { type: 'error', text: '不足 2 GiB，已达到邮件告警阈值，请尽快释放空间。' } as const
  if (free < 5) return { type: 'warning', text: '不足 5 GiB，建议检查大表和日志归档。' } as const
  if (free < 10) return { type: 'info', text: '不足 10 GiB，请关注近期用量变化。' } as const
})
function delta(bytes: number) {
  return bytes === 0 ? '持平' : (bytes > 0 ? '+' : '−') + size(Math.abs(bytes))
}
const samples = computed(() => {
  const days = data.value?.history || []
  return days.map((day, n) => ({
    ...day, change: n ? delta(day.used - days[n - 1]!.used) : '—'
  })).reverse()
})
const growth = computed(() => {
  const days = samples.value
  return days.length > 1 ? days[days.length - 1]!.day.slice(5) + ' 至 ' + days[0]!.day.slice(5) +
    ' 占用变化 ' + delta(days[0]!.used - days[days.length - 1]!.used) : '等待更多采样'
})
const directories = [
  { key: 'uploads', title: '图片与缩略图', icon: ImageIcon }, { key: 'logs', title: '技术日志文件', icon: FileText }
] as const
const tables = computed(() => (data.value?.tables ?? []).map(t => ({
  ...t, label: names[t.name] ?? t.name, bytes: t.dataBytes + t.indexBytes
})))
const total = computed(() => tables.value.reduce((sum, t) => sum + t.bytes, 0))
const usage = computed(() => [
  { label: '数据库', value: size(total.value), icon: Database },
  ...directories.map(d => {
    const dir = data.value?.[d.key]
    return { label: d.title, value: dir ? size(dir.bytes) : '无法读取', icon: d.icon }
  })
])

function load() {
  return run(async active => {
    const usage = await api.get<Usage>('/admin/space')
    if (active()) data.value = usage
  })
}
const options = [
  { category: 'TRAFFIC', table: 'traffic_event', title: '访问与安全记录', hint: '包括页面浏览、IP、登录、操作、拦截及接口性能记录。清理会改变统计与留存结果，不会解除 IP 封禁。' },
  { category: 'ERRORS', table: 'log_error_event', title: '异常明细', hint: '清理客户端及服务端异常。异常分组与累计次数保留，可另行清理空分组。' },
  { category: 'EMPTY_GROUPS', table: 'log_error_group', title: '空异常分组', hint: '只删除没有明细、最后一次发生在截止日期前的分组，累计次数与处理状态也会删除。' },
  { category: 'AUDIT', table: 'log_audit', title: '日志审计', hint: '清理日志中心的查询及状态操作记录。' },
  { category: 'ARCHIVES', table: '', title: '技术日志归档', hint: '仅清理截止时间前已完整结束的 UTC 日归档，保留当前写入、未完成压缩和跨越截止时间的文件。' }
]
interface Preview { ticket: string; count: number; more: boolean; fileBytes: number }
const token = getToken()
const open = ref(false)
const selected = ref(options[0]!)
const before = ref('')
const preview = ref<Preview>()
const confirmation = ref('')
const working = ref(false)
const warning = ref('')
const dateAt = (offset: number) => new Date(Date.now() + 28800000 + offset * 86400000).toISOString().slice(0, 10)

function disableFuture(day: Date) {
  return Date.UTC(day.getFullYear(), day.getMonth(), day.getDate()) > Date.parse(dateAt(1))
}
function reset() {
  preview.value = undefined
  confirmation.value = ''
  warning.value = ''
}
function start() {
  selected.value = options[0]!
  before.value = dateAt(-30)
  reset()
  open.value = true
}
async function submit(remove: boolean) {
  if (working.value || !open.value) return
  if (token !== getToken()) {
    reset()
    warning.value = '登录状态已变化，请刷新页面。'
    return
  }
  working.value = true
  warning.value = ''
  try {
    if (!remove) {
      reset()
      preview.value = await api.post<Preview>('/admin/space/preview', {
        category: selected.value.category, before: before.value
      })
      return
    }
    if (!preview.value?.count || confirmation.value !== '永久删除') return
    const result = await api.post<{ removed: number; skipped: number }>('/admin/space/clean', {
      ticket: preview.value.ticket, confirmation: confirmation.value
    })
    const note = '已删除 ' + result.removed.toLocaleString() + ' 项'
    if (result.skipped) ElMessage.warning(note + '，跳过 ' + result.skipped + ' 项，请重新预览')
    else ElMessage.success(note)
    open.value = false
    await load()
  } catch {
    reset()
    warning.value = remove ? '未确认清理结果，请刷新后重新预览。' : '预览失败，请检查日志存储状态后重试。'
  } finally {
    working.value = false
  }
}
onMounted(load)
</script>

<template>
  <section class="page" :aria-busy="busy">
    <div class="page__head">
      <div>
        <h1 class="page__title">数据空间</h1>
        <p v-if="data" class="page__hint stamp"><Clock3 />北京时间 {{ data.measured.slice(0, 19).replace('T', ' ') }} 更新</p>
      </div>
      <div class="actions">
        <RefreshButton :busy="busy" @click="load" />
        <el-button type="danger" plain :disabled="!data || busy" @click="start"><Trash2 />清理日志</el-button>
      </div>
    </div>
    <el-alert v-if="message" type="error" :title="message" :closable="false" />
    <el-skeleton v-if="busy && !data" class="card" :rows="8" animated />
    <div v-if="data" class="stack">
      <MetricStrip :items="usage" />
      <p class="note"><Info />访问与安全记录、异常、审计及技术日志默认永久保存。手动清理不涉及账号、业务记录、图片、回收站或备份。</p>
      <section class="card disk">
        <div class="card__head">
          <h2 class="card__title">日志所在磁盘</h2>
          <span v-if="data.logs?.total">可用 <b class="num">{{ size(data.logs.available) }}</b></span>
          <span v-else>无法读取</span>
        </div>
        <template v-if="data.logs?.total">
          <div class="share__track" aria-hidden="true">
            <div :style="{ width: Math.max(0, 1 - data.logs.available / data.logs.total) * 100 + '%' }" />
          </div>
          <p class="page__hint">已用 {{ size(Math.max(0, data.logs.total - data.logs.available)) }} / {{ size(data.logs.total) }}，包含同一磁盘上的其他服务。</p>
        </template>
        <el-alert v-if="capacity" :title="capacity.text" :type="capacity.type" show-icon :closable="false" />
        <el-alert v-if="data.limiting" type="warning" :closable="false"
          title="低空间保护中，浏览量和普通访问统计可能不完整。空间恢复后自动继续采集。" />
        <el-collapse v-if="samples.length">
          <el-collapse-item :title="'近 30 天 · ' + growth" name="history">
            <el-table :data="samples" max-height="320">
              <el-table-column prop="day" label="采样日期" min-width="120" />
              <el-table-column label="已用空间" align="right" min-width="118">
                <template #default="{ row }">{{ size(row.used) }}</template>
              </el-table-column>
              <el-table-column prop="change" label="较上次" align="right" min-width="122" />
            </el-table>
          </el-collapse-item>
        </el-collapse>
        <p class="page__hint">按北京时间记录每日首次采样，缺失日期不补算。</p>
      </section>
      <section class="card">
        <div class="card__head">
          <h2 class="card__title">数据库占用</h2>
          <span class="page__hint">{{ tables.length }} 张表</span>
        </div>
        <el-table :data="tables" row-key="name" :default-sort="{ prop: 'bytes', order: 'descending' }"
          max-height="480" empty-text="未读取到数据表">
          <el-table-column label="数据类别" min-width="180">
            <template #default="{ row }">
              <strong>{{ row.label }}</strong>
              <div v-if="row.name !== row.label" class="page__hint">{{ row.name }}</div>
            </template>
          </el-table-column>
          <el-table-column label="占用合计" prop="bytes" min-width="148" sortable align="right">
            <template #default="{ row }"><span class="num">{{ size(row.bytes) }}</span></template>
          </el-table-column>
          <el-table-column label="占数据库比例" min-width="160">
            <template #default="{ row }">
              <div v-if="total" class="share">
                <div class="share__track" aria-hidden="true"><div :style="{ width: (row.bytes / total * 100) + '%' }" /></div>
                {{ (row.bytes / total * 100).toLocaleString('zh-CN', { maximumFractionDigits: 2 }) }}%
              </div>
              <span v-else>—</span>
            </template>
          </el-table-column>
          <el-table-column label="数据" prop="dataBytes" min-width="125" sortable align="right">
            <template #default="{ row }">{{ size(row.dataBytes) }}</template>
          </el-table-column>
          <el-table-column label="索引" prop="indexBytes" min-width="120" sortable align="right">
            <template #default="{ row }">{{ size(row.indexBytes) }}</template>
          </el-table-column>
          <el-table-column label="估计行数" prop="estimatedRows" min-width="122" sortable align="right">
            <template #default="{ row }">{{ row.estimatedRows.toLocaleString() }}</template>
          </el-table-column>
        </el-table>
        <p class="page__hint">数据库按 MySQL 统计估算，刷新可能有延迟。删除后空出的空间可供后续写入复用，磁盘占用未必立即下降。</p>
      </section>
      <section class="card">
        <div class="card__head"><h2 class="card__title">文件存储</h2></div>
        <el-table :data="directories.map(d => ({ ...d, usage: data?.[d.key] }))">
          <el-table-column label="类别" prop="title" min-width="140" />
          <el-table-column label="文件大小" min-width="120" align="right">
            <template #default="{ row }">{{ row.usage ? size(row.usage.bytes) : '无法读取' }}</template>
          </el-table-column>
          <el-table-column label="文件数" min-width="100" align="right">
            <template #default="{ row }">{{ row.usage?.files.toLocaleString() ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="所在磁盘可用" min-width="140" align="right">
            <template #default="{ row }">{{ row.usage ? size(row.usage.available) : '—' }}</template>
          </el-table-column>
        </el-table>
        <p class="page__hint">同一磁盘的可用空间不能相加。统计范围不含备份、数据库恢复日志和设备本地数据。</p>
      </section>
    </div>
    <el-dialog v-model="open" title="清理日志" width="min(480px, 94vw)" :close-on-click-modal="false"
      :close-on-press-escape="!working" :show-close="!working" destroy-on-close>
      <el-form label-position="top" :disabled="working" @submit.prevent>
        <el-form-item label="清理类别">
          <el-select v-model="selected" value-key="category" @update:model-value="reset">
            <el-option v-for="item in options" :key="item.category" :label="item.title" :value="item"
              :disabled="item.table ? !tables.some(t => t.name === item.table) : !data?.logs" />
          </el-select>
        </el-form-item>
        <p>{{ selected.hint }}</p>
        <el-form-item label="删除此日期之前的记录（北京时间，不含当天）">
          <el-date-picker v-model="before" type="date" value-format="YYYY-MM-DD" :clearable="false"
            :disabled-date="disableFuture" :popper-options="calendarPopup" @update:model-value="reset" />
        </el-form-item>
        <el-alert v-if="warning" type="warning" :title="warning" :closable="false" />
        <template v-if="preview">
          <p v-if="!preview.count">没有符合条件的记录。</p>
          <template v-else>
            <el-alert type="warning" :closable="false" title="删除后无法恢复，不进入回收站">
              {{ selected.title }} · {{ before }} 之前，本次删除 {{ preview.count.toLocaleString() }} 项
              {{ preview.fileBytes ? '（' + size(preview.fileBytes) + '）' : '' }}。
              {{ preview.more ? '超出单批上限，剩余项需重新预览。' : '' }}
            </el-alert>
            <el-form-item label="请输入“永久删除”确认，预览 5 分钟内有效">
              <el-input v-model="confirmation" autocomplete="off" />
            </el-form-item>
          </template>
        </template>
      </el-form>
      <template #footer>
        <el-button :disabled="working" @click="open = false">取消</el-button>
        <el-button v-if="!preview?.count" :loading="working" type="primary" :disabled="!before" @click="submit(false)">预览清理</el-button>
        <el-button v-else type="danger" :loading="working" :disabled="confirmation !== '永久删除'" @click="submit(true)">永久删除</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped lang="scss">
@use '@/app' as *;

.disk {
  .share__track { height: 10px; }
  .el-collapse {
    --el-collapse-header-bg-color: transparent;
    --el-collapse-content-bg-color: transparent;
  }
  > .page__hint, > .el-collapse, > .el-alert { margin-top: admin-space(3); }
}

.share {
  display: grid;
  align-items: center;
  text-align: right;
  grid-template-columns: 1fr 62px;
  font-size: px($text-base);
}

.share__track {
  background: $app-surface-2;
  height: 6px;
  border-radius: px($radius-pill);
  div { background: $admin-chart; height: 100%; border-radius: inherit; }
}
</style>
