<script setup lang="ts">
// 近 7 天的执行（#ovx-chart）：每天的执行数在每次刷新时按读到的计数重新整理（见 part.ts），内容变了就整块重新生成里面的卡片。
// 图表 / 表格切换记在 OVX.table 里，离开页面再回来还在
import { nextTick, ref } from 'vue'
import { useKeepFocus } from './keepFocus'
import OvxFigure from './OvxFigure.vue'
import { ovxWeek } from './ovx'
import { useOvxPart } from './part'
import { OVX } from './state'

const box = ref<HTMLElement | null>(null)
const keep = useKeepFocus(box)
const { cur, sig, recompute } = useOvxPart(() => ({ table: OVX.table, days: ovxWeek() }))
// 点“图表”“表格”的次数：静态页每点一次都马上整块重画这张卡片，点的是已经按下的那个也一样
const clicks = ref(0)

// 图表 / 表格切换（静态页 ovxBindChart 里的 click）：马上按现在的数据重画整张卡片，再把焦点放到新画出来的同一个按钮上。
// 这里的 focus() 不带 preventScroll，按钮不在视口里时会被滚回来，所以这一次不按位置放回焦点（那样会抢先、不滚动）
async function setView(v: 'chart' | 'table'): Promise<void> {
  OVX.table = v === 'table'
  recompute()
  clicks.value += 1
  keep.skipNext()
  await nextTick()
  const again = box.value && box.value.querySelector<HTMLElement>(`[data-ovx-view="${v}"]`)
  if (again) again.focus()
}
</script>

<template>
  <div ref="box" id="ovx-chart">
    <OvxFigure :key="clicks + ':' + sig" :table="cur.table" :days="cur.days" @view="setView" />
  </div>
</template>
