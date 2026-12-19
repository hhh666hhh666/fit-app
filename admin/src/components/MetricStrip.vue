<script setup lang="ts">
import type { Component } from 'vue'

defineProps<{
  items: { label: string; icon: Component; value: number | string | null }[]
}>()

const format = (value: number | string | null) => value?.toLocaleString('zh-CN') ?? '—'
</script>

<template>
  <dl class="card metrics" :class="{ 'metrics--six': items.length === 6, 'metrics--three': items.length === 3 }">
    <div v-for="item in items" :key="item.label" class="metric">
      <dt><component :is="item.icon" />{{ item.label }}</dt>
      <dd class="num" :class="{ 'is-long': format(item.value).length > 8 }">{{ format(item.value) }}</dd>
    </div>
  </dl>
</template>

<style scoped lang="scss">
@use '@/app' as *;

.metrics {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  padding-inline: 0;
  row-gap: admin-space(4);
}

.metrics--three { grid-template-columns: repeat(3, minmax(0, 1fr)); }
.metrics--six { grid-template-columns: repeat(6, minmax(0, 1fr)); }

.metric {
  padding-inline: admin-space(6);
  border-inline-start: 1px solid $app-line;
  min-width: 0;
  &:first-child { border: 0; }

  dt {
    display: flex;
    gap: admin-space(2);
    align-items: center;
    color: $admin-muted;
    font-size: px($text-base);
    white-space: nowrap;
  }
  dd {
    margin-top: admin-space(2);
    font-weight: $weight-heavy;
    font-size: px($text-3xl);
    line-height: 1.1;
    letter-spacing: -0.025em;
    overflow-wrap: anywhere;
    &.is-long { font-size: px($text-xl); }
  }
}

@media (max-width: 1280px) {
  .metric { padding-inline: admin-space(4); }
  .metric dt { gap: admin-space(1.5); }
}

@media (max-width: 1160px) {
  .metrics--six {
    grid-template-columns: repeat(3, minmax(0, 1fr));
    .metric:nth-child(4) { border: 0; }
  }
}

@media (max-width: 620px) {
  .metrics:not(.metrics--three) {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    .metric:nth-child(odd) { border: 0; }
    .metric:nth-child(even) { border-left: 1px solid $app-line; }
  }
  .metric dd { font-size: px($text-2xl); }

  .metrics--three {
    grid-template-columns: minmax(0, 1fr);
    row-gap: admin-space(3);
    .metric {
      display: flex;
      align-items: center;
      justify-content: space-between;
      flex-wrap: wrap;
      gap: admin-space(2);
      border: 0;
      margin-inline: admin-space(4);
      padding: 0;
      + .metric {
        border-top: 1px solid $app-line;
        padding-top: admin-space(3);
      }
    }
    dd { font-size: px($text-lg); margin: 0; }
  }
}
</style>
