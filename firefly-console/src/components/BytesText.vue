<script setup lang="ts">
// “1,234 字节”放进不换行的 span（静态页的 bytesHtml）
import { fmtInt } from '../lib/format'

defineProps<{ n: number }>()
</script>

<template>
  <span class="nobr">{{ fmtInt(n) }} 字节</span>
</template>
