<script setup lang="ts">
// 一次执行是怎么触发的：说明行（静态页 triggerSummary(b).sub）。GitHub 流水线的手动触发没有分支信息
import type { BuildTriggerInfo } from '../api/pipeline'

defineProps<{ b: BuildTriggerInfo }>()
</script>

<template>
  <template v-if="b.artifact">手动触发 · 制品库 {{ b.artifact.repositoryName }}</template>
  <template v-else-if="b.github">自动触发 · GitHub{{ b.github.eventType === 'pull_request' && b.github.action ? ' · ' + b.github.action : '' }}</template>
  <template v-else-if="b.triggerOrigin === 'GITHUB'">GitHub 流水线 · 没有分支信息</template>
  <template v-else>Volcano 旧版来源</template>
</template>
