<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  Activity, ArrowRight, Clock3, Eye, Info, MonitorSmartphone, Radio, UserRoundCheck,
  UserRoundPlus, UsersRound
} from '@lucide/vue'
import { api } from '@/api'
import MetricStrip from '@/components/MetricStrip.vue'
import PageTabs from '@/components/PageTabs.vue'
import RefreshButton from '@/components/RefreshButton.vue'
import { count, metrics, valueOf, type Day, type Metric, type Report } from './analytics'
import Ranking from './Ranking.vue'
import TrendChart from './TrendChart.vue'
import { useLoad } from './logs/logs'

const route = useRoute()
const router = useRouter()
const tabs = { access: '访问分析', users: '用户分析', features: '功能分析' }
const tab = computed(() => String(route.params.tab || 'overview'))
const data = ref<Report>()
const days = ref(30)
const metric = ref<Metric>('pv')
const { busy, message, run } = useLoad()
const stats = computed(() => {
  const r = data.value
  if (!r) return []
  const today = r.trend[r.trend.length - 1]
  if (tab.value === 'users') return [
    { label: '新增账号', value: r.trend.reduce((sum, row) => sum + row.added, 0), icon: UserRoundPlus },
    { label: '活跃用户', value: r.firstEvent ? r.active : null, icon: Activity },
    { label: '活跃新用户', value: r.firstEvent ? r.newcomers : null, icon: UserRoundCheck },
    { label: '活跃老用户', value: r.firstEvent ? r.active - r.newcomers : null, icon: UsersRound }
  ]
  if (tab.value === 'access') return [
    { label: '浏览量 PV', value: r.firstEvent ? r.trend.reduce((sum, row) => sum + row.pv, 0) : null, icon: Eye },
    { label: '访客 UV', value: r.firstEvent ? r.visitors : null, icon: UsersRound },
    { label: '独立 IP', value: r.firstEvent ? r.ips : null, icon: MonitorSmartphone },
    { label: '当前在线', value: r.online, icon: Radio }
  ]
  if (!today) return []
  return [
    { label: '今日浏览量 PV', value: valueOf(today, 'pv', r.firstEvent), icon: Eye },
    { label: '今日访客 UV', value: valueOf(today, 'uv', r.firstEvent), icon: UsersRound },
    { label: '今日活跃用户', value: valueOf(today, 'active', r.firstEvent), icon: Activity },
    { label: '今日新增用户', value: today.added, icon: UserRoundPlus },
    { label: '当前在线', value: r.online, icon: Radio },
    { label: '注册用户总数', value: r.accounts, icon: UserRoundCheck }
  ]
})
const details = computed(() => data.value?.trend.slice().reverse() ?? [])

watch(tab, t => { metric.value = t === 'users' ? 'active' : 'pv' }, { immediate: true })

function load() {
  void run(async active => {
    data.value = undefined
    const report = await api.get<Report>('/admin/analytics', { days: days.value })
    if (active()) data.value = report
  })
}
onMounted(load)
</script>

