<script lang="ts">
// 正在为“查看完整的 deployments 响应”读接口：连点两次、或者读的时候页面重画了，也只开一个对话框
let rawOpening = false
</script>

<script setup lang="ts">
// 执行状态的正文（静态页 pageBuild 的页面函数、html、actions 和 mount）：状态和轮次、失败或运行中的说明、阶段与任务、
// 选中任务的详情。页面每重画一次（读到的数据变了、部署刚刚超时、点任务）就换一个新的实例（见 BuildPage.vue），这里的 setup
// 就是静态页那一次重新执行的页面函数：按传进来的这一份数据整理页面状态，之后不跟着数据变。
// b 是执行详情（GET /pipeline-builds/{id}），p 是它的流水线（GET /api/pipelines/{pipelineId}），任务按 jobId 对上配置；
// drift 是 SNAPSHOT 对比的结果（制品库里现在的那一份，没有被覆盖时为 null）
import { computed, nextTick, toRaw } from 'vue'
import { errorText } from '../../api/errors'
import { attempt } from '../../api/http'
import { getDeployments, type BuildDetail, type DeployJob, type JobConfig, type PipelineDetail } from '../../api/pipeline'
import ApiTag from '../../components/ApiTag.vue'
import DurText from '../../components/DurText.vue'
import Elapsed from '../../components/Elapsed.vue'
import FileNameOne from '../../components/FileNameOne.vue'
import Icon from '../../components/Icon.vue'
import PageActions from '../../components/PageActions.vue'
import PluginTag from '../../components/PluginTag.vue'
import SnapBadge from '../../components/SnapBadge.vue'
import StChip from '../../components/StChip.vue'
import TriggerMain from '../../components/TriggerMain.vue'
import TriggerSub from '../../components/TriggerSub.vue'
import { buildDurationSec, buildJobsOf, buildLive, configJobsOf, eachBuildJob, runSince } from '../../lib/builds'
import { ORIGIN_ZH, attemptZh } from '../../lib/constants'
import { esc } from '../../lib/esc'
import { bytesOf, fmtDay, fmtSize, fmtTime } from '../../lib/format'
import { openModal } from '../../services/modal'
import { requestRetry } from '../../services/retry'
import { toast } from '../../services/toast'
import { renderInstant } from '../../shell/page'
import type { DriftInfo } from './data'
import DeployRecords from './DeployRecords.vue'
import DeployScriptBody from './DeployScriptBody.vue'
import ExitCodeNote from './ExitCodeNote.vue'
import FailureBanner from './FailureBanner.vue'
import { RETRY_USELESS } from './hints'
import LiveCallout from './LiveCallout.vue'
import RawJsonBody from './RawJsonBody.vue'
import RecVal from './RecVal.vue'
import SnapshotNote from './SnapshotNote.vue'
import StageGraph from './StageGraph.vue'
import { BUILD_UI } from './state'

const props = defineProps<{ b: BuildDetail; p: PipelineDetail; drift: DriftInfo | null }>()
// 这个实例只显示传进来的这一份数据：数据变了时页面换一个新的实例
const b = props.b, p = props.p, drift = props.drift
// 执行里的任务（按阶段、任务链、链里的顺序）和它们的配置（按 jobId）
const jobs = buildJobsOf(b)
const cfgOf = new Map<number, JobConfig>(configJobsOf(p).map((j) => [j.id, j]))
const hasDeploy = p.deployJobCount > 0

// 第一次打开时默认选中的任务：失败的部署任务、正在运行的部署任务、正在运行的任务、第一个部署任务、第一个任务
function pick(): number | null {
  const j = jobs.find((x) => x.pluginType === 'VOLCANO_DEPLOY' && x.status === 'FAILURE') || jobs.find((x) => x.status === 'RUNNING' && x.pluginType === 'VOLCANO_DEPLOY') || jobs.find((x) => x.status === 'RUNNING') || jobs.find((x) => x.pluginType === 'VOLCANO_DEPLOY') || jobs[0]
  return j ? j.jobId : null
}
// 页面状态按执行记住：选中的任务、展开的部署记录、展开的说明
if (!BUILD_UI[b.id]) BUILD_UI[b.id] = { job: pick(), open: {}, openAtt: b.executionAttempt, det: {} }
const ui = BUILD_UI[b.id]
// 执行进入新的一轮之后，之前展开过的旧记录重新收起，只展开当前这一轮
if (ui.openAtt !== b.executionAttempt) { ui.open = {}; ui.openAtt = b.executionAttempt }
// 记下的任务不在这次执行里了：重新选
if (!jobs.some((j) => j.jobId === ui.job)) ui.job = pick()

