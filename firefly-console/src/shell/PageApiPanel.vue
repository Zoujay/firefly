<script setup lang="ts">
// 页面开头的接口标注面板：按当前页面登记的 api 信息渲染。单独做成组件，页面信息变化时只有它重新渲染，不牵动路由出口里的页面
import ApiPanel from '../components/ApiPanel.vue'
import { currentMeta } from './page'
</script>

<template>
  <ApiPanel v-if="currentMeta && currentMeta.api" :a="currentMeta.api" />
</template>
