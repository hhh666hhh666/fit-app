<script setup lang="ts" generic="T extends { id: number; name: string }">
import { watch } from 'vue'

const props = defineProps<{ rows: T[] }>()
const selected = defineModel<T[]>({ required: true })

// 批量上下架只针对当前页。换页或筛选结果更新后不能继续选中旧行。
watch(() => props.rows, () => { selected.value = [] })
</script>

<template>
  <el-table-column column-key="selection" width="44" align="center">
    <template #header>
      <input type="checkbox" aria-label="全选当前页" :disabled="!rows.length"
        :checked="!!rows.length && selected.length === rows.length"
        :indeterminate="!!selected.length && selected.length < rows.length"
        @change="selected = selected.length === rows.length ? [] : rows.slice()" />
    </template>
    <template #default="{ row }">
      <input v-model="selected" type="checkbox" :aria-label="'选择' + row.name" :value="row" @click.stop />
    </template>
  </el-table-column>
</template>

<style scoped lang="scss">
@use '@/app' as *;

input {
  margin: 0;
  width: 17px;
  height: 17px;
  vertical-align: middle;
  accent-color: $admin-chart;
  cursor: pointer;
}
</style>
