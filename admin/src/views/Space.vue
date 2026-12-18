<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { api, getToken } from '@/api'
import { ElMessage } from 'element-plus'
import { useLoad } from './logs/logs'

interface Table { name: string; dataBytes: number; indexBytes: number; estimatedRows: number }
interface Directory { files: number; bytes: number; available: number }
interface Usage { measured: string; tables: Table[]; uploads?: Directory; logs?: Directory }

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
const directories = [
  { key: 'uploads', title: '图片与缩略图' }, { key: 'logs', title: '技术日志文件' }
] as const
const tables = computed(() => (data.value?.tables ?? []).map(t => ({
  ...t, label: names[t.name] ?? t.name, bytes: t.dataBytes + t.indexBytes
})))
const total = computed(() => tables.value.reduce((sum, t) => sum + t.bytes, 0))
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
  <section class="page num" v-loading="busy">
    <div class="page__head">
      <h1 class="page__title">数据空间</h1>
      <div>
        <el-button :loading="busy" @click="load">刷新</el-button>
        <el-button type="primary" :disabled="!data || busy" @click="start">清理日志</el-button>
      </div>
    </div>
    <el-alert v-if="message" type="error" :title="message" :closable="false" />
    <template v-if="data">
      <p>访问与安全记录、异常、审计及技术日志默认永久保存。手动清理不涉及账号、业务记录、图片、回收站或备份。</p>
      <div class="toolbar">
        <strong>数据库 {{ size(total) }}</strong>
        <span class="toolbar__spacer" />
        <span>北京时间 {{ data.measured.slice(0, 19).replace('T', ' ') }}</span>
      </div>
      <el-table :data="tables" row-key="name" :default-sort="{ prop: 'bytes', order: 'descending' }">
        <el-table-column label="数据类别" min-width="160" fixed>
          <template #default="{ row }">{{ row.label }}<div v-if="row.name !== row.label" class="page__hint">{{ row.name }}</div></template>
        </el-table-column>
        <el-table-column label="占用合计" prop="bytes" width="148" sortable align="right">
          <template #default="{ row }">{{ size(row.bytes) }}</template>
        </el-table-column>
        <el-table-column label="数据" prop="dataBytes" width="125" sortable align="right">
          <template #default="{ row }">{{ size(row.dataBytes) }}</template>
        </el-table-column>
        <el-table-column label="索引" prop="indexBytes" width="120" sortable align="right">
          <template #default="{ row }">{{ size(row.indexBytes) }}</template>
        </el-table-column>
        <el-table-column label="估计行数" prop="estimatedRows" width="122" sortable align="right">
          <template #default="{ row }">{{ row.estimatedRows.toLocaleString() }}</template>
        </el-table-column>
      </el-table>
      <p>数据库按 MySQL 统计估算，刷新可能有延迟。删除后空出的空间可供后续写入复用，磁盘占用未必立即下降。</p>
      <h2 class="page__title">文件存储</h2>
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
      <p>同一磁盘的可用空间不能相加。统计范围不含备份、数据库恢复日志和设备本地数据。</p>
    </template>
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
            :disabled-date="disableFuture" @update:model-value="reset" />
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
