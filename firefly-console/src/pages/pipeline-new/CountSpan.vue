<script setup lang="ts">
// 字段下面的计数（静态页 sync() 里的 [data-count]）：名称和文本按后端的数法（见 pnx.ts 的 lenOf），部署脚本按 UTF-8 字节数，超出时标红
import { computed } from 'vue'
import { usePnx } from './ctx'

const props = defineProps<{ k: string }>()
const { countOf } = usePnx()
const c = computed(() => countOf(props.k))
</script>

<template>
  <span :class="['counter', { over: c.over }]" :data-count="k">{{ c.text }}</span>
</template>
