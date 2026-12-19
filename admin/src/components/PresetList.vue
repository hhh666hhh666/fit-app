<script setup lang="ts">
import { Archive, ArchiveRestore, Download, Plus, Upload } from '@lucide/vue'

defineProps<{
  title: string; hint: string; total: number; page: number; pageSize: number
  selected: number; exporting: boolean; loading: boolean
}>()
defineEmits<{ create: []; import: []; export: []; clear: []; archive: [archived: boolean]; page: [page: number] }>()
</script>

<template>
  <section class="page">
    <div class="page__head">
      <div>
        <h1 class="page__title">{{ title }}</h1>
        <p class="page__hint">{{ hint }}</p>
      </div>
      <div class="actions">
        <el-button @click="$emit('import')"><Upload />导入</el-button>
        <el-button :loading="exporting" @click="$emit('export')"><Download v-if="!exporting" />导出</el-button>
        <el-button type="primary" @click="$emit('create')"><Plus />新增{{ title }}</el-button>
      </div>
    </div>

    <div class="card preset">
      <div class="preset__tools">
        <div class="toolbar" :class="{ 'is-hidden': selected }">
          <slot name="filters" />
        </div>
        <div v-if="selected" class="toolbar preset__selection">
          <strong aria-live="polite">已选 {{ selected }} 项</strong>
          <el-button link type="primary" @click="$emit('clear')">取消选择</el-button>
          <span class="toolbar__spacer" />
          <el-button :disabled="loading" @click="$emit('archive', true)"><Archive />下架</el-button>
          <el-button :disabled="loading" @click="$emit('archive', false)"><ArchiveRestore />上架</el-button>
        </div>
      </div>
      <slot />
      <div class="pager">
        <span class="page__hint">共 <b class="num">{{ total.toLocaleString('zh-CN') }}</b> 条</span>
        <el-pagination v-if="total > pageSize" layout="prev, pager, next, jumper" :pager-count="5"
          :page-size="pageSize" :total="total" :current-page="page" @current-change="n => $emit('page', n)" />
      </div>
    </div>
  </section>
</template>

<style lang="scss">
@use '@/app' as *;

.preset {
  .toolbar > .el-input { width: 260px; }
  .toolbar > .el-select { width: 180px; }
  .el-table__row { cursor: pointer; }
  .el-table__row:has(input:checked) td { background: $app-canvas; }
  .el-table__row td:first-child { cursor: default; }

  // 首次勾选后工具栏等高替换，避免把下一项从鼠标下方推走。
  &__tools {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    .toolbar { grid-area: 1 / 1; }
    .is-hidden { visibility: hidden; }
  }

  &__name {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: admin-space(1.5);
    .lucide { width: 15px; color: $admin-muted; }
  }

  &__sub {
    color: $admin-muted;
    font-size: px($text-sm);
    margin-top: admin-space(0.5);
    overflow-wrap: anywhere;
  }
}

@media (max-width: 760px) {
  .preset .toolbar > .el-input { width: 100%; }
  .preset .toolbar > .el-select { flex: 1 0 125px; }
}
</style>
