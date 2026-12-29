<script setup lang="ts">
// 流水线从哪里触发的一行说明（静态页的 pipelineOriginLine）。和静态页拼 HTML 一样，制品库在生成这一行时查一次，
// 之后库被删除也不跟着变，等用到它的列表下一次重画时重新生成
import { repoById } from '../mock/derived'
import type { Pipeline } from '../mock/types'

const props = defineProps<{ p: Pipeline }>()
const repo = props.p.triggerOrigin === 'ARTIFACT' ? repoById(props.p.originInfo.repositoryId) : undefined
</script>

<template>
  <template v-if="p.triggerOrigin === 'ARTIFACT'">
    <!-- 制品库被删除后不显示裸的 repositoryId：和触发页一样说明它已经不存在 -->
    <template v-if="!repo"><span class="bad-t" style="margin-left:0">制品库已删除（ARTIFACT_REPOSITORY_NOT_FOUND）</span> · 不能再触发</template>
    <template v-else-if="p.originInfo.uploadName">制品库 <span class="mono">{{ repo.name }}</span> · 只选 <span class="mono">{{ p.originInfo.uploadName }}</span> · 手动触发</template>
    <template v-else>制品库 <span class="mono">{{ repo.name }}</span> · 库内全部制品 · 手动触发</template>
  </template>
  <!-- GET /pipeline 不返回监听哪些事件，这里不说 push 还是 pull_request，只说分支规则 -->
  <template v-else-if="p.triggerOrigin === 'GITHUB'">
    <template v-if="p.triggerMode !== 'AUTOMATIC'">GitHub · 只手动触发</template>
    <template v-else-if="p.triggerMatch === 'PREFIX'">GitHub · 分支前缀 <span class="mono">{{ p.branchPattern }}</span> 自动触发</template>
    <template v-else>GitHub · 分支 <span class="mono">{{ p.branchPattern }}</span>（精确匹配）自动触发</template>
  </template>
  <template v-else>Volcano 旧版来源 · 只能手动触发</template>
</template>
