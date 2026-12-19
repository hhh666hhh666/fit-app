<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { Search } from '@lucide/vue'
import { api } from '@/api'
import { timeText, type UserRow } from '@/types'

// 用户列表（只读，ADR 0048）：注册口子开着、没有风控，这是发现陌生账号最便宜的办法。
// 禁用和删除这次不做（docs/todo/2026-11-04-TODO-管理端后续.md）。

const rows = ref<UserRow[]>([])
const loading = ref(false)

const query = ref('')
const filtered = computed(() => {
  const term = query.value.trim().toLowerCase()
  if (!term) return rows.value
  return rows.value.filter(row => String(row.id) === term || row.username.toLowerCase().includes(term)
    || row.nickname?.toLowerCase().includes(term))
})

onMounted(async () => {
  loading.value = true
  try {
    rows.value = await api.get<UserRow[]>('/admin/users')
  } catch {
    // api 层已经提示
  } finally {
    loading.value = false
  }
})
</script>

<template>
  <section class="page">
    <div class="page__head">
      <div>
        <h1 class="page__title">用户</h1>
        <p class="page__hint">只读。最近记录取训练开始时间和饮食条目创建时间中较晚的一项。</p>
      </div>
    </div>
    <div class="card">
      <div class="toolbar">
        <el-input v-model="query" clearable placeholder="搜索用户名、昵称或 ID" aria-label="搜索用户名、昵称或 ID"
          autocomplete="off" style="width: 300px">
          <template #prefix><Search /></template>
        </el-input>
        <span class="toolbar__spacer" />
        <span v-if="!loading" class="page__hint" aria-live="polite">
          {{ query.trim() ? '匹配 ' + filtered.length + ' 人，共' : '共' }} {{ rows.length }} 人
        </span>
      </div>
      <el-table v-loading="loading" :data="filtered" row-key="id" empty-text="没有匹配的用户" max-height="max(410px, 100dvh - 256px)">
        <el-table-column prop="id" label="ID" width="72" />
        <el-table-column label="用户名" min-width="180">
          <template #default="{ row }">
            <div class="user">
              <span class="avatar" aria-hidden="true">{{ Array.from(row.username as string)[0]?.toUpperCase() }}</span>
              <strong>{{ row.username }}</strong>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="昵称" min-width="110">
          <template #default="{ row }">{{ row.nickname || '—' }}</template>
        </el-table-column>
        <el-table-column label="身份" width="88">
          <template #default="{ row }">
            <el-tag v-if="row.admin" size="small">管理员</el-tag>
            <span v-else>用户</span>
          </template>
        </el-table-column>
        <el-table-column label="注册时间" min-width="150">
          <template #default="{ row }">{{ timeText(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="训练次数" width="94" align="right">
          <template #default="{ row }"><span class="num">{{ row.workoutCount }}</span></template>
        </el-table-column>
        <el-table-column label="饮食条目" width="94" align="right">
          <template #default="{ row }"><span class="num">{{ row.mealCount }}</span></template>
        </el-table-column>
        <el-table-column label="最近记录" min-width="150" align="right">
          <template #default="{ row }">{{ timeText(row.lastRecordAt) }}</template>
        </el-table-column>
      </el-table>
    </div>
  </section>
</template>

<style scoped lang="scss">
@use '@/app' as *;

.user {
  display: flex;
  align-items: center;
  gap: admin-space(3);
  color: $admin-ink;
}
</style>
