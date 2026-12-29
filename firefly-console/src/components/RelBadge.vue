<script setup lang="ts">
// SNAPSHOT 或“正式版本”标签（静态页的 relBadge）
defineProps<{ a: { snapshot: boolean } }>()
</script>

<template>
  <span v-if="a.snapshot" class="snap" title="SNAPSHOT 版本，可以被同名上传覆盖">SNAPSHOT</span>
  <span v-else class="rel" title="正式版本不可覆盖">正式版本</span>
</template>
