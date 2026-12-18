<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '@/api'
import Ranking from './Ranking.vue'
import { useLoad } from './logs/logs'

interface Day { day: string; pv: number; uv: number; active: number; added: number }
interface Item { label: string; total: number }
interface Report {
  measured: string; firstEvent?: string; accounts: number; online: number
  visitors: number; ips: number; active: number; newcomers: number; trend: Day[]
  pages: Item[]; sources: Item[]; regions: Item[]; zones: Item[]; devices: Item[]; features: Item[]
  retention: { offset: number; eligible: number; returned: number }[]
  dropped: number
}

const route = useRoute()
const router = useRouter()
const tab = computed(() => route.params.tab || 'overview')
const data = ref<Report>()
const today = computed(() => data.value?.trend[data.value.trend.length - 1])
const days = ref(30)
const metrics = { pv: '浏览量 PV', uv: '访客 UV', active: '活跃用户', added: '新增用户' }
const metric = ref<keyof typeof metrics>('pv')
const peak = computed(() => Math.max(1, ...data.value?.trend.map(d => d[metric.value]) || []))
const { busy, message, run } = useLoad()
const covered = (d: Day) => metric.value === 'added' || (data.value?.firstEvent || '9999').slice(0, 10) <= d.day
const stats = computed(() => {
  const r = data.value
  const d = today.value
  if (!r || !d) return []
  if (tab.value === 'users') return [
    ['新增账号', r.trend.reduce((sum, row) => sum + row.added, 0)], ['活跃用户', r.active],
    ['活跃新用户', r.newcomers], ['活跃老用户', r.active - r.newcomers]
  ]
  if (tab.value === 'access') return [
    ['浏览量 PV', r.trend.reduce((sum, row) => sum + row.pv, 0)], ['访客 UV', r.visitors],
    ['独立 IP', r.ips], ['当前在线', r.online]
  ]
  return [['今日浏览量 PV', d.pv], ['今日访客 UV', d.uv], ['当前在线', r.online],
    ['注册用户总数', r.accounts], ['今日新增用户', d.added], ['今日活跃用户', d.active]]
})
watch(tab, t => { metric.value = t === 'users' ? 'active' : 'pv' }, { immediate: true })
function load() {
  void run(async () => {
    data.value = undefined
    data.value = await api.get<Report>('/admin/analytics', { days: days.value })
  })
}
onMounted(load)
</script>

