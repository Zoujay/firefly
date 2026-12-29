<script setup lang="ts">
// 画布下面的检查器：显示选中的阶段或任务的设置，什么也没选时给一句说明。
// 页面在选中的节点变化、结构变化（增删、移动、换插件、换触发来源、套用模板）时整块重新创建它（换 key），
// 所以这里在创建时按 key 找一次节点的位置；输入框的值只在创建时写进去（见 html.ts），之后的输入由表单上的监听写回草稿
import Icon from '../../components/Icon.vue'
import { usePnx } from './ctx'
import JobInspector from './JobInspector.vue'
import { nodeOf } from './pnx'
import StageInspector from './StageInspector.vue'

const { F, D } = usePnx()
const n = nodeOf(F, D.sel)
</script>

<template>
  <StageInspector v-if="n && n.kind === 'stage'" :si="n.si" :s="n.s" />
  <JobInspector v-else-if="n && n.kind === 'job'" :si="n.si" :ci="n.ci" :ji="n.ji" :j="n.j" :s="n.s" />
  <div v-else class="pe-empty">
    <Icon name="info" />
    <p>点画布上的阶段或任务，在这里修改它的名称和插件。用 <b>+</b> 在链尾添加任务，“并行任务链”添加一条同时运行的链，“添加阶段”在最后加一个阶段。</p>
  </div>
</template>
