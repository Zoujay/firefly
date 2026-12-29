<script setup lang="ts">
// 执行状态的正文（静态页 pageBuild 的页面函数、html、actions 和 mount）：状态和轮次、失败或运行中的说明、阶段与任务、
// 选中任务的详情。页面每重画一次（这次执行变化、点任务）就换一个新的实例（见 BuildPage.vue），这里的 setup 就是静态页
// 那一次重新执行的页面函数：按这一刻整理页面状态、读一次制品库
import { computed, nextTick, toRaw } from 'vue'
import ApiTag from '../../components/ApiTag.vue'
import DurText from '../../components/DurText.vue'
import Elapsed from '../../components/Elapsed.vue'
import FileNameOne from '../../components/FileNameOne.vue'
import Icon from '../../components/Icon.vue'
import NoApiTag from '../../components/NoApiTag.vue'
import PageActions from '../../components/PageActions.vue'
import PluginTag from '../../components/PluginTag.vue'
import SnapBadge from '../../components/SnapBadge.vue'
import StChip from '../../components/StChip.vue'
import TriggerMain from '../../components/TriggerMain.vue'
import TriggerSub from '../../components/TriggerSub.vue'
import { esc } from '../../lib/esc'
import { bytesOf, fmtDay, fmtSize, fmtTime } from '../../lib/format'
import { ORIGIN_ZH, attemptZh } from '../../mock/constants'
import { buildLive, deployJobsOf, eachJob, jobsOf, stageState } from '../../mock/derived'
import { recordOf } from '../../mock/sim'
import type { Build, DeployJob, JobConfig, Pipeline } from '../../mock/types'
import { openModal } from '../../services/modal'
import { requestRetry } from '../../services/retry'
import { renderInstant } from '../../shell/page'
import DeployRecords from './DeployRecords.vue'
import DeployScriptBody from './DeployScriptBody.vue'
import { driftInfo } from './drift'
import ExitCodeNote from './ExitCodeNote.vue'
import FailureBanner from './FailureBanner.vue'
import { RETRY_USELESS } from './hints'
import LiveCallout from './LiveCallout.vue'
import RawJsonBody from './RawJsonBody.vue'
import SnapshotNote from './SnapshotNote.vue'
import StageGraph from './StageGraph.vue'
import { BUILD_UI } from './state'

const props = defineProps<{ b: Build; p: Pipeline }>()
// 页面是按编号打开的：执行和流水线在这个页面存在期间不会换
const b = props.b, p = props.p
const jobs = jobsOf(p)
// 没有部署任务的执行：deployments 接口对它返回 404 VOLCANO_DEPLOYMENT_NOT_FOUND，状态、轮次、触发信息都读不到
const hasDeploy = deployJobsOf(p).length > 0
const nd = (what: string): string => `这条流水线没有部署任务：GET /pipeline-builds/{id}/deployments 对这次执行返回 404 VOLCANO_DEPLOYMENT_NOT_FOUND，${what}读不到`

// 第一次打开时默认选中的任务：失败的部署任务、正在运行的部署任务、正在运行的任务、第一个部署任务、第一个任务
function pick(): string {
  const cur = (j: JobConfig) => b.jobs[j.name]
  return (jobs.find((j) => j.pluginType === 'VOLCANO_DEPLOY' && cur(j).status === 'FAILURE') || jobs.find((j) => cur(j).status === 'RUNNING' && j.pluginType === 'VOLCANO_DEPLOY') || jobs.find((j) => cur(j).status === 'RUNNING') || jobs.find((j) => j.pluginType === 'VOLCANO_DEPLOY') || jobs[0]).name
}
// 页面状态按执行记住：选中的任务、展开的部署记录、展开的说明
if (!BUILD_UI[b.id]) BUILD_UI[b.id] = { job: pick(), open: {}, openAtt: b.executionAttempt, det: {} }
const ui = BUILD_UI[b.id]
// 执行进入新的一轮之后，之前展开过的旧记录重新收起，只展开当前这一轮
if (ui.openAtt !== b.executionAttempt) { ui.open = {}; ui.openAtt = b.executionAttempt }
// SNAPSHOT 有没有在触发之后被重新上传：和静态页一样每次重画时读一次制品库
const drift = driftInfo(b)

