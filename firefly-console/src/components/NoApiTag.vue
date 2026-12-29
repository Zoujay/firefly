<script setup lang="ts">
// “后端暂无接口”标注（静态页的 noApi(tip, label)）：打开“接口标注”时才显示，悬停看说明
withDefaults(defineProps<{ tip: string; label?: string }>(), { label: '后端暂无接口' })
</script>

<template>
  <span class="api-tag no" :title="tip">{{ label }}</span>
</template>
