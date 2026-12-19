<script setup lang="ts">
import FtIcon from '@/components/FtIcon.vue'
</script>

<template>
  <view class="motion-badge">
    <FtIcon name="motion" :size="13" tone="inverse" />实况
  </view>
</template>

<style lang="scss" scoped>
.motion-badge {
  position: absolute;
  top: $motion-inset;
  left: $motion-inset;
  display: flex;
  align-items: center;
  gap: $motion-inset;
  padding: $motion-padding;
  border-radius: $radius-pill;
  color: $viewer-ink;
  background: $viewer-scrim;
  font-size: $text-xs;
  line-height: 1.6;
  pointer-events: none;
}
</style>
