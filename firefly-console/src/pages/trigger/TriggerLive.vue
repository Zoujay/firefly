<script setup lang="ts">
// 触发页里唯一会自己刷新的部分（静态页的 #tgx-sum 和页面对象的 update）：页面每 5 秒重新读一次最近一次执行和部署锁
// （PipelineTriggerPage 里的 usePoll），读到的和上一次不一样时外壳调用 update（只在页面显示出来以后，和静态页 mount 之前
// root 还是 null 一样），把摘要整个重画一次（换 key 重新创建，和 innerHTML 一样）。焦点在摘要里时不重画
import { ref } from 'vue'
import type { PipelineDetail } from '../../api/pipeline'
import { usePageRefresh } from '../../shell/page'
import type { TgxLive } from './data'
import TriggerSummary from './TriggerSummary.vue'

// live 返回页面最近一次读到的数据，摘要在创建时读它；reload 让页面的轮询马上重新读一次
const props = defineProps<{ p: PipelineDetail; live: () => TgxLive; reload: () => Promise<void> }>()
const box = ref<HTMLElement | null>(null)
const seq = ref(0)
// 读到的数据变了就刷新（静态页的 watch: () => true）：只刷新“最近一次”和部署锁的提示，不动正在选的制品
usePageRefresh({
  watch: () => true,
  update: () => {
    const sum = box.value
    if (sum && !sum.contains(document.activeElement)) seq.value += 1
  },
  reload: props.reload,
})
</script>

<template>
  <div id="tgx-sum" ref="box">
    <TriggerSummary :key="seq" :p="p" :live="live()" />
  </div>
</template>
