<script setup lang="ts">
// 近 7 天的执行这张卡片（静态页 ovxChartHtml 生成的 figure，以及 ovxBindChart 里的悬停和聚焦提示）：按触发时间分天的堆叠柱状图，
// 也可以显示成表格。#ovx-chart 内容一变、或者点了“图表”“表格”，就整块重新生成这个组件（见 OvxChart.vue），所以提示框的状态也跟着重新开始，和静态页一样
import { computed, reactive, ref } from 'vue'
import ApiTag from '../../components/ApiTag.vue'
import { pad } from '../../lib/format'
import { ovxChart, ovxTot, type OvxDay } from './ovx'

const props = defineProps<{ table: boolean; days: OvxDay[] }>()
const emit = defineEmits<{ view: [v: 'chart' | 'table'] }>()
const plot = ref<HTMLElement | null>(null)
const ch = computed(() => ovxChart(props.days))

// 提示框（静态页的 .ovx-tip）：i 是显示的那一天，pos 是相对图表区的位置；隐藏时内容和位置都留着
const tip = reactive<{ on: boolean; i: number; pos: Record<string, string> | null }>({ on: false, i: -1, pos: null })
const tipCol = computed(() => (tip.i >= 0 ? ch.value.cols[tip.i] || null : null))
function show(col: HTMLElement, i: number): void {
  const p = plot.value
  if (!p) return
  tip.i = i
  tip.on = true
  // 提示框放在柱子右边；柱子靠右时放到左边，免得超出图表
  const pr = p.getBoundingClientRect(), rc = col.getBoundingClientRect()
  const cx = rc.left - pr.left + rc.width / 2
  tip.pos = cx < pr.width * 0.62 ? { left: `${Math.round(cx + 20)}px` } : { right: `${Math.round(pr.width - cx + 20)}px` }
}
function hide(): void {
  tip.on = false
}
// 鼠标从柱子移到柱子外面才隐藏，在柱子里的各个部分之间移动不算
function onOut(e: PointerEvent): void {
  const c = e.currentTarget as HTMLElement
  if (!(e.relatedTarget instanceof Node && c.contains(e.relatedTarget))) hide()
}
</script>

<template>
  <figure class="card ovx-chart">
    <div class="ovx-ch-head">
      <div style="min-width:0">
        <h3 class="ovx-ch-title">近 7 天的执行 <ApiTag m="GET" path="/pipeline-builds/stats" note="days=7、utcOffsetMinutes=480：按触发时间分天，每天按执行现在的状态计数" /></h3>
        <p class="ovx-ch-sub">按触发时间分天，一共 {{ ch.all }} 次：成功 {{ ch.sum.ok }} 次，失败 {{ ch.sum.bad }} 次{{ ch.sum.run ? `，今天还有 ${ch.sum.run} 次在运行` : '' }}。</p>
      </div>
      <div class="ovx-ch-tools">
        <div class="ovx-legend" aria-hidden="true">
          <span><i class="ovx-sw ok"></i>成功</span>
          <span><i class="ovx-sw bad"></i>失败</span>
          <span><i class="ovx-sw run"></i>运行中</span>
        </div>
        <div class="seg sm" role="group" aria-label="显示方式">
          <button type="button" data-ovx-view="chart" :aria-pressed="!table" @click="emit('view', 'chart')">图表</button>
          <button type="button" data-ovx-view="table" :aria-pressed="table" @click="emit('view', 'table')">表格</button>
        </div>
      </div>
    </div>
    <div v-if="table" class="ovx-table-wrap">
      <table class="ovx-table">
        <thead>
          <tr>
            <th scope="col">日期</th>
            <th scope="col">成功</th>
            <th scope="col">失败</th>
            <th scope="col">运行中</th>
            <th scope="col">合计</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="x in days" :key="x.dd" v-bind="x.dd === 0 ? { class: 'today' } : {}">
            <td>{{ pad(x.M) }}-{{ pad(x.d) }} {{ x.name }}</td>
            <td>{{ x.ok }}</td>
            <td>{{ x.bad }}</td>
            <td>{{ x.run }}</td>
            <td>{{ ovxTot(x) }}</td>
          </tr>
        </tbody>
      </table>
    </div>
    <div v-else ref="plot" class="ovx-plot">
      <div v-for="g in ch.grid" :key="g.v" :class="['ovx-gl', { base: !g.v }]" :style="g.style">
        <span>{{ g.v }}</span>
      </div>
      <div class="ovx-cols">
        <div
          v-for="(c, i) in ch.cols"
          :key="c.x.dd"
          :class="['ovx-col', { today: c.x.dd === 0 }]"
          tabindex="0"
          role="img"
          :aria-label="c.label"
          :data-ovx-day="c.day"
          :data-ok="c.x.ok"
          :data-bad="c.x.bad"
          :data-run="c.x.run"
          @pointerover="show($event.currentTarget as HTMLElement, i)"
          @pointerout="onOut"
          @focusin="show($event.currentTarget as HTMLElement, i)"
          @focusout="hide"
        >
          <span class="ovx-band"></span>
          <span v-for="s in c.segs" :key="s.k" :class="'ovx-seg ' + s.k + (s.cap ? ' cap' : '')" :style="s.style"></span>
          <span v-if="c.capStyle" class="ovx-cap" :style="c.capStyle">{{ c.t }}</span>
          <span v-if="!c.t" class="ovx-cap zero" :style="ch.zeroCapStyle" aria-hidden="true">0</span>
          <span class="ovx-x">
            <b>{{ pad(c.x.M) }}/{{ pad(c.x.d) }}</b>
            <span>{{ c.x.name }}</span>
          </span>
        </div>
      </div>
      <div class="ovx-tip" :hidden="!tip.on" :style="tip.pos ?? undefined">
        <template v-if="tipCol">
          <div class="ovx-tip-h">{{ tipCol.day }}</div>
          <div class="ovx-tip-r">
            <i class="ovx-lk ok"></i>
            <b>{{ tipCol.x.ok }}</b>
            <span>成功</span>
          </div>
          <div class="ovx-tip-r">
            <i class="ovx-lk bad"></i>
            <b>{{ tipCol.x.bad }}</b>
            <span>失败</span>
          </div>
          <div v-if="tipCol.x.run" class="ovx-tip-r">
            <i class="ovx-lk run"></i>
            <b>{{ tipCol.x.run }}</b>
            <span>运行中</span>
          </div>
        </template>
      </div>
    </div>
  </figure>
</template>
