<script setup lang="ts">
// 模板卡片（静态页的 tplCards）：当前套用的模板高亮；Enter（键盘行）和点击都会套用（点击由页面处理）。
// 页面重画这一块（套用模板、清空草稿）时整组重新创建
import Icon from '../../components/Icon.vue'
import { PNX_TPL, TPL_IDS, type TplId } from './pnx'

defineProps<{ tpl: TplId | null; meta: Record<TplId, string> }>()
</script>

<template>
  <button
    v-for="id in TPL_IDS"
    :key="id"
    type="button"
    class="pnx-tpl"
    data-act="tpl"
    :data-tpl="id"
    :aria-pressed="tpl === id"
    :data-kbd-row="`tpl-${id}`"
    data-kbd-open
  >
    <span class="pnx-tpl-h">
      <span class="pnx-tpl-ico">
        <Icon :name="PNX_TPL[id].icon" />
      </span>
      <span class="pnx-tpl-t">{{ PNX_TPL[id].title }}</span>
      <span v-if="PNX_TPL[id].badge" class="pnx-tpl-b">{{ PNX_TPL[id].badge }}</span>
      <span class="pnx-tpl-on">
        <Icon v-if="tpl === id" name="check" />
      </span>
    </span>
    <span class="pnx-tpl-d">{{ PNX_TPL[id].desc }}</span>
    <span class="pnx-tpl-m">{{ meta[id] }}</span>
  </button>
</template>
