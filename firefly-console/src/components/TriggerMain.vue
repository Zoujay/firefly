<script setup lang="ts">
// 一次执行是怎么触发的：主行（静态页 triggerSummary(b).main）。制品库来源显示制品名，GitHub 推送和 PR 显示分支和提交，
// 其余（GitHub 流水线的手动触发、旧版来源）都是“手动触发”
import type { BuildTriggerInfo } from '../mock/types'
import SnapBadge from './SnapBadge.vue'

defineProps<{ b: BuildTriggerInfo }>()
</script>

<template>
  <template v-if="b.artifact"><span class="art">{{ b.artifact.artifactName }}</span> <SnapBadge :a="b.artifact" /></template>
  <template v-else-if="b.trigger.kind === 'GITHUB'"><template v-if="b.trigger.event === 'pull_request'">PR #{{ b.trigger.pr }} → <span class="mono">{{ b.trigger.branch }}</span></template><template v-else>push 到 <span class="mono">{{ b.trigger.branch }}</span></template> <span class="id">{{ b.trigger.sha.slice(0, 7) }}</span></template>
  <template v-else>手动触发</template>
</template>
