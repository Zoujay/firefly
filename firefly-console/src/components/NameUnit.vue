<script setup lang="ts">
// 一个完整的名字（文件名、制品名）：整体换行，只有比整行还长时才在内部断开（静态页的 nameUnit）
defineProps<{ n: string }>()
</script>

<template>
  <span class="unit" :title="n">{{ n }}</span>
</template>