<template>
  <section class="page" :aria-busy="busy">
    <div class="page__head">
      <div>
        <h1 class="page__title">{{ tab === 'overview' ? '数据概览' : '数据分析' }}</h1>
        <p class="page__hint stamp">
          <Clock3 />
          <template v-if="data">北京时间 {{ data.measured.slice(0, 19).replace('T', ' ') }} 更新</template>
          <template v-else>{{ busy ? '正在加载数据…' : '数据加载失败' }}</template>
        </p>
      </div>
      <div class="actions">
        <el-radio-group v-model="days" :disabled="busy" aria-label="统计范围" @change="load">
          <el-radio-button :value="7">近 7 天</el-radio-button>
          <el-radio-button :value="30">近 30 天</el-radio-button>
        </el-radio-group>
        <RefreshButton :busy="busy" @click="load" />
        <el-button v-if="tab === 'overview'" type="primary" @click="router.push('/analytics/access')">
          查看分析<ArrowRight />
        </el-button>
      </div>
    </div>
    <PageTabs v-if="tab !== 'overview'" base="/analytics" :tabs="tabs" label="数据分析" />
    <el-alert v-if="message" :title="message" type="warning" :closable="false" />
    <div v-if="busy" class="stack" aria-hidden="true">
      <el-skeleton class="card" :rows="2" animated />
      <el-skeleton class="card" :rows="8" animated />
    </div>
    <div v-if="data" class="stack">
      <el-alert v-if="data.dropped" type="warning" :closable="false" :title="'本次启动已丢失 ' + data.dropped + ' 条接口记录，统计可能不完整'" />
      <template v-if="tab === 'features'">
        <Ranking title="功能使用排行" :items="data.features" unit="次数" />
        <p class="note"><Info />按成功的新建请求计数，批量保存算一次。按计划训练统计所选时段内创建且仍保留的计划训练记录，可能与训练记录重叠。</p>
      </template>
      <template v-else>
        <MetricStrip v-if="stats.length" :items="stats" />
        <div class="insights">
          <section class="card trend">
            <div class="card__head">
              <h2 class="card__title">每日趋势</h2>
              <el-radio-group v-model="metric" aria-label="趋势指标">
                <el-radio-button v-for="(label, key) in metrics" :key="key" :value="key" :aria-label="label">
                  {{ label.split(' ')[0] }}
                </el-radio-button>
              </el-radio-group>
            </div>
            <TrendChart :days="data.trend" :first-event="data.firstEvent" :metric="metric" />
            <p v-if="!data.firstEvent || data.firstEvent.slice(0,10) >= data.trend[0]?.day" class="note">
              <Info />采集前的访问数据留空，首日可能不完整。新增用户按注册时间统计。
            </p>
          </section>
          <Ranking v-if="tab === 'overview'" title="热门页面" :items="data.pages" :limit="5" />
          <Ranking v-else-if="tab === 'access'" title="设备分布" :items="data.devices" />
          <section v-else class="card retention">
            <h2 class="card__title">新用户留存</h2>
            <div v-for="r in data.retention" :key="r.offset" class="retention__line">
              <div>
                <strong>{{ r.offset === 1 ? '次日' : '7 天后' }}</strong>
                <p class="page__hint">可观察 {{ count(r.eligible) }} 人，已回访 {{ count(r.returned) }} 人</p>
              </div>
              <b class="num">{{ r.eligible ? (100 * r.returned / r.eligible).toFixed(1) + '%' : '暂无样本' }}</b>
            </div>
            <p class="page__hint">仅统计采集期内注册且回访日已结束的账号。新老用户按是否在所选时段内注册区分。</p>
          </section>
        </div>
        <template v-if="tab === 'access'">
          <div class="ranks">
            <Ranking title="页面排行" :items="data.pages" />
            <Ranking title="访问来源" :items="data.sources" />
            <Ranking title="IP 国家与地区" :items="data.regions" />
            <Ranking title="设备时区" :items="data.zones" />
          </div>
          <p class="note"><Info />按浏览量排序，每组最多显示 50 项。地区根据 IPtoASN 离线库估算，设备时区由浏览器提供，均无法确定实际位置。</p>
        </template>
        <section class="card">
          <div class="card__head">
            <h2 class="card__title">每日明细</h2>
            <span class="page__hint">近 {{ days }} 天 · 按日期倒序</span>
          </div>
          <el-table :data="details" max-height="420" row-key="day" empty-text="暂无每日数据">
            <el-table-column label="日期" prop="day" min-width="128">
              <template #default="{ row }"><time :datetime="row.day">{{ row.day }}</time></template>
            </el-table-column>
            <el-table-column v-for="(label, key) in metrics" :key="key" :label="label" align="right" min-width="108">
              <template #default="{ row }">
                <span class="num">{{ count(valueOf(row as Day, key, data.firstEvent)) }}</span>
              </template>
            </el-table-column>
          </el-table>
          <p class="page__hint">在线按近 5 分钟有前台活动的浏览器计。访客按浏览器去重，活跃用户按有页面浏览的登录账号去重。横线表示未采集。</p>
        </section>
      </template>
    </div>
  </section>
</template>

<style scoped lang="scss">
@use '@/app' as *;

.insights, .ranks {
  display: grid;
  gap: admin-space(5);
  grid-template-columns: minmax(0, 2fr) minmax(300px, 1fr);
}

.ranks {
  grid-template-columns: repeat(2, minmax(0, 1fr));
  align-items: start;
}

.trend { display: flex; flex-direction: column; }
.trend .el-radio-button :deep(.el-radio-button__inner) { font-size: px($text-base); padding-inline: admin-space(3); }
.trend .note { margin-top: admin-space(2); }

.retention {
  display: grid;
  gap: admin-space(3);
}

.retention__line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: admin-space(2);
  border-bottom: 1px solid $app-line;
  padding-block: admin-space(3);
  .num { font-size: px($text-xl); }
}

@media (max-width: 1160px) {
  .insights { grid-template-columns: minmax(0, 1.75fr) minmax(254px, 1fr); }
}

@media (max-width: 820px) {
  .insights, .ranks {
    grid-template-columns: minmax(0, 1fr);
    gap: admin-space(3.5);
  }
}

@media (max-width: 620px) {
  .trend .el-radio-button :deep(.el-radio-button__inner) {
    font-size: px($text-sm);
    padding-inline: admin-space(2);
  }
}
</style>
