<script setup lang="ts">
import { computed } from 'vue'
import { ChartNoAxesColumn } from '@lucide/vue'
import { count, type Item } from './analytics'

const props = defineProps<{ title: string; items: Item[]; unit?: string; limit?: number }>()
const peak = computed(() => Math.max(1, ...props.items.map(item => item.total)))
</script>

<template>
  <section class="card ranking">
    <div class="card__head">
      <h2 class="card__title">{{ title }}</h2>
      <span class="page__hint">{{ unit || '浏览量 PV' }}</span>
    </div>
    <ol v-if="items.length" class="ranking__list" :aria-label="title" :tabindex="limit ? undefined : 0">
      <li v-for="item in items.slice(0, limit)" :key="item.label" class="ranking__item">
        <span class="ranking__label">{{ item.label }}</span>
        <strong class="num">{{ count(item.total) }}</strong>
        <div class="track" aria-hidden="true"><div :style="{ width: item.total / peak * 100 + '%' }" /></div>
      </li>
    </ol>
    <div v-else class="ranking__empty page__hint"><ChartNoAxesColumn />这段时间暂无记录</div>
  </section>
</template>

<style scoped lang="scss">
@use '@/app' as *;

.ranking {
  display: flex;
  flex-direction: column;
}

.ranking__list {
  display: grid;
  align-content: space-evenly;
  gap: admin-space(4);
  padding: 0;
  margin: 0;
  list-style: none;
  flex: 1;
  max-height: 350px;
  overflow-y: auto;
}

.ranking__item {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  align-items: center;
  gap: admin-space(1.5) admin-space(3);

  .num { font-size: px($text-title); }
}

.ranking__label {
  color: $admin-secondary;
  overflow-wrap: anywhere;
}

.track {
  grid-column: 1 / -1;
  height: 6px;
  border-radius: px($radius-pill);
  background: $app-surface-2;

  div {
    height: 100%;
    background: $admin-chart-secondary;
    border-radius: inherit;
  }
}

.ranking__empty {
  display: flex;
  flex-direction: column;
  justify-content: center;
  align-items: center;
  flex: 1;
  min-height: 140px;
  gap: admin-space(3);
  .lucide { width: 32px; height: 32px; }
}
</style>
