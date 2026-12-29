<script setup lang="ts">
// 没有对应页面的地址（静态页 render() 里的 pageNotFound(path)）：NotFoundView 会登记“找不到页面”的标题和面包屑
import NotFoundView from '../components/NotFoundView.vue'

defineProps<{ path: string }>()
</script>

<template>
  <NotFoundView :path="path" />
</template>