const live = buildLive(b)
// 耗时按当前这一轮算：还在走的从这一轮开始运行的时刻算起（还没开始时从触发时刻算），结束了的是结束 − 开始
const since = runSince(b)
const dur = buildDurationSec(b)
// 阶段的状态和轮次是服务端记下的
const stages = b.stages
const failStage = stages.find((s) => s.status === 'FAILURE')
const doneStages = stages.filter((s) => s.status === 'SUCCESS').length
// 正在执行的阶段（标题下的一句话用）
const curStage = stages.find((s) => s.status === 'RUNNING') || stages[doneStages] || stages[0]
const failRec = b.deployments.find((r) => r.result === 'FAILURE' && r.executionAttempt === b.executionAttempt)
const useless = !!failRec && RETRY_USELESS.includes(failRec.errorCode)
// SNAPSHOT 在触发之后被覆盖过，而要重跑的任务里还有部署任务：重试一定会以 ARTIFACT_OVERWRITTEN 失败
const doomed = !!drift && b.status === 'FAILURE' && jobs.some((j) => j.pluginType === 'VOLCANO_DEPLOY' && j.status !== 'SUCCESS')
const retryUseless = useless || doomed
const canRetry = b.status === 'FAILURE'
// 失败时 SNAPSHOT 被覆盖的说明并进失败说明里（只留一个彩色块）；其他状态单独显示
const showNote = !(b.status === 'FAILURE' && failRec)

// 选中的任务、它的配置，以及它在第几个阶段、哪条链、链里的第几个
const sj = computed(() => jobs.find((j) => j.jobId === ui.job))
const sjCfg = computed(() => (sj.value ? cfgOf.get(sj.value.jobId) : undefined))
const deployCfg = computed(() => (sjCfg.value && sjCfg.value.pluginType === 'VOLCANO_DEPLOY' ? sjCfg.value : null))
const textCfg = computed(() => (sjCfg.value && sjCfg.value.pluginType === 'TEXT' ? sjCfg.value : null))
const where = computed(() => {
  let si0 = 0, ci0 = 0, ji0 = 0
  eachBuildJob(b, (j, _s, si, ci, ji) => { if (j.jobId === ui.job) { si0 = si; ci0 = ci; ji0 = ji } })
  return `阶段 ${si0 + 1} · 链 ${String.fromCharCode(65 + ci0)} · 第 ${ji0 + 1} 个任务`
})

