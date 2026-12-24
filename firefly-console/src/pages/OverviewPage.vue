<script setup lang="ts">
// 概览（静态页的 pageOverview）：问候、常用操作、建议的下一步、运行情况（KPI 和近 7 天的执行）、最近执行和最近上传、快速开始。
// 打开页面时先读两个服务的数据（overview/data.ts：流水线服务读不到时整页显示“暂时读不到数据”，制品库服务最多等 4 秒，
// 读不到只降级它那几部分），之后两个轮询接着读：流水线服务有执行在排队或运行时每 5 秒、否则每 15 秒，制品库服务每 60 秒。
// 会变的六个部分（问候下面那句话、建议、KPI、近 7 天的执行、最近执行、最近上传）各是一个组件，外壳刷新页面时各自按当时的数据重算，
// 变了的才重新生成（见 overview/part.ts）；问候（按打开页面时的钟点）、常用操作和快速开始在打开页面时生成，之后不变
import { attempt } from '../api/http'
import ApiTag from '../components/ApiTag.vue'
import FireflyLogo from '../components/FireflyLogo.vue'
import Icon from '../components/Icon.vue'
import PageActions from '../components/PageActions.vue'
import ServiceErrorView from '../components/ServiceErrorView.vue'
import type { IconName } from '../lib/icons'
import { nowIso, tparts } from '../lib/format'
import { apiRef, usePage, usePageRefresh, usePageSignal } from '../shell/page'
import { useOverdueRefresh, usePoll } from '../shell/poll'
import { OVD, loadOverview, loadPipeSide, pipeLive, pollArtSide, type ArtSide, type PipeSide } from './overview/data'
import OvxChart from './overview/OvxChart.vue'
import OvxKpis from './overview/OvxKpis.vue'
import OvxNext from './overview/OvxNext.vue'
import OvxRecentBuilds from './overview/OvxRecentBuilds.vue'
import OvxRecentUploads from './overview/OvxRecentUploads.vue'
import OvxSub from './overview/OvxSub.vue'
import { OVX } from './overview/state'

usePage(() => ({
  title: '概览', nav: 'overview', crumbs: [['概览']],
  api: {
    level: 'yes', title: '概览',
    uses: [
      [apiRef('GET', '/api/pipelines?page=&size=100'), '全部流水线（每页 100 条读完）：流水线数量和来源、每条流水线最近一次执行（失败的建议、退回的建议）'],
      [apiRef('GET', '/pipeline-builds/stats?days=7&utcOffsetMinutes=480'), '今日执行、成功率和近 7 天的执行图：按触发时间（UTC+8）分天，每天按执行现在的状态计数'],
      [apiRef('GET', '/pipeline-builds?size=6'), '最近执行'],
      [apiRef('GET', '/pipeline-builds?status=RUNNING,PENDING&size=2'), '进行中的执行（建议里最多两条）'],
      [apiRef('GET', '/pipeline-builds/{id}'), '进行中和最近一次失败的执行的详情：任务状态和部署记录；失败的按编号、状态和轮次缓存'],
      [apiRef('GET', '/pipeline-builds?pipelineId={id}&status=SUCCESS&size=20'), '最近一次失败的制品库流水线：上一次成功的执行用的是哪个制品（退回的建议）'],
      [apiRef('GET', '/pipeline-builds?repositoryId={id}&artifactName={name}&size=100'), '三天内新上传的制品有没有执行用过（SNAPSHOT 还要 sha256 和大小都一样）'],
      [apiRef('GET', '/api/artifacts/repositories?page=&size=100', 9998), '全部制品库（每页 100 条读完）'],
      [apiRef('GET', '/api/artifacts/repositories/{id}/artifacts?page=1&size=100', 9998), '逐个库读第一页：total 是制品数，今天的上传、最近上传和新上传的制品都从第一页里取'],
      [apiRef('POST', '/pipeline-builds/{id}/retry'), '建议里失败的执行原地重试（先读一次 GET /pipeline-builds/{id}）；只接受 FAILURE，其余 409'],
      [apiRef('GET', '/api/artifacts/repositories/{id}/artifacts/{artifactName}', 9998), '重试前对比 SNAPSHOT：制品库里现在的那一份和执行冻结的快照是否一致'],
    ],
    missing: [
      '没有汇总的接口：每次刷新要读十来个接口（有执行在排队或运行时每 5 秒，否则每 15 秒；制品库那一侧每 60 秒）',
      '今天的上传、最近上传和新上传的制品只看每个库最新的 100 个；制品数用每个库的 total',
      'TEXT 任务不记录输出和错误：失败的是 TEXT 任务时，建议里只能说有任务失败了',
    ],
  },
}))

// 首屏的数据：读到之前一直显示骨架；流水线服务读不到时显示“暂时读不到数据”
const signal = usePageSignal()
const r = await attempt(() => loadOverview(signal))
const loadError = r.ok ? null : r.error
// 下面这些只在读到了、页面也还在（读的时候没有离开）时登记
if (r.ok && !signal.aborted) {
  OVD.pipe = r.value.pipe
  OVD.art = r.value.art
  const pp = usePoll<PipeSide>({
    service: 'pipeline', initial: r.value.pipe, fetch: (s) => loadPipeSide({ signal: s }),
    interval: (d) => (pipeLive(d) ? 5000 : 15000), apply: (d) => { OVD.pipe = d },
  })
  usePoll<ArtSide | null>({
    service: 'artifact', initial: r.value.art, fetch: (s) => pollArtSide(s),
    interval: () => 60000, apply: (d) => { OVD.art = d },
  })
  // 任何一次执行变化都刷新（静态页的 watch: () => true）；读到变化时原地更新会变的六个部分，不整页重画：
  // 焦点、悬停提示和图表 / 表格的选择都保留（静态页的 update: ovxUpdate，见 overview/part.ts）。
  // 确认重试之后马上重新读流水线服务这一侧（reload）
  usePageRefresh({ watch: () => true, update: () => { OVX.seq += 1 }, reload: pp.reload })
  // 进行中的执行里正在部署的记录刚刚超时的那一刻刷新一次（建议换成“已经超过超时”的说法）
  useOverdueRefresh(() => (OVD.pipe ? OVD.pipe.run.flatMap((b) => b.deployments) : []))
}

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
  <ServiceErrorView v-if="loadError" :error="loadError" nav="overview" />
  <template v-else>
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
        <h2 class="sec-title" id="ovx-next-t">建议的下一步 <ApiTag m="GET" path="/pipeline-builds/{id}" note="失败和进行中的执行的详情：任务状态和部署记录" /></h2>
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
          <h2 class="sec-title">最近执行 <ApiTag m="GET" path="/pipeline-builds?size=6" /></h2>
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
</template>
