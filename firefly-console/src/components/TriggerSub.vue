<script setup lang="ts">
// 一次执行是怎么触发的：说明行（静态页 triggerSummary(b).sub）
import { computed } from 'vue'
import { pipelineById } from '../mock/derived'
import type { BuildTriggerInfo } from '../mock/types'

const props = defineProps<{ b: BuildTriggerInfo }>()
const p = computed(() => pipelineById(props.b.pipelineId))
</script>

<template>
  <template v-if="b.artifact">手动触发 · 制品库 {{ b.artifact.repositoryName }}</template>
  <template v-else-if="b.trigger.kind === 'GITHUB'">自动触发 · GitHub{{ b.trigger.event === 'pull_request' ? ' · ' + b.trigger.action : '' }}</template>
  <template v-else-if="p && p.triggerOrigin === 'GITHUB'">GitHub 流水线 · 没有分支信息</template>
  <template v-else>Volcano 旧版来源</template>
</template>
