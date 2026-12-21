<script setup lang="ts">
// 不换行的一段文字（静态页的 nobr）
defineProps<{ text: string }>()
</script>

<template>
  <span class="nobr">{{ text }}</span>
</template>
