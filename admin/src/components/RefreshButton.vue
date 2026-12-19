<script setup lang="ts">
import { RefreshCw } from '@lucide/vue'

defineProps<{ busy: boolean }>()
</script>

<template>
  <el-button :loading="busy"><RefreshCw v-if="!busy" />刷新</el-button>
</template>
