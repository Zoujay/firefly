<script setup lang="ts">
// 部署记录原样的 JSON（静态页 data-act="raw" 和 "raw-all" 打开的对话框正文）：内容按打开那一刻复制好再传进来，对话框开着时不跟着变
import JsonHtml from '../../components/JsonHtml.vue'

defineProps<{ all: boolean; id: number; value: unknown }>()
</script>

<template>
  <p v-if="all" class="help" style="margin-bottom:10px">按 jobBuildId 升序、executionAttempt 降序排列，每个任务的第一条就是当前这一轮。</p>
  <p v-else class="help" style="margin-bottom:10px">字段和顺序与 <code>GET /pipeline-builds/{{ id }}/deployments</code> 一致。</p>
  <pre class="code" :style="all ? 'max-height:56vh' : 'max-height:52vh'"><JsonHtml :value="value" /></pre>
</template>
