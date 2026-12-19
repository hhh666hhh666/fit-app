<script setup lang="ts">
import { useRouter } from 'vue-router'
import { onMounted, onUnmounted } from 'vue'
import { getToken } from '@/api'
import PageTabs from '@/components/PageTabs.vue'

const tabs = { overview: '日志概览', errors: '异常管理', requests: '请求查询', performance: '接口性能', status: '系统状态' }
const router = useRouter()
const token = getToken()
function checkSession() {
  if (token !== getToken()) void router.replace('/login')
}
onMounted(() => window.addEventListener('storage', checkSession))
onUnmounted(() => window.removeEventListener('storage', checkSession))
</script>

<template>
  <section class="page">
    <div class="page__head"><h1 class="page__title">日志中心</h1></div>
    <PageTabs base="/logs" :tabs="tabs" label="日志中心" />
    <router-view />
  </section>
</template>
