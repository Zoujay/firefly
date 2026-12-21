<script setup lang="ts">
// “几秒后刷新”的倒计时（静态页的 <span data-poll>3</span>）：先显示 3，之后每秒按打开页面后的秒数在 3、2、1 之间循环
import { ref, watch } from 'vue'
import { clock, pollSec } from '../lib/clock'

const text = ref('3')
watch(() => clock.tick, () => { text.value = String(3 - (pollSec() % 3)) })
</script>

<template>
  <span data-poll>{{ text }}</span>
</template>
