<script setup lang="ts">
// 执行或任务的状态标签（静态页的 stChip）；lg 是大号
import type { BuildStatus } from '../api/pipeline'
import { ST_ZH } from '../lib/constants'

defineProps<{ s: BuildStatus; lg?: boolean }>()
</script>

<template>
  <span :class="'st st-' + s + (lg ? ' lg' : '')">{{ ST_ZH[s] }}</span>
</template>
