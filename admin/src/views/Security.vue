<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useRoute, useRouter } from 'vue-router'
import { Info, Monitor, Search } from '@lucide/vue'
import PageTabs from '@/components/PageTabs.vue'
import { api, getToken } from '@/api'

interface Entry {
  id: number; time: string; ip: string; actor?: number; action: string
  code: number; target?: string; hits: number; blocked: boolean
}
interface Page { current: string; rows: Entry[]; next?: number }

const tabs = { logins: '登录记录', audit: '操作审计', alerts: '异常访问', access: 'IP 访问记录', blocks: 'IP 黑名单' }
const router = useRouter()
const route = useRoute()
const tab = computed(() => String(route.params.tab))
const days = ref(7)
const ip = ref('')
const applied = ref('')
const data = ref<Page>()
const cursors = ref<number[]>([])
const busy = ref(false)
const saving = ref(false)
const failed = ref(false)
const token = getToken()
let sequence = 0

function clearSession() {
  if (token === getToken()) return
  sequence++
  data.value = undefined
  void router.replace('/login')
}
window.addEventListener('storage', clearSession)
onUnmounted(() => {
  sequence++
  window.removeEventListener('storage', clearSession)
})

async function load(stack: number[] = []) {
  if (!route.path.startsWith('/security/') || !(tab.value in tabs) || token !== getToken()) return
  const id = ++sequence
  busy.value = true
  failed.value = false
  data.value = undefined
  if (!stack.length) applied.value = ip.value.trim()
  try {
    const page = await api.post<Page>('/admin/security/query', {
      tab: tab.value, days: days.value, ip: applied.value, before: stack[stack.length - 1]
    })
    if (id === sequence && token === getToken()) {
      data.value = page
      cursors.value = stack
    }
  } catch {
    if (id === sequence) failed.value = true
  } finally {
    if (id === sequence) busy.value = false
  }
}

async function change(value: string, blocked: boolean) {
  const target = value.trim()
  if (!target || saving.value) return
  const verb = blocked ? '封禁' : '解封'
  try {
    await ElMessageBox.confirm(blocked
      ? '该地址的所有用户将无法调用本站 API，直到管理员解封。共享网络下可能影响多人。'
      : '该地址将可以重新访问本站 API。', verb + ' ' + target + '？',
    { type: 'warning', confirmButtonText: verb, cancelButtonText: '取消' })
  } catch { return }
  if (token !== getToken() || !data.value) return
  saving.value = true
  try {
    await api.post('/admin/security/block', { ip: target, blocked })
    ElMessage.success('已' + verb + ' ' + target)
    ip.value = ''
    await load()
  } catch { /* api 已提示 */ }
  finally { saving.value = false }
}
watch(tab, () => {
  if (!route.path.startsWith('/security/')) return
  ip.value = ''
  void load()
}, { immediate: true })
</script>

