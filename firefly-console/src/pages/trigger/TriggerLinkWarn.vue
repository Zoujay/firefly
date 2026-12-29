<script setup lang="ts">
// 链接里带的制品（?artifact=）用不上时的提示（静态页 artStep 里的 warn，内容是 st.linkErr）
import Icon from '../../components/Icon.vue'
import type { LinkErr } from './view'

defineProps<{ e: LinkErr }>()
</script>

<template>
  <div class="callout warn tgx-from">
    <Icon name="alert" />
    <div class="co-d">
      <template v-if="e.kind === 'origin'"><b>{{ e.name }}</b> 的触发源不是制品库，用不上链接里的制品 <span class="mono">{{ e.art }}</span>。</template>
      <template v-else>链接里的制品 <span class="mono">{{ e.art }}</span>{{ ` 不能用来触发这条流水线：${e.why}。请在下面重新选一个。` }}</template>
    </div>
  </div>
</template>
