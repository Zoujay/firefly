<script setup lang="ts">
// 部署记录原样的 JSON（静态页 data-act="raw" 和 "raw-all" 打开的对话框正文）：一条记录是从页面这一刻的数据里复制的，
// 完整的响应是点按钮时读到的 GET /pipeline-builds/{id}/deployments；都在打开时传进来，对话框开着时不跟着变
import JsonHtml from '../../components/JsonHtml.vue'

defineProps<{ all: boolean; id: number; value: unknown }>()
</script>

<template>
  <p v-if="all" class="help" style="margin-bottom:10px">按 jobBuildId 升序、executionAttempt 降序排列，每个任务的第一条就是当前这一轮。</p>
  <p v-else class="help" style="margin-bottom:10px">字段和顺序与 <code>GET /pipeline-builds/{{ id }}/deployments</code> 一致。</p>
  <pre class="code" :style="all ? 'max-height:56vh' : 'max-height:52vh'"><JsonHtml :value="value" /></pre>
</template>