<template>
  <section class="page">
    <div class="page__head">
      <h1 class="page__title">安全中心</h1>
      <span v-if="data?.current" class="current-ip"><Monitor />当前 IP <b class="num">{{ data.current }}</b></span>
    </div>
    <PageTabs base="/security" :tabs="tabs" label="安全中心" />
    <div class="card">
      <div class="toolbar">
        <el-radio-group v-if="tab !== 'blocks'" v-model="days" aria-label="查询范围" @change="load()">
          <el-radio-button :value="7">近 7 天</el-radio-button>
          <el-radio-button :value="30">近 30 天</el-radio-button>
        </el-radio-group>
        <el-input v-model="ip" style="width:min(100%,300px)" maxlength="45" clearable placeholder="输入完整 IPv4 或 IPv6 地址"
          autocomplete="off" aria-label="IP 地址" @clear="load()" @keyup.enter="load()" />
        <el-button :loading="busy" type="primary" @click="load()"><Search v-if="!busy" />查询</el-button>
        <template v-if="tab === 'blocks'">
          <span class="toolbar__spacer" />
          <el-button :disabled="!ip.trim() || !data?.current || saving" type="danger" plain @click="change(ip, true)">封禁此 IP</el-button>
        </template>
      </div>
      <div class="note">
        <Info />
        <span v-if="tab === 'alerts'">按北京时间每 10 分钟分组。登录失败达到 5 次、访问达到 120 次或命中黑名单时提示，次数为组内总记录数。</span>
        <span v-else-if="tab === 'audit'">管理端请求与业务写操作，按接口模板记录。账号栏为内部编号。</span>
        <span v-else-if="tab === 'blocks'">封禁立即生效，范围为后端 API。静态页面仍可打开。</span>
        <span v-else-if="tab === 'logins'">包含注册和登录请求。未确认身份的请求不显示账号。</span>
        <span v-else>页面浏览与接口请求按时间倒序显示。仅管理员可见完整 IP。</span>
      </div>
      <el-alert v-if="failed" type="error" :closable="false" title="查询失败，请检查地址或重新查询" />
      <el-alert v-if="data && !data.current" type="warning" :closable="false" title="未获得有效来源 IP，请核对反向代理。已暂停新增封禁。" />
      <el-skeleton v-if="busy" animated :rows="6" />
      <el-table v-if="data" :data="data.rows" empty-text="没有符合条件的记录">
        <el-table-column label="北京时间" width="175">
          <template #default="{row}"><span class="num">{{ row.time.replace('T', ' ').slice(0,19) }}</span></template>
        </el-table-column>
        <el-table-column label="来源 IP" min-width="155">
          <template #default="{row}"><span class="num">{{ row.ip || '未知' }}</span></template>
        </el-table-column>
        <template v-if="tab !== 'blocks'">
          <el-table-column v-if="tab !== 'alerts'" label="账号" width="80">
            <template #default="{row}">{{ row.actor ? '#' + row.actor : '—' }}</template>
          </el-table-column>
          <el-table-column label="事件" min-width="210">
            <template #default="{row}">{{ row.action }} {{ row.target }}</template>
          </el-table-column>
          <el-table-column v-if="tab === 'alerts'" prop="hits" label="次数" width="85" align="right" />
          <el-table-column v-else label="结果" width="110">
            <template #default="{row}">
              <el-text :type="row.code ? 'danger' : 'success'">{{ row.code ? '失败 ' + row.code : '成功' }}</el-text>
            </template>
          </el-table-column>
        </template>
        <el-table-column label="操作" width="80" align="center" fixed="right">
          <template #default="{row}">
            <el-tag v-if="row.ip && row.ip === data?.current" size="small" type="info">本机</el-tag>
            <el-button v-else-if="row.ip" link :disabled="saving || (!data?.current && !row.blocked)"
              :type="row.blocked ? 'primary' : 'danger'" @click="change(row.ip, !row.blocked)">
              {{ row.blocked ? '解封' : '封禁' }}
            </el-button>
          </template>
        </el-table-column>
      </el-table>
      <div v-if="data" class="toolbar pagination">
        <span class="toolbar__spacer" />
        <el-button :disabled="!cursors.length" @click="load(cursors.slice(0,-1))">上一页</el-button>
        第 {{ cursors.length + 1 }} 页
        <el-button :disabled="!data.next" @click="data?.next && load([...cursors, data.next])">下一页</el-button>
      </div>
    </div>
  </section>
</template>

<style scoped lang="scss">
@use '@/app' as *;

.current-ip {
  display: inline-flex;
  align-items: center;
  gap: admin-space(2);
  color: $admin-muted;
  font-size: px($text-base);
  white-space: nowrap;
  .num {
    color: $admin-secondary;
    font-size: px($text-md);
    white-space: normal;
    overflow-wrap: anywhere;
  }
}

.note { margin-bottom: admin-space(4); }
.pagination { color: $admin-muted; font-size: px($text-base); }
</style>