<template>
  <section class="page" v-loading="busy">
    <div class="page__head">
      <h1 class="page__title">{{ tab === 'overview' ? '数据概览' : '数据分析' }}</h1>
      <el-button v-if="tab === 'overview'" link type="primary" @click="router.push('/analytics')">查看分析 ›</el-button>
    </div>
    <el-tabs v-if="tab !== 'overview'" :model-value="String(tab)" @tab-change="t => router.push('/analytics/' + t)">
      <el-tab-pane name="access" label="访问分析" />
      <el-tab-pane name="users" label="用户分析" />
      <el-tab-pane name="features" label="功能分析" />
    </el-tabs>
    <div class="toolbar">
      <el-radio-group v-model="days" :disabled="busy" aria-label="统计范围" @change="load">
        <el-radio-button :value="7">近 7 天</el-radio-button>
        <el-radio-button :value="30">近 30 天</el-radio-button>
      </el-radio-group>
      <span class="toolbar__spacer" />
      <span v-if="data" class="page__hint">北京时间 {{ data.measured.slice(0, 19).replace('T', ' ') }}</span>
      <el-button :loading="busy" @click="load">刷新</el-button>
    </div>
    <el-alert v-if="message" :title="message" type="warning" :closable="false" />
    <div v-if="data" class="report">
      <el-alert v-if="data.dropped" type="warning" :closable="false" :title="'本次启动已丢失 ' + data.dropped + ' 条接口记录，统计可能不完整'" />
      <template v-if="tab === 'features'">
        <Ranking title="功能使用排行" :items="data.features" />
        <p>按成功的新建请求计数，批量保存算一次。按计划训练统计所选时段内创建且仍保留的计划训练记录，可能与训练记录重叠。</p>
      </template>
      <template v-else>
        <el-row class="card">
          <el-col v-for="[title, value] in stats" :key="title" :xs="12" :sm="8" :lg="24 / stats.length">
            <el-statistic :title="String(title)" :value="Number(value)" />
          </el-col>
        </el-row>
        <section class="card">
          <div class="toolbar">
            <strong>每日趋势</strong><span class="toolbar__spacer" />
            <el-select v-model="metric" aria-label="趋势指标" style="width:140px">
              <el-option v-for="(label,key) in metrics" :key="key" :value="key" :label="label" />
            </el-select>
          </div>
          <div class="plot num" :aria-label="metrics[metric]">
            <el-tooltip v-for="(d,n) in data.trend" :key="d.day"
              :content="d.day + ' · ' + metrics[metric] + ' ' + (covered(d) ? d[metric] : '未采集')">
              <div class="column" tabindex="0" :aria-label="d.day + ' ' + (covered(d) ? d[metric] : '未采集')">
                <span v-if="(days === 7 || n === data.trend.findIndex(item => item[metric] === peak)) && covered(d)">{{ d[metric] }}</span>
                <div v-if="covered(d)" class="bar" :style="{height: (d[metric] / peak * 72) + '%'}" />
                <span v-else>–</span>
                <span class="date">{{ days === 7 || n % 6 === 2 ? days === 7 ? d.day.slice(8) + '日' : d.day.slice(5) : '' }}</span>
              </div>
            </el-tooltip>
          </div>
          <p>在线按近 5 分钟有前台活动的浏览器计。访客按浏览器去重，活跃用户按有页面浏览的登录账号去重。横线表示采集前，首日可能不完整。</p>
        </section>
        <div v-if="tab === 'access'" class="ranks">
          <Ranking title="页面排行" :items="data.pages" />
          <Ranking title="访问来源" :items="data.sources" />
          <Ranking title="设备分布" :items="data.devices" />
          <Ranking title="IP 国家与地区" :items="data.regions" />
          <Ranking title="设备时区" :items="data.zones" />
          <p>按浏览量排序，每组最多显示 50 项。地区根据 IPtoASN 离线库估算，设备时区由浏览器提供，均无法确定实际位置。</p>
        </div>
        <section v-if="tab === 'users'" class="card">
          <strong>新用户留存</strong>
          <p>仅统计采集期内注册且回访日已结束的账号。新老用户按是否在所选时段内注册区分。</p>
          <el-table :data="data.retention">
            <el-table-column label="回访日"><template #default="{row}">{{ row.offset === 1 ? '次日' : '7 天后' }}</template></el-table-column>
            <el-table-column label="可观察" prop="eligible" />
            <el-table-column label="已回访" prop="returned" />
            <el-table-column label="留存率">
              <template #default="{row}">{{ row.eligible ? (100 * row.returned / row.eligible).toFixed(1) + '%' : '暂无样本' }}</template>
            </el-table-column>
          </el-table>
        </section>
        <section class="card">
          <strong>每日明细</strong>
          <el-table :data="[...data.trend].reverse()" max-height="400" stripe>
            <el-table-column label="日期" prop="day" min-width="120" />
            <el-table-column v-for="(label,key) in metrics" :key="key" :label="label" align="right" min-width="110">
              <template #default="{row}">{{ key === 'added' || (data.firstEvent || '9999').slice(0,10) <= row.day ? row[key] : '–' }}</template>
            </el-table-column>
          </el-table>
        </section>
      </template>
    </div>
  </section>
</template>

<style scoped>
.report { display: grid; grid-template-columns: minmax(0, 1fr); gap: var(--el-component-size-small); }
.report > * { min-width: 0; }
.ranks { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 330px), 1fr)); gap: var(--el-component-size-small); }
.plot { display: flex; height: 210px; font-size: 12px; }
.column { flex: 1; min-width: 0; display: flex; flex-direction: column; justify-content: end; align-items: center; }
.bar { width: 62%; max-width: 48px; background: var(--el-color-primary); border-bottom: 1px solid var(--el-border-color); }
.column:hover, .column:focus-visible { background: var(--el-fill-color-light); }
.date { line-height: 2.4; min-height: 2.4em; white-space: nowrap; }
p { font-size: 14px; line-height: 1.6; color: var(--el-text-color-regular); }
</style>
