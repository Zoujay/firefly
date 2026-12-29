<script setup lang="ts">
// 一行显示的文件名，放不下时末尾省略（静态页的 fileNameOne）
defineProps<{ name: string }>()
</script>

<template>
  <span class="fname-1" :title="name">{{ name }}</span>
</template>
