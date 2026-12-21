<script setup lang="ts">
// 流水线列表（静态页的 pagePipelines）：按名称或编号搜索、按触发来源筛选；最近执行过的排在前面，还没执行过的排在最前
import { onBeforeUpdate, onMounted, onUpdated, reactive, ref, shallowRef } from 'vue'
import Icon from '../components/Icon.vue'
import NoApiTag from '../components/NoApiTag.vue'
import PageActions from '../components/PageActions.vue'
import PipelineOriginLine from '../components/PipelineOriginLine.vue'
import StChip from '../components/StChip.vue'
import { fmtDay } from '../lib/format'
import { ORIGIN_ICON } from '../mock/constants'
import { PIPELINES } from '../mock/data'
import { deployJobsOf, jobsOf, latestBuildOf } from '../mock/derived'
import { focusMemo, focusRestore, type FocusMemo } from '../shell/focusMemo'
import { apiRef, usePage, usePageRefresh } from '../shell/page'

const { query } = usePage(() => ({
  title: '流水线', nav: 'pipelines', crumbs: [['流水线', '#/pipelines'], ['流水线列表']],
  api: { level: 'no', title: '流水线列表', uses: [[apiRef('GET', '/pipeline?uuid={uuid}'), '只能按已知 uuid 一条一条读，未知 uuid 返回 200 空响应体']], missing: ['没有列表或搜索接口（IPipelineConfigDao 只有 findById 和按 uuid 查询）', '没有每条流水线的最近一次执行', 'pipeline_config 表没有时间列，流水线没有创建时间，所以列表里不显示也不能按时间排序', '流水线不能修改或删除', '可以新增 GET /pipelines?page=&size=，返回 id、uuid、name、triggerOrigin、triggerMode 和最近一次执行'] },
}))

// 筛选条件只在这个页面里：链接里的 ?origin= 在打开页面时读一次
const st = reactive({ text: '', origin: (query.value.get('origin') || 'ALL').toUpperCase() })
// 来源筛选按钮；每种来源有几条在打开页面时数一次，之后不变
const origins = ([['ALL', '全部'], ['ARTIFACT', '制品库'], ['GITHUB', 'GitHub'], ['VOLCANO', '旧版']] as const)
  .map(([k, label]) => ({ k, label, n: k === 'ALL' ? PIPELINES.length : PIPELINES.filter((p) => p.triggerOrigin === k).length }))

