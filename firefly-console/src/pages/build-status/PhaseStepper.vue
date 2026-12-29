<script setup lang="ts">
// 部署记录经过的阶段（静态页的 phaseStepper）：PENDING → DISPATCHING → INVOKED → FINISHED
import { computed } from 'vue'
import type { DeployRecord } from '../../api/pipeline'
import { PHASES, phaseSkipped } from '../../lib/rec'

const props = defineProps<{ r: DeployRecord }>()
const steps = computed(() => {
  const r = props.r, i = PHASES.indexOf(r.phase)
  return PHASES.map((ph, k) => {
    // 没有经过的阶段（准备命令时就失败了，命令没有发出）用虚线画出来
    const skip = phaseSkipped(r, ph)
    let cls = skip ? 'phskip' : k < i ? 'done' : k === i ? 'cur' : ''
    if (k === i && ph === 'FINISHED') cls += r.result === 'SUCCESS' ? ' good' : ' bad'
    if (k === i && (ph === 'DISPATCHING' || ph === 'INVOKED')) cls += ' live'
    const line = k ? (skip || phaseSkipped(r, PHASES[k - 1]) ? 'phskip' : k <= i ? 'done' : '') : null
    return { ph, cls, skip, line }
  })
})
</script>

<template>
  <template v-for="s in steps" :key="s.ph">
    <span v-if="s.line !== null" :class="['ph-line', s.line]"></span>
    <span :class="['phs', s.cls]" :title="s.skip ? '这一轮没有经过这一步' : undefined"><span class="pd"></span>{{ s.ph }}</span>
  </template>
</template>
