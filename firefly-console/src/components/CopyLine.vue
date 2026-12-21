<script setup lang="ts">
// 一段文字加一个复制按钮（静态页的 copyLine）；shown 是显示的文字（默认就是要复制的文字），cls 是文字的类名
import CopyBtn from './CopyBtn.vue'

withDefaults(defineProps<{ text: string; shown?: string; cls?: string }>(), { shown: undefined, cls: 'mono' })
</script>

<template>
  <span class="copyline">
    <span :class="cls">{{ shown ?? text }}</span>
    <CopyBtn :text="text" />
  </span>
</template>
