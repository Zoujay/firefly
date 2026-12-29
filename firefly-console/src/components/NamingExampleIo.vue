<script setup lang="ts">
// 命名规则的例子：文件名 + 版本 → 制品名（静态页的 namingExampleIo）。每个名字是一个整体，只在“+”“→”后面换行
import NameUnit from './NameUnit.vue'

defineProps<{ f: string; v: string; out?: string }>()
</script>

<template>
  <span class="rx-io"><NameUnit :n="f" /><span class="nobr">&nbsp;<span class="rx-op">+</span></span> <span class="nobr">{{ out ? v + '\u00a0' : v }}<span v-if="out" class="rx-op">→</span></span><template v-if="out">{{ ' ' }}<NameUnit :n="out" /></template></span>
</template>
