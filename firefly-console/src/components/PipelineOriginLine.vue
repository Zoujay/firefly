<script setup lang="ts">
// 流水线从哪里触发的一行说明（静态页的 pipelineOriginLine）。制品库来源要知道引用的制品库现在怎么样（repo，用
// lib/repos.ts 的 repoState 算）：读到了名字就显示名字；已经删除就说明不能再触发；制品库列表没读到（默认）时显示 repositoryId 的前 8 位
import type { PipelineDetail, PipelineSummary } from '../api/pipeline'
import type { RepoState } from '../lib/repos'

withDefaults(defineProps<{ p: PipelineSummary | PipelineDetail; repo?: RepoState }>(), { repo: 'unknown' })
</script>

<template>
  <template v-if="p.triggerOrigin === 'ARTIFACT'">
    <!-- 制品库被删除后不显示裸的 repositoryId：和触发页一样说明它已经不存在 -->
    <template v-if="repo === 'gone'"><span class="bad-t" style="margin-left:0">制品库已删除（ARTIFACT_REPOSITORY_NOT_FOUND）</span> · 不能再触发</template>
    <template v-else-if="p.originInfo.uploadName">制品库 <span class="mono">{{ repo === 'unknown' ? p.originInfo.repositoryId.slice(0, 8) + '…' : repo.name }}</span> · 只选 <span class="mono">{{ p.originInfo.uploadName }}</span> · 手动触发</template>
    <template v-else>制品库 <span class="mono">{{ repo === 'unknown' ? p.originInfo.repositoryId.slice(0, 8) + '…' : repo.name }}</span> · 库内全部制品 · 手动触发</template>
  </template>
  <!-- 接口不返回 GitHub 流水线监听哪些事件，这里不说 push 还是 pull_request，只说分支规则 -->
  <template v-else-if="p.triggerOrigin === 'GITHUB'">
    <template v-if="p.triggerMode !== 'AUTOMATIC'">GitHub · 只手动触发</template>
    <template v-else-if="p.triggerMatch === 'PREFIX'">GitHub · 分支前缀 <span class="mono">{{ p.branchPattern }}</span> 自动触发</template>
    <template v-else>GitHub · 分支 <span class="mono">{{ p.branchPattern }}</span>（精确匹配）自动触发</template>
  </template>
  <template v-else>Volcano 旧版来源 · 只能手动触发</template>
</template>
