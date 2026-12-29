<script setup lang="ts">
// SNAPSHOT 标签：正式版本什么也不显示（静态页的 snapBadge）
defineProps<{ a: { snapshot: boolean } }>()
</script>

<template>
  <span v-if="a.snapshot" class="snap" title="SNAPSHOT 版本，可以被同名上传覆盖">SNAPSHOT</span>
</template>
