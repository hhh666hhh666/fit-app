<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { api } from '@/api'
import { stamp, useLoad } from './logs'

interface Cleanup { code: string; scheduled?: number; finished?: number; success?: number; count?: number }
interface Status {
  sampled: number; since: number; indexing: boolean; ready: boolean; dropped: number; receive: boolean
  capture?: { healthy: boolean; identity: boolean; dropped: number; since: number
    disk?: { used: number; free: number; sampled: number } }
  file: Cleanup; db: Cleanup
}
const outcomes: Record<string, string> = { OK:'成功', DISABLED:'未启用', TIMEOUT:'超时', FAILED:'失败', UNKNOWN:'未知，请检查调度' }
const time = (s?: number) => stamp(s && s * 1000)
const size = (bytes?: number) => bytes == null ? '未知' : (bytes / 1048576).toFixed(1) + ' MiB'
const status = ref<Status>()
const { busy, message, run } = useLoad()
function load() {
  void run(async () => {
    status.value = undefined
    status.value = await api.get<Status>('/admin/logs/status')
  })
}
onMounted(load)
</script>

<template>
  <div class="toolbar">
    <span class="page__hint">北京时间 · {{ status ? '查询于 ' + stamp(status.sampled) : '采集与巡检' }}</span>
    <span class="toolbar__spacer" />
    <el-button :loading="busy" @click="load">刷新</el-button>
  </div>
  <el-alert v-if="message" :title="message" type="warning" :closable="false" />
  <el-space v-if="status" direction="vertical" fill style="width:100%">
    <div class="card">
      <el-descriptions title="文件采集" :column="2" border>
        <el-descriptions-item label="追踪">{{ status.capture ? '开启' : '关闭' }}</el-descriptions-item>
        <el-descriptions-item label="身份采集">{{ status.capture?.identity ? '开启' : '关闭' }}</el-descriptions-item>
        <el-descriptions-item label="写入">{{ !status.capture ? '停采' : status.capture.healthy ? '正常' : '降级' }}</el-descriptions-item>
        <el-descriptions-item label="丢弃">{{ status.capture ? status.capture.dropped + ' 条，自 ' + stamp(status.capture.since) : '未知' }}</el-descriptions-item>
        <el-descriptions-item label="目录用量">{{ size(status.capture?.disk?.used) }}</el-descriptions-item>
        <el-descriptions-item label="卷可用">{{ size(status.capture?.disk?.free) }}</el-descriptions-item>
        <el-descriptions-item label="磁盘采样">{{ stamp(status.capture?.disk?.sampled) }}</el-descriptions-item>
      </el-descriptions>
    </div>
    <div class="card">
      <el-descriptions title="异常索引" :column="2" border>
        <el-descriptions-item label="巡检">{{ !status.indexing ? '未启用' : status.ready ? '通过' : '降级，已暂停读写' }}</el-descriptions-item>
        <el-descriptions-item label="起算时间">{{ stamp(status.since) }}</el-descriptions-item>
        <el-descriptions-item label="丢弃">{{ status.dropped }}</el-descriptions-item>
        <el-descriptions-item label="客户端上报配置">{{ status.receive ? '开启' : '关闭' }}</el-descriptions-item>
        <el-descriptions-item label="保留期限">默认永久</el-descriptions-item>
      </el-descriptions>
      <p class="page__hint">停写、重启和恢复可能留下缺口。计数仅覆盖本进程。</p>
    </div>
    <div class="card">
      <el-table :data="[{ name:'文件', ...status.file }, { name:'数据库', ...status.db }]">
        <el-table-column prop="name" label="巡检任务" />
        <el-table-column label="结果" min-width="150"><template #default="{ row }">{{ outcomes[row.code] }}</template></el-table-column>
        <el-table-column v-for="(label, key) in { scheduled:'计划时间', finished:'完成时间', success:'上次成功' }"
          :key="key" :label="label" min-width="174"><template #default="{ row }">{{ time(row[key]) }}</template></el-table-column>
        <el-table-column label="数量"><template #default="{ row }">{{ row.count ?? '未知' }}</template></el-table-column>
      </el-table>
    </div>
  </el-space>
</template>
