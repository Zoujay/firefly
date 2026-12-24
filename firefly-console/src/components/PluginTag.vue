<script setup lang="ts">
// 插件类型标签：部署插件用强调色（静态页的 pluginTag）
import type { PluginType } from '../api/pipeline'

defineProps<{ t: PluginType }>()
</script>

<template>
  <span :class="'ptag' + (t === 'VOLCANO_DEPLOY' ? ' deploy' : '')">{{ t }}</span>
</template>
