<script setup lang="ts">
// 还在走的计时（静态页的 <span data-elapsed="…">）：从 since 到现在过了多久，每秒更新一次。
// 保留 data-elapsed 属性：样式表里 [data-elapsed] 不换行。需要类名时直接写在组件上，比如 <Elapsed class="run-t" :since="b.createdAt" />
import { computed } from 'vue'
import { elapsedText } from '../lib/clock'

const props = defineProps<{ since: string }>()
const text = computed(() => elapsedText(props.since))
</script>

<template>
  <span :data-elapsed="since">{{ text }}</span>
</template>
