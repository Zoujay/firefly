<script setup lang="ts">
// 画布上的一个任务：名字和插件；还没有插件时是虚线框，提示“添加插件”。选中时描强调色，有显示出来的错误时描红。
// 点击由页面按 data-act="sel" 处理。名字和静态页一样经过 HTML 解析（见 html.ts）
import Icon from '../../components/Icon.vue'
import { htmlAttr, htmlText } from './html'
import type { PnxJob } from './pnx'

defineProps<{ j: PnxJob; on: boolean; bad: boolean; label: string }>()
</script>

<template>
  <button
    type="button"
    :class="['pe-job', { on, bad, d: j.pluginType === 'VOLCANO_DEPLOY', none: !j.pluginType }]"
    data-act="sel"
    :data-key="j.key"
    :aria-pressed="on"
    :aria-label="htmlAttr(label)"
    :title="htmlAttr(j.name || '未命名任务')"
  >
    <span v-if="j.name" class="pe-jn">{{ htmlText(j.name) }}</span>
    <span v-else class="pe-jn none">未命名任务</span>
    <span v-if="j.pluginType" class="pe-jp">
      <span>{{ j.pluginType === 'VOLCANO_DEPLOY' ? '部署' : '文本' }}</span>
      <code>{{ j.pluginType }}</code>
    </span>
    <span v-else class="pe-jp add"><Icon name="plus" />添加插件</span>
    <Icon v-if="bad" name="alert" class="pe-jbad" />
  </button>
</template>
