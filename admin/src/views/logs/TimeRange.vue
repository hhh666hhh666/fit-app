<script setup lang="ts">
import { useNarrow } from '@/useNarrow'
import { calendarPopup } from '@/components/calendar'

const range = defineModel<string[]>({ required: true })
const narrow = useNarrow()
</script>

<template>
  <el-date-picker v-model="range" type="datetimerange" value-format="YYYY-MM-DD HH:mm:ss"
    :single-panel="narrow" :clearable="false" range-separator="至" start-placeholder="开始时间" end-placeholder="结束时间"
    :id="['log-start', 'log-end']" popper-class="log-calendar" :popper-options="calendarPopup" />
</template>

<style lang="scss">
@use '@/app' as *;

.log-filters .el-range-editor.el-date-editor {
  flex-grow: 1;
  min-width: 0;
  width: 384px;
  .el-range-input { width: 45%; }
}

@media (max-width: 760px) {
  .log-calendar.el-popper {
    max-width: calc(100vw - #{admin-space(4)});
    .el-picker-panel { max-width: 100%; }
    .el-picker-panel__body { min-width: 0; }
    .el-date-range-picker.single-panel .el-picker-panel__content {
      width: auto;
      margin: admin-space(3);
    }
    .el-date-range-picker__time-header {
      .el-date-range-picker__editors-wrap { display: flex; }
      .el-date-range-picker__time-picker-wrap { flex: 1; min-width: 0; }
      .el-icon { display: none; }
    }
    .el-picker-panel__body-wrapper { max-height: 56vh; overflow-y: auto; }
  }

  .log-filters .el-range-editor.el-date-editor {
    display: grid;
    grid-template-columns: auto minmax(0, 1fr);
    height: auto;
    padding: admin-space(1.5) admin-space(3);
    gap: 0 admin-space(2);

    .el-range-input {
      width: 100%;
      text-align: left;
      grid-column: 2;
    }
    .el-range-separator { padding: 0; width: auto; }
    .el-range__close-icon { display: none; }
  }
}
</style>
