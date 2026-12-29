<script setup lang="ts">
// 部署记录里的一个值（静态页 deployRecordBody 里的 v(x)）：null 和空字符串用浅色写出来
defineProps<{ x: string | number | null }>()
</script>

<template>
  <span v-if="x === null" class="none">null</span>
  <span v-else-if="x === ''" class="none">空</span>
  <template v-else>{{ x }}</template>
</template>
