<script setup lang="ts">
// 触发页里唯一会自己刷新的部分（静态页的 #tgx-sum 和页面对象的 update）：外壳在模拟执行每走一步、确认重试之后、
// 有部署刚超过 timeoutSeconds 的时候调用 update（只在页面显示出来以后，和静态页 mount 之前 root 还是 null 一样），
// 把摘要整个重画一次（换 key 重新创建，和 innerHTML 一样）。焦点在摘要里时不重画
import { ref } from 'vue'
import type { Pipeline } from '../../mock/types'
import { usePageRefresh } from '../../shell/page'
import TriggerSummary from './TriggerSummary.vue'

defineProps<{ p: Pipeline }>()
const box = ref<HTMLElement | null>(null)
const seq = ref(0)
// 任何一次执行变化都刷新（静态页的 watch: () => true）：只刷新“最近一次”和部署锁的提示，不动正在选的制品
usePageRefresh({
  watch: () => true,
  update: () => {
    const sum = box.value
    if (sum && !sum.contains(document.activeElement)) seq.value += 1
  },
})
</script>

<template>
  <div id="tgx-sum" ref="box">
    <TriggerSummary :key="seq" :p="p" />
  </div>
</template>
