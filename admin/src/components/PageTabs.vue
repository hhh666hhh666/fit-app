<script setup lang="ts">
defineProps<{ base: string; tabs: Record<string, string>; label: string }>()
</script>

<template>
  <nav class="page-tabs" :aria-label="label">
    <router-link v-for="(title, key) in tabs" :key="key" :to="base + '/' + key">{{ title }}</router-link>
  </nav>
</template>

<style lang="scss" scoped>
@use '@/app' as *;

.page-tabs {
  display: flex;
  gap: admin-space(7);
  border-bottom: 1px solid $app-line;
  margin: admin-space(-2) 0 admin-space(5);
  overflow-x: auto;

  a {
    flex: none;
    display: grid;
    align-items: center;
    min-height: 44px;
    padding: admin-space(2) admin-space(1);
    color: $admin-muted;
    font-size: px($text-title);
    border-bottom: 2px solid transparent;
    outline-offset: -2px;
    &:hover { color: $admin-ink; }
    &[aria-current='page'] {
      font-weight: $weight-bold;
      color: $admin-ink;
      border-color: $admin-ink;
    }
  }
}

@media (max-width: 760px) {
  .page-tabs {
    flex-wrap: wrap;
    gap: 0 admin-space(2);
    margin-bottom: admin-space(4);
    a { font-size: px($text-md); }
  }
}
</style>
