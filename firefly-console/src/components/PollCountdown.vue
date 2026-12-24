<script setup lang="ts">
// “几秒后刷新”的倒计时（静态页的 <span data-poll>3</span>）：at 是下一次读取的时刻（usePoll 的 nextAt，epoch 毫秒），
// 每秒显示一次 max(1, 向上取整(剩下的秒数))；读取进行中时 at 不变，所以显示 1，不会闪成“—”。没有安排下一次读取时（at 为 null）显示“—”。
// 模板只自动解开顶层的 ref：调用方先把 nextAt 解构出来，再写 <PollCountdown :at="nextAt" />
import { computed } from 'vue'
import { clock } from '../lib/clock'
import { nowMs } from '../lib/format'

const props = withDefaults(defineProps<{ at?: number | null }>(), { at: null })
const text = computed(() => {
  void clock.tick
  return props.at == null ? '—' : String(Math.max(1, Math.ceil((props.at - nowMs()) / 1000)))
})
</script>

<template>
  <span data-poll>{{ text }}</span>
</template>