const live = computed(() => buildLive(b))
const stages = computed(() => p.stageConfigs.map((s) => ({ s, ...stageState(b, s) })))
const failStage = computed(() => stages.value.find((x) => x.status === 'FAILURE'))
const doneStages = computed(() => stages.value.filter((x) => x.status === 'SUCCESS').length)
// 正在执行的阶段（标题下的一句话用）
const curStage = computed(() => stages.value.find((x) => x.status === 'RUNNING') || stages.value[doneStages.value] || stages.value[0])
const failRec = computed(() => b.deployments.find((r) => r.result === 'FAILURE' && r.executionAttempt === b.executionAttempt))
const useless = computed(() => !!failRec.value && RETRY_USELESS.includes(failRec.value.errorCode))
// SNAPSHOT 在触发之后被覆盖过，而要重跑的任务里还有部署任务：重试一定会以 ARTIFACT_OVERWRITTEN 失败
const doomed = computed(() => !!drift && b.status === 'FAILURE' && deployJobsOf(p).some((j) => b.jobs[j.name].status !== 'SUCCESS'))
const retryUseless = computed(() => useless.value || doomed.value)
const canRetry = computed(() => b.status === 'FAILURE')
// 失败时 SNAPSHOT 被覆盖的说明并进失败说明里（只留一个彩色块）；其他状态单独显示
const showNote = computed(() => !(b.status === 'FAILURE' && failRec.value))

// 选中的任务：在第几个阶段、哪条链、链里的第几个
const sj = computed(() => jobs.find((j) => j.name === ui.job) as JobConfig)
const sjs = computed(() => b.jobs[sj.value.name])
const where = computed(() => {
  let si0 = 0, ci0 = 0, ji0 = 0
  eachJob(p, (j, si, ci, ji) => { if (j.name === ui.job) { si0 = si; ci0 = ci; ji0 = ji } })
  return `阶段 ${si0 + 1} · 链 ${String.fromCharCode(65 + ci0)} · 第 ${ji0 + 1} 个任务`
})
const sjRec = computed(() => recordOf(b, sj.value.name) || b.deployments.find((r) => r.jobName === sj.value.name))

// 点执行图里的一个任务：看它的详情。静态页这时整页重画；详情在视口下面时平滑地滚过去
async function pickJob(name: string): Promise<void> {
  ui.job = name
  renderInstant()
  await nextTick()
  const d = document.getElementById('job-detail')
  if (d && d.getBoundingClientRect().top > innerHeight - 120) d.scrollIntoView({ behavior: 'smooth', block: 'start' })
}
// 失败说明里的“查看部署输出”：展开那一轮的记录（不是选中的任务时先选中它，整页重画），滚到输出，焦点放进输出里
async function toLog(job: string, att: number): Promise<void> {
  ui.open[`${job}:${att}`] = true
  if (ui.job !== job) { ui.job = job; renderInstant() }
  await nextTick()
  const l = document.getElementById(`dep-log-${att}`)
  if (l) {
    l.scrollIntoView({ behavior: 'smooth', block: 'center' })
    const body = l.querySelector<HTMLElement>('.lgv-body')
    if (body) body.focus({ preventScroll: true })
  }
}
// 部署脚本：GET /pipeline 明文返回的 pluginRaw.deployScript
function openDeployScript(j: DeployJob): void {
  const c = j.pluginRaw, script = c.deployScript.replace(/\r\n/g, '\n')
  const lines = script.replace(/\n$/, '').split('\n').length, bytes = bytesOf(script)
  openModal({
    title: `部署脚本 · <span class="mono">${esc(j.name)}</span>`, wide: true, confirm: '', cancel: '关闭',
    body: DeployScriptBody, bodyProps: { instanceId: c.instanceId, appName: c.appName, runAs: c.runAs, timeoutSeconds: c.timeoutSeconds, script, lines, bytes },
  })
}
// 一条部署记录原样的 JSON：按打开那一刻复制一份
function openRaw(att: number): void {
  const r = b.deployments.find((x) => x.jobName === ui.job && x.executionAttempt === att)
  openModal({ title: 'deployments[] 里的这一条', wide: true, confirm: '', cancel: '关闭', body: RawJsonBody, bodyProps: { all: false, id: b.id, value: r ? structuredClone(toRaw(r)) : null } })
}
// 完整的 deployments 响应
function openRawAll(): void {
  const raw = toRaw(b)
  const value = structuredClone({ pipelineBuildId: raw.id, pipelineBuildStatus: raw.status, executionAttempt: raw.executionAttempt, artifact: raw.artifact, deployments: raw.deployments })
  openModal({ title: `GET /pipeline-builds/${b.id}/deployments`, wide: true, confirm: '', cancel: '关闭', body: RawJsonBody, bodyProps: { all: true, id: b.id, value } })
}
</script>

