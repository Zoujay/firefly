<script setup lang="ts">
// 结构预览里的一个任务节点：名字和插件类型（部署任务的类型标签换个颜色），点过提交以后有错误的描红；
// 名字和静态页一样经过 HTML 解析（见 html.ts）
import { htmlAttr, htmlText } from './html'
import type { PnxJob } from './pnx'

defineProps<{ j: PnxJob; sel: string; bad: boolean }>()
</script>

<template>
  <button
    type="button"
    :class="['pnx-job', { d: j.pluginType === 'VOLCANO_DEPLOY', bad }]"
    :data-pnx-focus="sel"
    :title="htmlAttr(`${j.name || '未命名任务'} · ${j.pluginType}`)"
  >
    <span class="pnx-job-n">
      <template v-if="j.name">{{ htmlText(j.name) }}</template>
      <i v-else>未命名任务</i>
    </span>
    <span class="pnx-job-t">{{ j.pluginType }}</span>
  </button>
</template>
