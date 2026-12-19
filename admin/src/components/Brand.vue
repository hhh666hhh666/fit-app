<script setup lang="ts">
import brand from '../../../frontend/src/static/favicon.svg'
</script>

<template>
  <span class="brand">
    <img :src="brand" width="36" height="36" alt="" />
    <span class="brand__name" translate="no">fit-app</span>
    <span class="brand__role">管理端</span>
  </span>
</template>

<style scoped lang="scss">
@use '@/app' as *;

.brand {
  display: inline-flex;
  align-items: center;
  gap: admin-space(2);
  white-space: nowrap;
  color: $admin-ink;
}

.brand__name {
  font: $weight-heavy px($text-2xl) $font-num;
  line-height: 1;
  letter-spacing: -0.035em;
}

.brand__role {
  font-size: px($text-base);
  color: $admin-muted;
}
</style>
