<script setup lang="ts">
// 触发流水线（静态页的 pageTrigger）：触发页只针对一条流水线，从流水线列表某一行的“触发”或其他带 ?pipeline= 的链接进来；
// 没带编号的入口已经在路由里转回了列表。打开页面时读这条流水线和页面要用的其余数据（trigger/data.ts）：编号不是数字时
// 不发请求、直接显示 404；服务端说没有这条流水线（PIPELINE_NOT_FOUND）时也是 404；别的错误显示“暂时读不到数据”。
// 之后每 5 秒重新读一次最近一次执行和部署锁，只刷新 #tgx-sum。?artifact= 只在打开页面时读一次，用来预选制品
import { shallowRef } from 'vue'
import { attempt, ID_RE, isNotFound, type ApiError } from '../api/http'
import ApiTag from '../components/ApiTag.vue'
import Icon from '../components/Icon.vue'
import NotFoundView from '../components/NotFoundView.vue'
import PageActions from '../components/PageActions.vue'
import ServiceErrorView from '../components/ServiceErrorView.vue'
import { apiRef, useQuery, usePage, usePageSignal, type ApiAnnotation } from '../shell/page'
import { usePoll, type Poll } from '../shell/poll'
import { loadLive, loadTrigger, type TgxData, type TgxLive } from './trigger/data'
import TriggerDetail from './trigger/TriggerDetail.vue'

const q = useQuery().value
const want = q.get('pipeline') || ''
const wantArt = q.get('artifact')
const valid = ID_RE.test(want)

// 接口标注：读数据、加载中两种状态都是这一份（找不到和读不到时由 NotFoundView、ServiceErrorView 盖住）
const API: ApiAnnotation = {
  level: 'yes', title: '触发流水线',
  uses: [
    [apiRef('GET', '/api/pipelines/{pipelineId}'), '流水线的触发源、阶段和任务，打开页面时读一次'],
    [apiRef('GET', '/pipeline-builds?pipelineId=&size=1'), '最近一次执行，每 5 秒重新读一次'],
    [apiRef('GET', '/api/pipelines/{pipelineId}/deploy-locks'), '目标机器上还没结束的部署（只有含部署任务的流水线），每 5 秒重新读一次'],
    [apiRef('GET', '/api/pipelines/{pipelineId}/selectable-artifacts'), '可选制品（只有制品库来源），page 从 1 开始，size 最大 100'],
    [apiRef('GET', '/api/artifacts/repositories/{repositoryId}/artifacts/{artifactName}', 9998), '链接里带的制品不在可选范围里时，查它为什么不能选'],
    [apiRef('POST', '/manual_trigger/pipeline'), '触发，响应体是新执行的编号'],
  ],
  missing: [
    '请求要带上不会被使用的 triggerModel、triggerMatch，以及新的 64 位 uuid',
    '部署锁是推算的：看正在运行的执行里还停在 DISPATCHING 或 INVOKED 的部署记录，真正的锁是部署脚本在目标机器上拿的',
    '没有推送：最近一次执行和部署锁每 5 秒轮询一次',
  ],
}

// 页面现在的样子：loading 还在读（标题和面包屑只用地址里的编号），ok 读到了，missing 没有这条流水线，error 读不到
type PageState = { kind: 'loading' } | { kind: 'ok'; d: TgxData } | { kind: 'missing' } | { kind: 'error'; error: ApiError }
const state = shallowRef<PageState>(valid ? { kind: 'loading' } : { kind: 'missing' })
usePage(() => {
  const s = state.value
  if (s.kind === 'ok') {
    const p = s.d.p
    return { title: `触发 ${p.name}`, nav: 'pipeline-trigger', crumbs: [['流水线', '#/pipelines'], [p.name, `#/builds?pipeline=${p.id}`], ['触发']], api: API }
  }
  if (s.kind === 'loading') return { title: `触发流水线 #${want}`, nav: 'pipeline-trigger', crumbs: [['流水线', '#/pipelines'], ['触发']], api: API }
  if (s.kind === 'error') return { title: '读不到数据', nav: 'pipeline-trigger', crumbs: [['流水线', '#/pipelines'], ['读不到数据']] }
  return { title: '找不到页面', nav: 'pipeline-trigger', crumbs: [['流水线', '#/pipelines'], ['找不到流水线']] }
})
const signal = usePageSignal()
const r = valid ? await attempt(() => loadTrigger(Number(want), wantArt, { signal })) : null

