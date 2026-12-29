<script setup lang="ts">
// 一次执行是怎么触发的：主行（静态页 triggerSummary(b).main）。制品库来源显示制品名，GitHub Webhook 触发的推送和 PR 显示分支和提交
// （服务端没有保存 PR 编号，所以只写“PR → 目标分支”），其余（GitHub 流水线的手动触发、旧版来源）都是“手动触发”
import type { BuildTriggerInfo } from '../api/pipeline'
import SnapBadge from './SnapBadge.vue'

defineProps<{ b: BuildTriggerInfo }>()
</script>

<template>
  <template v-if="b.artifact"><span class="art">{{ b.artifact.artifactName }}</span> <SnapBadge :a="b.artifact" /></template>
  <template v-else-if="b.github"><template v-if="b.github.eventType === 'pull_request'">PR → <span class="mono">{{ b.github.targetBranch }}</span></template><template v-else>push 到 <span class="mono">{{ b.github.sourceBranch }}</span></template><template v-if="b.github.headSha">{{ ' ' }}<span class="id">{{ b.github.headSha.slice(0, 7) }}</span></template></template>
  <template v-else>手动触发</template>
</template>
