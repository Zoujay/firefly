<script setup lang="ts">
// 命令行文字（静态页的 cmdTextHtml）：URL 按“/”分段换行，长的十六进制串可以随处断开，其余每个词都保持完整；
// 放在 <pre> 里用，空白原样保留
import { computed } from 'vue'
import { cmdSegments } from '../lib/files'

const props = defineProps<{ text: string }>()
const segs = computed(() => cmdSegments(props.text))
</script>

<template>
  <template v-for="(s, i) in segs" :key="i">
    <wbr v-if="s.kind === 'wbr'">
    <span v-else-if="s.kind === 'span'" :class="s.cls">{{ s.text }}</span>
    <template v-else>{{ s.text }}</template>
  </template>
</template>