<template>
  <!-- 重试没有用（快照已被覆盖、没有快照）时，主按钮是“再次触发”，重试降为普通按钮 -->
  <PageActions>
    <a :class="['btn', { primary: canRetry && retryUseless }]" :href="`#/pipelines/trigger?pipeline=${p.id}`">
      <Icon name="play" />
      <span class="lbl-t">再次触发</span>
    </a>
    <template v-if="canRetry">
      <ApiTag m="POST" path="/pipeline-builds/{id}/retry" />
      <button
        type="button"
        :class="['btn', { primary: !retryUseless }]"
        data-act="retry"
        :data-id="b.id"
        @click="requestRetry(b.id)"
      >
        <Icon name="retry" />
        <span class="lbl-t">重试</span>
      </button>
    </template>
  </PageActions>
  <header class="ph">
    <div class="ph-eyebrow">
      <a href="#/builds">执行记录</a>
      <span class="dim">/</span>
      <span class="mono">#{{ b.id }}</span>
      <span class="dim">·</span>
      <span>{{ ORIGIN_ZH[p.triggerOrigin] }}</span>
    </div>
    <h1 class="ph-title">
      <span class="mono-title">{{ p.name }}</span>
      <StChip :s="b.status" lg />
      <ApiTag v-if="hasDeploy" m="GET" path="/pipeline-builds/{id}/deployments" />
      <NoApiTag v-else tip="只有含 VOLCANO_DEPLOY 任务的执行能查到状态，这条流水线没有部署任务" />
    </h1>
    <p class="ph-lede">
      <template v-if="b.status === 'FAILURE'">这次执行在{{ attemptZh(b.executionAttempt) }}时停在了 <b class="mono">{{ failStage ? failStage.s.name : '' }}</b> 阶段。已经成功的部分会保留，{{ retryUseless ? '但这次的制品快照已经用不了，请重新触发。' : '查明原因后可以原地重试。' }}</template>
      <template v-else-if="b.status === 'RUNNING' && doneStages === stages.length">{{ stages.length }} 个阶段都已完成，正在等执行变成“成功”。</template>
      <template v-else-if="b.status === 'RUNNING'">正在执行第 {{ stages.indexOf(curStage) + 1 }} 个阶段 <b class="mono">{{ curStage.s.name }}</b>。部署结果出来之前，这个页面会跟着刷新。</template>
      <template v-else-if="b.status === 'PENDING'">执行已经保存，正在等 Kafka 把它变成“运行中”，通常只要一两秒。</template>
      <template v-else>{{ stages.length }} 个阶段全部成功{{ b.executionAttempt ? `，中间重试过 ${b.executionAttempt} 次` : '' }}。</template>
    </p>
  </header>
  <!-- 制品快照（或触发信息）那一格更宽，文件名一行显示完整；放不下时末尾省略，悬停看全名 -->
  <div class="card facts">
    <div class="fact">
      <div class="fact-k">执行轮次 <NoApiTag v-if="!hasDeploy" :tip="nd('执行轮次')" label="无接口" /></div>
      <div class="fact-v">{{ attemptZh(b.executionAttempt) }}</div>
      <div class="fact-s mono">executionAttempt = {{ b.executionAttempt }}</div>
    </div>
    <div class="fact fact-wide">
      <template v-if="b.artifact">
        <div class="fact-k">制品快照</div>
        <div class="fact-v">
          <FileNameOne :name="b.artifact.artifactName" />
          <SnapBadge :a="b.artifact" />
        </div>
        <div class="fact-s">{{ fmtSize(b.artifact.sizeBytes) }} · sha256 <span class="mono">{{ b.artifact.sha256.slice(0, 12) }}…</span><template v-if="drift"> · <span class="warn-t">已被重新上传</span></template></div>
      </template>
      <template v-else>
        <div class="fact-k">触发 <NoApiTag :tip="b.trigger.kind === 'GITHUB' ? '分支和提交存在 github_trigger 表里，没有接口返回' : '触发方式没有接口返回'" /></div>
        <div class="fact-v">
          <TriggerMain :b="b" />
        </div>
        <div class="fact-s">
          <TriggerSub :b="b" />
        </div>
      </template>
    </div>
    <div class="fact">
      <div class="fact-k">开始时间 <NoApiTag tip="pipeline_build 表没有时间列" /></div>
      <div class="fact-v">{{ fmtDay(b.createdAt) }}</div>
      <div class="fact-s">{{ fmtTime(b.createdAt, true) }}</div>
    </div>
    <div class="fact">
      <div class="fact-k">耗时 <NoApiTag tip="没有开始和结束时间，耗时也就算不出来" /></div>
      <div class="fact-v num">
        <Elapsed v-if="live" :since="b.createdAt" />
        <DurText v-else :sec="b.durationSec ?? 0" />
      </div>
      <div class="fact-s">{{ live ? `已完成 ${doneStages} / ${stages.length} 个阶段` : `结束于 ${fmtTime(b.finishedAt, true).slice(11)}` }}</div>
    </div>
  </div>
  <!-- 失败或运行中的说明 -->
  <div v-if="b.status === 'FAILURE' && failRec" style="margin-top:16px">
    <FailureBanner :b="b" :p="p" :rec="failRec" :drift="drift" :doomed="doomed" @to-log="toLog" />
  </div>
  <div v-else-if="live" style="margin-top:16px">
    <LiveCallout :b="b" :stuck-open="!!ui.det.stuck" @toggle-stuck="(open) => (ui.det.stuck = open)" />
  </div>
  <div v-else-if="b.status === 'SUCCESS'" style="margin-top:16px">
    <div class="callout ok">
      <Icon name="check" />
      <div style="min-width:0">
        <div class="co-t">全部完成 <NoApiTag v-if="!hasDeploy" :tip="nd('“全部完成”这个状态')" label="无接口" /></div>
        <div class="co-d">{{ hasDeploy ? `${deployJobsOf(p).length} 个部署任务都已成功，下面可以看到每一次部署的输出。` : '这条流水线只有 TEXT 任务，后端没有接口返回它们的状态和日志；这里的“成功”是演示数据。' }}</div>
      </div>
    </div>
  </div>
  <div v-if="showNote && drift && b.artifact" style="margin-top:12px">
    <SnapshotNote :b="b" :p="p" :a="b.artifact" :cur="drift" />
  </div>
  <section class="sec">
    <div class="sec-head">
      <h2 class="sec-title">阶段与任务 <NoApiTag tip="没有接口返回阶段和任务的状态与轮次；结构来自 GET /pipeline?uuid=，部署任务的轮次可以从 deployments 推出来" /></h2>
      <span class="sec-sub">阶段依次执行；同一阶段里的任务链并行，链里的任务一个接一个。点一个任务看详情。</span>
    </div>
    <div class="card sg-card">
      <StageGraph :b="b" :p="p" :picked="ui.job" @pick="pickJob" />
      <div class="g-legend">
        <span><span class="sdot s-SUCCESS"></span>成功</span>
        <span><span class="sdot s-FAILURE"></span>失败</span>
        <span><span class="sdot s-RUNNING"></span>运行中</span>
        <span><span class="sdot s-PENDING"></span>等待</span>
        <span>轮次 = executionAttempt</span>
        <span class="spacer"></span>
        <button
          v-if="hasDeploy"
          type="button"
          class="linkish"
          data-act="raw-all"
          style="font-size:12px"
          @click="openRawAll"
        ><Icon name="code" /> 查看完整的 deployments 响应</button>
      </div>
    </div>
  </section>
  <section class="sec" id="job-detail">
    <div class="sec-head">
      <h2 class="sec-title">
        <span class="mono-title sm">{{ sj.name }}</span>
        <PluginTag :t="sj.pluginType" />
        <ApiTag v-if="sj.pluginType === 'VOLCANO_DEPLOY'" m="GET" path="/pipeline-builds/{id}/deployments" />
        <NoApiTag v-else tip="TEXT 任务的状态和日志没有接口" />
      </h2>
      <span class="sec-sub">{{ where }}{{ sj.pluginType === 'VOLCANO_DEPLOY' ? ' · 每一轮一条部署记录，当前这一轮展开' : '' }}</span>
    </div>
    <template v-if="sj.pluginType === 'VOLCANO_DEPLOY'">
      <div class="dep-meta">
        <span class="pill">
          <Icon name="server" />
          <span class="mono">{{ sj.pluginRaw.instanceId }}</span>
        </span>
        <span class="pill">
          <Icon name="box" />
          <span class="mono">/opt/firefly/{{ sj.pluginRaw.appName }}</span>
        </span>
        <span class="pill">runAs <span class="mono">{{ sj.pluginRaw.runAs }}</span></span>
        <span class="pill">超时 {{ sj.pluginRaw.timeoutSeconds }} 秒</span>
        <span class="pill">jobBuildId <span class="mono">{{ sjRec ? sjRec.jobBuildId : sjs.jobBuildId }}</span></span>
        <button type="button" class="btn sm" data-act="script" :data-job="sj.name" @click="openDeployScript(sj)"><Icon name="code" />查看部署脚本</button>
      </div>
      <DeployRecords :b="b" :j="sj" :ui="ui" @raw="openRaw" />
      <ExitCodeNote :open="!!ui.det.exit" @toggle="(open) => (ui.det.exit = open)" />
    </template>
    <div v-else class="card pad">
      <div class="dep-top">
        <StChip :s="sjs.status" />
        <span class="t2" style="font-size:13px">{{ attemptZh(sjs.executionAttempt) }}</span>
      </div>
      <dl class="dl one" style="margin-top:12px">
        <div>
          <dt>文本<code>pluginRaw.text</code></dt>
          <dd class="mono">{{ sj.pluginRaw.text }}</dd>
        </div>
        <div>
          <dt>任务编号<code>jobBuildId</code></dt>
          <dd class="mono">{{ sjs.jobBuildId }} <NoApiTag tip="只有部署任务的 jobBuildId 能从 deployments 里读到；TEXT 任务的没有接口返回" label="无接口" /></dd>
        </div>
      </dl>
      <div class="callout" style="margin-top:14px">
        <Icon name="info" />
        <div class="co-d">TEXT 插件只把这句话打印到服务日志里，并且总是成功。后端没有接口返回 TEXT 任务的状态和日志，这里的状态是演示数据。</div>
      </div>
    </div>
  </section>
</template>
