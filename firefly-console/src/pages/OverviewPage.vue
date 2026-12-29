<script setup lang="ts">
// 概览（静态页的 pageOverview）：问候、常用操作、建议的下一步、运行情况（KPI 和近 7 天的执行）、最近执行和最近上传、快速开始。
// 会随模拟数据变化的六个部分（问候下面那句话、建议、KPI、近 7 天的执行、最近执行、最近上传）各是一个组件，外壳刷新页面时
// 各自按当时的数据重算，变了的才重新生成（见 overview/part.ts）；问候（按打开页面时的钟点）、常用操作和快速开始在打开页面时生成，之后不变
import ApiTag from '../components/ApiTag.vue'
import FireflyLogo from '../components/FireflyLogo.vue'
import Icon from '../components/Icon.vue'
import NoApiTag from '../components/NoApiTag.vue'
import PageActions from '../components/PageActions.vue'
import type { IconName } from '../lib/icons'
import { nowIso, tparts } from '../lib/format'
import { apiRef, usePage, usePageRefresh } from '../shell/page'
import OvxChart from './overview/OvxChart.vue'
import OvxKpis from './overview/OvxKpis.vue'
import OvxNext from './overview/OvxNext.vue'
import OvxRecentBuilds from './overview/OvxRecentBuilds.vue'
import OvxRecentUploads from './overview/OvxRecentUploads.vue'
import OvxSub from './overview/OvxSub.vue'
import { OVX } from './overview/state'

usePage(() => ({
  title: '概览', nav: 'overview', crumbs: [['概览']],
  api: { level: 'partial', title: '概览', uses: [[apiRef('GET', '/api/artifacts/repositories', 9998), '制品库数量'], [apiRef('GET', '/api/artifacts/repositories/{id}/artifacts?size=1', 9998), '逐个库读 total 得到制品数，最近上传要逐库读第一页再合并']], missing: ['没有流水线列表，流水线数量无从统计', '没有执行列表，执行也没有时间字段：今日执行、成功率、近 7 天的执行图和最近执行都拿不到', '建议的下一步要用到每条流水线最近一次执行、执行时间和“哪些制品还没部署过”，后端都没有', '只有含 VOLCANO_DEPLOY 任务的执行能通过 deployments 接口查到状态'] },
}))
// 任何一次执行变化都刷新（静态页的 watch: () => true）；模拟执行推进时原地更新会变的六个部分，不整页重画：
// 焦点、悬停提示和图表 / 表格的选择都保留（静态页的 update: ovxUpdate，见 overview/part.ts）
usePageRefresh({ watch: () => true, update: () => { OVX.seq += 1 } })

const hour = Number(tparts(nowIso()).h)
const greet = hour < 5 ? '夜深了' : hour < 11 ? '早上好' : hour < 13 ? '中午好' : hour < 18 ? '下午好' : '晚上好'
const chips: ReadonlyArray<readonly [string, IconName, string]> = [
  ['#/pipelines/trigger', 'play', '触发流水线'],
  ['#/upload', 'upload', '上传制品'],
  ['#/pipelines/new', 'pipeline', '新建流水线'],
  ['#/repositories/new', 'repo', '新建制品库'],
  ['#/builds', 'history', '查看执行记录'],
]
const steps: ReadonlyArray<readonly [string, string, string, string]> = [
  ['#/repositories/new', '新建制品库', '选一种类型和一个已有的 TOS bucket。', '去新建'],
  ['#/upload', '上传制品', '拖入文件，制品名会按规则自动推导。', '去上传'],
  ['#/pipelines/new', '新建流水线', '从模板开始，把部署任务编排进阶段和任务链。', '打开表单'],
  ['#/pipelines/trigger', '触发并观察', '挑一个制品运行，再看部署输出。', '去触发'],
]
</script>

<template>
  <PageActions>
    <a class="btn primary" href="#/pipelines/trigger">
      <Icon name="play" />
      <span class="lbl-t">触发流水线</span>
    </a>
  </PageActions>
  <section class="hello">
    <div class="hello-row">
      <FireflyLogo />
      <h1 class="hello-title">{{ greet }}</h1>
    </div>
    <OvxSub />
    <nav class="ovx-chips" aria-label="常用操作">
      <a v-for="[h, i, t] in chips" :key="h" class="ovx-chip" :href="h">
        <Icon :name="i" />
        <span>{{ t }}</span>
      </a>
    </nav>
  </section>
  <section class="sec ovx-first" aria-labelledby="ovx-next-t">
    <div class="sec-head">
      <h2 class="sec-title" id="ovx-next-t">建议的下一步 <NoApiTag tip="建议要用到每条流水线最近一次执行和执行时间，后端都没有接口；只有含部署任务的执行能通过 deployments 查到状态" /></h2>
      <span class="sec-sub">根据现在的执行和制品整理</span>
    </div>
    <OvxNext />
  </section>
  <section class="sec" aria-labelledby="ovx-run-t">
    <div class="sec-head">
      <h2 class="sec-title" id="ovx-run-t">运行情况</h2>
      <span class="sec-sub">时间按 UTC+8</span>
    </div>
    <OvxKpis />
    <OvxChart />
  </section>
  <div class="two-col sec">
    <section>
      <div class="sec-head">
        <h2 class="sec-title">最近执行 <NoApiTag tip="没有执行列表接口" /></h2>
        <a class="more" href="#/builds">全部执行</a>
      </div>
      <OvxRecentBuilds />
    </section>
    <section>
      <div class="sec-head">
        <h2 class="sec-title">最近上传 <ApiTag m="GET" path="…/artifacts" :svc="9998" note="逐个库读第一页后合并" /></h2>
        <a class="more" href="#/repositories">全部制品库</a>
      </div>
      <OvxRecentUploads />
    </section>
  </div>
  <section class="sec">
    <div class="sec-head">
      <h2 class="sec-title">快速开始</h2>
      <span class="sec-sub">第一次用的话，按这个顺序走一遍就好。</span>
    </div>
    <div class="steps">
      <a
        v-for="([h, t, d, go], k) in steps"
        :key="h"
        class="card step ovx-step"
        :href="h"
        :data-kbd-row="`qs-${k + 1}`"
      >
        <div class="step-n">{{ k + 1 }}</div>
        <div class="step-t">{{ t }}</div>
        <div class="step-d">{{ d }}</div>
        <span class="ovx-go">{{ go }}<Icon name="arrowR" /></span>
      </a>
    </div>
  </section>
</template>