// 会自己刷新的那一块（#tgx-sum）的数据：轮询读到新数据时换掉它，摘要和确认栏在重画的那一刻读它
let liveNow: TgxLive = r && r.ok ? r.value.live : { latest: null, locks: [] }
const live = (): TgxLive => liveNow
let poll: Poll<TgxLive> | null = null
const reload = (): Promise<void> => (poll ? poll.reload() : Promise.resolve())
// 离开页面时 setup 可能还在等数据（signal 已经中止）：那时什么也不登记
if (r && r.ok && !signal.aborted) {
  const p = r.value.p
  poll = usePoll<TgxLive>({
    service: 'pipeline',
    initial: r.value.live,
    fetch: (s) => loadLive(p, { signal: s }),
    interval: () => 5000,
    apply: (d) => { liveNow = d },
  })
}
if (r) state.value = r.ok ? { kind: 'ok', d: r.value } : isNotFound(r.error, 'PIPELINE_NOT_FOUND') ? { kind: 'missing' } : { kind: 'error', error: r.error }
const found = r && r.ok ? r.value : null
</script>

<template>
  <template v-if="found">
    <PageActions>
      <a class="btn ghost" :href="`#/builds?pipeline=${found.p.id}`">
        <Icon name="history" />
        <span class="lbl-t">执行记录</span>
      </a>
    </PageActions>
    <header class="ph">
      <div class="ph-eyebrow">触发流水线 · <span class="id">#{{ found.p.id }}</span></div>
      <h1 class="ph-title">{{ found.p.name }} <ApiTag m="POST" path="/manual_trigger/pipeline" /></h1>
      <p v-if="found.p.triggerOrigin === 'ARTIFACT'" class="ph-lede">
        <template v-if="found.sel && found.sel.kind === 'gone'">这条流水线的制品库已经被删除，不能再触发。</template>
        <template v-else>从 <b class="mono">{{ found.sel && found.sel.kind === 'list' ? found.sel.page.repository.name : found.p.originInfo.repositoryId.slice(0, 8) + '…' }}</b> 里挑一个这次要部署的制品，确认后开始执行。制品存在哪里、校验值是多少，都由服务端决定。</template>
      </p>
      <p v-else-if="found.p.triggerOrigin === 'GITHUB'" class="ph-lede">这条流水线由 GitHub 触发。在这里手动触发一次不需要任何输入，确认后开始执行。</p>
      <p v-else class="ph-lede">这条流水线来自旧版 Volcano 来源，手动触发不需要任何输入，确认后开始执行。</p>
    </header>
    <TriggerDetail :d="found" :want-art="wantArt" :live="live" :reload="reload" />
  </template>
  <ServiceErrorView
    v-else-if="state.kind === 'error'"
    :error="state.error"
    nav="pipeline-trigger"
    :crumbs="[['流水线', '#/pipelines'], ['读不到数据']]"
  />
  <NotFoundView
    v-else
    :path="`/pipelines/trigger?pipeline=${want}`"
    nav="pipeline-trigger"
    :back="['回到流水线列表', '#/pipelines']"
    :crumbs="[['流水线', '#/pipelines'], ['找不到流水线']]"
  >没有编号为 <span class="mono">#{{ want }}</span> 的流水线（PIPELINE_NOT_FOUND）。回到流水线列表，点要触发的那一条的“触发”。</NotFoundView>
</template>
