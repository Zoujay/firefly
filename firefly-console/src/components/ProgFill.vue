<script setup lang="ts">
// 部署进度条里的那一段（静态页的 <span data-prog="开始|超时" style="width:…">）：已用时间占 timeoutSeconds 的比例，每秒更新。
// 放在 <div class="prog run"> 里用
import { computed, ref, watch } from 'vue'
import { clock, progWidth } from '../lib/clock'
import { nowMs } from '../lib/format'

const props = defineProps<{ since: string; timeout: number }>()
// 第一次渲染按静态页拼 HTML 时的算法，之后按每秒刷新时的算法（两者只在小数舍入上可能差一点，这里照搬）。
// 两种算法都限制在 0 到 100% 之间：浏览器的时钟比服务端的 dispatchStartedAt 慢时已用时间是负的，负的宽度不是合法的 CSS，进度条会画满
const ticked = ref(false)
watch(() => clock.tick, () => { ticked.value = true })
const width = computed(() => (ticked.value ? progWidth(props.since, props.timeout) : Math.max(0, Math.min(100, (nowMs() - Date.parse(props.since)) / 10 / props.timeout)).toFixed(1) + '%'))
</script>

<template>
  <span :data-prog="since + '|' + timeout" :style="{ width }"></span>
</template>
