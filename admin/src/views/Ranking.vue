<script setup lang="ts">
defineProps<{ title: string; items: { label: string; total: number }[] }>()
</script>

<template>
  <section class="card">
    <div class="toolbar"><strong>{{ title }}</strong><span class="toolbar__spacer" />次数</div>
    <el-empty v-if="!items.length" description="这段时间暂无记录" :image-size="56" />
    <el-row v-for="item in items" :key="item.label" align="middle" class="ranking">
      <el-col :span="11" class="label">{{ item.label }}</el-col>
      <el-col :span="10">
        <el-progress :percentage="100 * item.total / Math.max(1, items[0].total)" :show-text="false" />
      </el-col>
      <el-col :span="3" class="num">{{ item.total }}</el-col>
    </el-row>
  </section>
</template>

<style scoped>
.ranking { min-height: 34px; font-size: 14px; }
.label { overflow-wrap: anywhere; }
.num { text-align: right; }
</style>
