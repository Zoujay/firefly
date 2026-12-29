<script setup lang="ts">
// 时长放进不换行的 span（静态页的 durHtml）：中文字之间本来可以断开（“小”/“时”）
import { fmtDur } from '../lib/format'

defineProps<{ sec: number }>()
</script>

<template>
  <span class="nobr">{{ fmtDur(sec) }}</span>
</template>
