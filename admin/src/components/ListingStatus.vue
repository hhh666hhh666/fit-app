<script setup lang="ts">
defineProps<{ archived: boolean }>()
</script>

<template>
  <span class="status" :class="{ 'status--archived': archived }">{{ archived ? '已下架' : '上架' }}</span>
</template>

<style scoped lang="scss">
@use '@/app' as *;

.status {
  display: inline-flex;
  align-items: center;
  gap: admin-space(1.5);
  color: $admin-success;
  white-space: nowrap;
  font-size: px($text-base);

  &::before {
    content: '';
    width: 7px;
    height: 7px;
    border-radius: px($radius-pill);
    background: currentColor;
  }

  &--archived { color: $admin-muted; }
}
</style>