// 静态页的 list()：按这一刻的数据和筛选条件算出要显示的行。最近执行过的排在前面（排序键是最近一次执行的编号），
// 还没执行过的按 1e9 + 流水线编号，排在最前；最近一次执行的状态、编号和时间也在这一刻取下来
function list() {
  const f = st.text.trim().toLowerCase().replace(/^#/, '')
  const latest = new Map(PIPELINES.map((p) => [p.id, latestBuildOf(p)]))
  const key = (id: number): number => latest.get(id)?.id || 1e9 + id
  return PIPELINES.filter((p) => (st.origin === 'ALL' || p.triggerOrigin === st.origin) && (!f || p.name.toLowerCase().includes(f) || String(p.id) === f))
    .sort((a, b) => key(b.id) - key(a.id))
    .map((p) => {
      const lb = latest.get(p.id)
      return { p, lb: lb ? { id: lb.id, status: lb.status, day: fmtDay(lb.createdAt) } : null, jobs: jobsOf(p).length, dj: deployJobsOf(p).length }
    })
}
// 静态页的 draw()：打开页面（mount）、输入搜索词、点来源按钮、清除筛选，以及外壳刷新页面时（watch: () => true、update: redraw），
// 按这一刻的数据重算列表，用 innerHTML 重新生成 #pl-list 的内容、重写 #pl-count 的文字；两次 draw() 之间数据变了也不显示
// （比如在新建流水线等提交时来到这一页，流水线在这一页出现之后才建好）。draws 数一数重画了几次，模板拿它当这两处的 key，
// 让 Vue 在同样的时机整块重新生成：行里的元素都是新的（运行中标签的脉冲从头开始，选中的文字没了，
// 对话框关上后焦点回不到列表里原来的元素），焦点在列表里时按位置和属性放回去（静态页的 focusMemo / focusRestore）
const rows = shallowRef(list())
const draws = ref(0)
function draw(): void {
  rows.value = list()
  draws.value += 1
}
onMounted(draw)
usePageRefresh({ watch: () => true, update: draw })

// 和静态页的 input 事件一样，每输入一个字（包括输入法组字的过程中）都重新筛选，所以不用 v-model
function onSearch(e: Event): void {
  st.text = (e.target as HTMLInputElement).value
  draw()
}
function pickOrigin(k: string): void {
  st.origin = k
  draw()
}
function clearFilters(): void {
  st.text = ''
  st.origin = 'ALL'
  draw()
}

const listBox = ref<HTMLElement | null>(null)
let memo: FocusMemo | null = null
onBeforeUpdate(() => {
  memo = focusMemo(listBox.value)
})
onUpdated(() => {
  focusRestore(listBox.value, memo)
  memo = null
})
</script>

<template>
  <PageActions>
    <a class="btn primary" href="#/pipelines/new">
      <Icon name="plus" />
      <span class="lbl-t">新建流水线</span>
    </a>
  </PageActions>
  <header class="ph">
    <div class="ph-eyebrow">流水线</div>
    <h1 class="ph-title">流水线 <NoApiTag tip="没有流水线列表接口；现在只能用 GET /pipeline?uuid= 逐条读取记住的 uuid" /></h1>
    <p class="ph-lede">每条流水线由按顺序执行的阶段组成，同一阶段里的任务链并行运行。来自制品库的流水线，每次运行前由你挑选要部署的制品。</p>
  </header>
  <div class="toolbar">
    <label class="inp-wrap">
      <Icon name="search" />
      <input
        class="inp"
        id="pl-q"
        type="search"
        placeholder="按名称或编号搜索"
        aria-label="按名称或编号搜索流水线"
        autocomplete="off"
        :value="st.text"
        @input="onSearch"
      >
    </label>
    <div class="seg" role="group" aria-label="按触发来源筛选">
      <button
        v-for="o in origins"
        :key="o.k"
        type="button"
        :data-origin="o.k"
        :aria-pressed="st.origin === o.k"
        @click="pickOrigin(o.k)"
      >{{ o.label }}<span class="cnt">{{ o.n }}</span></button>
    </div>
    <span :key="'count-' + draws" class="count" id="pl-count">共 {{ rows.length }} 条</span>
  </div>
  <div ref="listBox" id="pl-list">
    <div v-if="!rows.length" :key="'empty-' + draws" class="card empty">
      <div class="em-ico">
        <Icon name="search" />
      </div>
      <h3>没有找到匹配的流水线</h3>
      <p>换个关键词，或者清除筛选条件再看看。</p>
      <div class="row">
        <button type="button" class="btn" data-act="clear" @click="clearFilters">清除筛选</button>
        <a class="btn primary" href="#/pipelines/new"><Icon name="plus" />新建流水线</a>
      </div>
    </div>
    <div v-else :key="'list-' + draws" class="list">
      <div v-for="{ p, lb, jobs, dj } in rows" :key="p.id" class="li pl-row" :data-kbd-row="'pl-' + p.id">
        <span :class="'pl-ico o-' + p.triggerOrigin">
          <Icon :name="ORIGIN_ICON[p.triggerOrigin]" />
        </span>
        <div style="min-width:0">
          <div class="li-title">
            <a class="pl-name" :href="`#/builds?pipeline=${p.id}`" data-kbd-open>{{ p.name }}</a>
            <span class="id">#{{ p.id }}</span>
            <span v-if="p.triggerOrigin === 'VOLCANO'" class="pill legacy">旧版来源</span>
            <span class="pill">{{ p.triggerMode === 'AUTOMATIC' ? '自动' : '手动' }}</span>
          </div>
          <div class="li-line">
            <PipelineOriginLine :p="p" />
          </div>
          <div class="li-line faint">{{ p.stageConfigs.length }} 个阶段 · {{ jobs }} 个任务{{ dj ? ` · 其中 ${dj} 个部署任务` : '' }}</div>
        </div>
        <div class="pl-last">
          <template v-if="lb">
            <div class="row" style="gap:8px">
              <StChip :s="lb.status" />
              <a class="id" :href="`#/builds/${lb.id}`">#{{ lb.id }}</a>
            </div>
            <div class="li-line">{{ lb.day }}</div>
          </template>
          <span v-else class="t2" style="font-size:13px">还没有执行过</span>
        </div>
        <div class="pl-acts">
          <a class="btn sm" :href="`#/pipelines/trigger?pipeline=${p.id}`"><Icon name="play" />触发</a>
          <a class="btn sm ghost" :href="`#/builds?pipeline=${p.id}`">执行记录</a>
        </div>
      </div>
    </div>
  </div>
  <p class="help" style="margin-top:16px">流水线创建后不能修改或删除；需要调整时，新建一条就好。</p>
</template>