// 点执行图里的一个任务：看它的详情。静态页这时整页重画；详情在视口下面时平滑地滚过去
async function pickJob(jobId: number): Promise<void> {
  ui.job = jobId
  renderInstant()
  await nextTick()
  const d = document.getElementById('job-detail')
  if (d && d.getBoundingClientRect().top > innerHeight - 120) d.scrollIntoView({ behavior: 'smooth', block: 'start' })
}
// 失败说明里的“查看部署输出”：展开那一轮的记录（不是选中的任务时先选中它，整页重画），滚到输出，焦点放进输出里
async function toLog(jobBuildId: number, att: number): Promise<void> {
  const j = jobs.find((x) => x.jobBuildId === jobBuildId)
  if (!j) return
  ui.open[`${j.jobId}:${att}`] = true
  if (ui.job !== j.jobId) { ui.job = j.jobId; renderInstant() }
  await nextTick()
  const l = document.getElementById(`dep-log-${att}`)
  if (l) {
    l.scrollIntoView({ behavior: 'smooth', block: 'center' })
    const body = l.querySelector<HTMLElement>('.lgv-body')
    if (body) body.focus({ preventScroll: true })
  }
}
// 部署脚本：流水线详情里明文返回的 pluginRaw.deployScript
function openDeployScript(j: DeployJob): void {
  const c = j.pluginRaw, script = c.deployScript.replace(/\r\n/g, '\n')
  const lines = script.replace(/\n$/, '').split('\n').length, bytes = bytesOf(script)
  openModal({
    title: `部署脚本 · <span class="mono">${esc(j.name)}</span>`, wide: true, confirm: '', cancel: '关闭',
    body: DeployScriptBody, bodyProps: { instanceId: c.instanceId, appName: c.appName, runAs: c.runAs, timeoutSeconds: c.timeoutSeconds, script, lines, bytes },
  })
}
// 一条部署记录原样的 JSON：从页面这一刻的数据里复制一份（字段和 GET /pipeline-builds/{id}/deployments 的 deployments[] 一样）
function openRaw(att: number): void {
  const job = sj.value
  const r = job ? b.deployments.find((x) => x.jobBuildId === job.jobBuildId && x.executionAttempt === att) : undefined
  openModal({ title: 'deployments[] 里的这一条', wide: true, confirm: '', cancel: '关闭', body: RawJsonBody, bodyProps: { all: false, id: b.id, value: r ? structuredClone(toRaw(r)) : null } })
}
// 完整的 deployments 响应：点的时候读一次 GET /pipeline-builds/{id}/deployments，原样显示服务端的回答。
// 读的时候离开了这个页面（地址变了）就不再打开；读不到（比如没有部署记录时的 404 VOLCANO_DEPLOYMENT_NOT_FOUND）时用提示说明
async function openRawAll(): Promise<void> {
  if (rawOpening) return
  rawOpening = true
  const at = location.hash
  try {
    const r = await attempt(() => getDeployments(b.id))
    if (location.hash !== at) return
    if (!r.ok) {
      toast(errorText(r.error), 'bad')
      return
    }
    openModal({ title: `GET /pipeline-builds/${b.id}/deployments`, wide: true, confirm: '', cancel: '关闭', body: RawJsonBody, bodyProps: { all: true, id: b.id, value: r.value } })
  } finally {
    rawOpening = false
  }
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
      <ApiTag m="GET" path="/pipeline-builds/{id}" />
    </h1>
    <p class="ph-lede">
      <template v-if="b.status === 'FAILURE'">这次执行在{{ attemptZh(b.executionAttempt) }}时停在了 <b class="mono">{{ failStage ? failStage.name : '' }}</b> 阶段。已经成功的部分会保留，{{ retryUseless ? '但这次的制品快照已经用不了，请重新触发。' : '查明原因后可以原地重试。' }}</template>
      <template v-else-if="b.status === 'RUNNING' && doneStages === stages.length">{{ stages.length }} 个阶段都已完成，正在等执行变成“成功”。</template>
      <template v-else-if="b.status === 'RUNNING' && curStage">正在执行第 {{ stages.indexOf(curStage) + 1 }} 个阶段 <b class="mono">{{ curStage.name }}</b>。部署结果出来之前，这个页面会跟着刷新。</template>
      <template v-else-if="b.status === 'PENDING'">执行已经保存，正在等 Kafka 把它变成“运行中”，通常只要一两秒。</template>
      <template v-else>{{ stages.length }} 个阶段全部成功{{ b.executionAttempt ? `，中间重试过 ${b.executionAttempt} 次` : '' }}。</template>
    </p>
  </header>
  <!-- 制品快照（或触发信息）那一格更宽，文件名一行显示完整；放不下时末尾省略，悬停看全名 -->
  <div class="card facts">
    <div class="fact">
      <div class="fact-k">执行轮次</div>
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
        <div class="fact-k">触发</div>
        <div class="fact-v">
          <TriggerMain :b="b" />
        </div>
        <div class="fact-s">
          <TriggerSub :b="b" />
        </div>
      </template>
    </div>
    <div class="fact">
      <div class="fact-k">开始时间</div>
      <div class="fact-v">{{ fmtDay(b.createdAt) }}</div>
      <div class="fact-s">{{ fmtTime(b.createdAt, true) }}</div>
    </div>
    <div class="fact">
      <div class="fact-k">耗时</div>
      <div class="fact-v num">
        <template v-if="live">
          <Elapsed v-if="since" :since="since" />
          <template v-else>—</template>
        </template>
        <DurText v-else-if="dur !== null" :sec="dur" />
        <template v-else>—</template>
      </div>
      <div class="fact-s">{{ live ? `已完成 ${doneStages} / ${stages.length} 个阶段` : `结束于 ${b.finishedAt ? fmtTime(b.finishedAt, true).slice(11) : '—'}` }}</div>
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
        <div class="co-t">全部完成</div>
        <div class="co-d">{{ hasDeploy ? `${p.deployJobCount} 个部署任务都已成功，下面可以看到每一次部署的输出。` : '这条流水线只有 TEXT 任务，它们都已成功；TEXT 任务没有输出。' }}</div>
      </div>
    </div>
  </div>
  <div v-if="showNote && drift && b.artifact" style="margin-top:12px">
    <SnapshotNote :b="b" :p="p" :a="b.artifact" :cur="drift" />
  </div>
  <section class="sec">
    <div class="sec-head">
      <h2 class="sec-title">阶段与任务 <ApiTag m="GET" path="/pipeline-builds/{id}" note="stages[].chains：每个阶段和任务的状态与轮次" /></h2>
      <span class="sec-sub">阶段依次执行；同一阶段里的任务链并行，链里的任务一个接一个。点一个任务看详情。</span>
    </div>
    <div class="card sg-card">
      <StageGraph :b="b" :picked="ui.job" @pick="pickJob" />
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
  <section v-if="sj" class="sec" id="job-detail">
    <div class="sec-head">
      <h2 class="sec-title">
        <span class="mono-title sm">{{ sj.name }}</span>
        <PluginTag :t="sj.pluginType" />
        <ApiTag m="GET" path="/pipeline-builds/{id}" :note="sj.pluginType === 'VOLCANO_DEPLOY' ? 'deployments[]：这个任务每一轮的部署记录' : 'stages[].chains[]：任务的状态、轮次和时间'" />
      </h2>
      <span class="sec-sub">{{ where }}{{ sj.pluginType === 'VOLCANO_DEPLOY' ? ' · 每一轮一条部署记录，当前这一轮展开' : '' }}</span>
    </div>
    <template v-if="deployCfg">
      <div class="dep-meta">
        <span class="pill">
          <Icon name="server" />
          <span class="mono">{{ deployCfg.pluginRaw.instanceId }}</span>
        </span>
        <span class="pill">
          <Icon name="box" />
          <span class="mono">/opt/firefly/{{ deployCfg.pluginRaw.appName }}</span>
        </span>
        <span class="pill">runAs <span class="mono">{{ deployCfg.pluginRaw.runAs }}</span></span>
        <span class="pill">超时 {{ deployCfg.pluginRaw.timeoutSeconds }} 秒</span>
        <span class="pill">jobBuildId <span class="mono">{{ sj.jobBuildId }}</span></span>
        <button type="button" class="btn sm" data-act="script" :data-job="sj.jobId" @click="openDeployScript(deployCfg)"><Icon name="code" />查看部署脚本</button>
      </div>
      <DeployRecords :b="b" :j="sj" :ui="ui" @raw="openRaw" />
      <ExitCodeNote :open="!!ui.det.exit" @toggle="(open) => (ui.det.exit = open)" />
    </template>
    <div v-else class="card pad">
      <div class="dep-top">
        <StChip :s="sj.status" />
        <span class="t2" style="font-size:13px">{{ attemptZh(sj.executionAttempt) }}</span>
      </div>
      <dl class="dl one" style="margin-top:12px">
        <div>
          <dt>文本<code>pluginRaw.text</code></dt>
          <dd class="mono">{{ textCfg ? textCfg.pluginRaw.text : '' }}</dd>
        </div>
        <div>
          <dt>任务编号<code>jobBuildId</code></dt>
          <dd class="mono">{{ sj.jobBuildId }}</dd>
        </div>
        <div>
          <dt>开始<code>startedAt</code></dt>
          <dd class="mono">
            <template v-if="sj.startedAt">{{ fmtTime(sj.startedAt, true) }}</template>
            <RecVal v-else :x="null" />
          </dd>
        </div>
        <div>
          <dt>结束<code>finishedAt</code></dt>
          <dd class="mono">
            <template v-if="sj.finishedAt">{{ fmtTime(sj.finishedAt, true) }}</template>
            <RecVal v-else :x="null" />
          </dd>
        </div>
      </dl>
      <div class="callout" style="margin-top:14px">
        <Icon name="info" />
        <div class="co-d">TEXT 插件是一个模拟插件：它只在流水线服务的日志里记一行（不包含这段文本），总是成功，没有输出可以显示。</div>
      </div>
    </div>
  </section>
</template>
