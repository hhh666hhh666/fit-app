<script setup lang="ts">
import { useRoute, useRouter } from 'vue-router'
import { onMounted, onUnmounted } from 'vue'
import { getToken } from '@/api'

const route = useRoute()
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
    <h1 class="page__title">日志中心</h1>
    <el-tabs :model-value="route.path" @tab-change="name => router.push(String(name))">
      <el-tab-pane label="日志概览" name="/logs/overview" />
      <el-tab-pane label="异常管理" name="/logs/errors" />
      <el-tab-pane label="请求查询" name="/logs/requests" />
      <el-tab-pane label="接口性能" name="/logs/performance" />
      <el-tab-pane label="系统状态" name="/logs/status" />
    </el-tabs>
    <router-view />
  </section>
</template>
