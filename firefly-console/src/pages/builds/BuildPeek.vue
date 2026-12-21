<script setup lang="ts">
// 执行记录页的摘要面板（静态页的 buildPeekHtml）。
// 摘要面板很窄：制品名放不下一行时在“上传名-”和“版本.扩展名”之间折成两行，不省略版本和扩展名
import { computed } from 'vue'
import ApiTag from '../../components/ApiTag.vue'
import DurText from '../../components/DurText.vue'
import Elapsed from '../../components/Elapsed.vue'
import FileName from '../../components/FileName.vue'
import FileNameOne from '../../components/FileNameOne.vue'
import Icon from '../../components/Icon.vue'
import NoApiTag from '../../components/NoApiTag.vue'
import StChip from '../../components/StChip.vue'
import TriggerMain from '../../components/TriggerMain.vue'
import { fmtDay, fmtDur } from '../../lib/format'
import { ORIGIN_ZH, attemptZh } from '../../mock/constants'
import { buildLive, deployJobsOf, pipelineById, snapshotDrift, stageState } from '../../mock/derived'
import { PHASES, phaseSkipped, phaseTrail, recOverdue, recStatus, recTimeout } from '../../mock/rec'
import { recordOf } from '../../mock/sim'
import type { Build, DeployRecord, Pipeline } from '../../mock/types'
import { requestRetry } from '../../services/retry'

const props = defineProps<{ b: Build }>()
const emit = defineEmits<{ close: [] }>()

// 没有部署任务的执行：deployments 接口返回 404，状态和轮次都读不到
const ND_TIP = '这条流水线没有部署任务：GET /pipeline-builds/{id}/deployments 对这次执行返回 404 VOLCANO_DEPLOYMENT_NOT_FOUND，状态和轮次都读不到'
const p = computed(() => pipelineById(props.b.pipelineId) as Pipeline)
const live = computed(() => buildLive(props.b))
const nd = computed(() => !deployJobsOf(p.value).length)
const stages = computed(() => p.value.stageConfigs.map((s) => {
  const all = s.jobs.flat()
  return { s, done: all.filter((j) => props.b.jobs[j.name].status === 'SUCCESS').length, total: all.length, ...stageState(props.b, s) }
}))
const drift = computed(() => !!snapshotDrift(props.b))

// 部署任务这一轮的记录：阶段条、结果，以及实例、轮次、错误码、退出码和超时说明那一行。
// 那一行里连着的文字和静态页拼出来的一样是同一个文字节点：没有错误码时，退出码和超时前的“ · ”接在轮次后面
const deps = computed(() => deployJobsOf(p.value).map((j) => ({ j, r: recordOf(props.b, j.name) })).filter((x): x is { j: typeof x.j; r: DeployRecord } => !!x.r).map(({ j, r }) => {
  const i = PHASES.indexOf(r.phase)
  const tone = r.phase === 'FINISHED' ? (r.result === 'SUCCESS' ? ' good' : ' bad') : ''
  const over = recOverdue(props.b, r)
  const exitT = r.exitCode != null && r.exitCode !== 0 ? ` · 退出码 ${r.exitCode}` : ''
  const tail = exitT + (over ? ' · ' : '')
  return {
    j, r, over, tone,
    bars: PHASES.map((x, k) => (phaseSkipped(r, x) ? 'phskip' : k < i ? 'on' : k === i ? 'cur' : '')),
    head: ` · 轮次 ${r.executionAttempt}` + (r.errorCode ? ' · ' : tail),
    rest: r.errorCode ? tail : '',
  }
}))
const pct = (done: number, total: number): string => `${total ? Math.round((done / total) * 100) : 0}%`
</script>

<template>
  <div class="bx-ph">
    <span class="bx-ph-id">#{{ b.id }}</span>
    <StChip :s="b.status" />
    <NoApiTag v-if="nd" :tip="ND_TIP" label="无接口" />
    <button
      type="button"
      class="btn icon sm ghost"
      data-act="peek-close"
      data-fk="close"
      aria-label="关闭摘要"
      title="关闭（Esc）"
      @click="emit('close')"
    >
      <Icon name="x" />
    </button>
  </div>
  <div class="bx-pname">
    <FileNameOne :name="p.name" />
    <span class="t2">{{ ORIGIN_ZH[p.triggerOrigin] }} · 流水线 #{{ p.id }}</span>
  </div>
  <div class="bx-pb">
    <dl class="bx-kv">
      <dt>开始 · 耗时 <NoApiTag tip="pipeline_build 表没有时间列，开始时间和耗时都读不到" label="无接口" /></dt>
      <dd>{{ fmtDay(b.createdAt) }}<span class="dim"> · </span><span class="num"><Elapsed v-if="live" :since="b.createdAt" /><DurText v-else :sec="b.durationSec ?? 0" /></span></dd>
      <dt>轮次 <NoApiTag v-if="nd" :tip="ND_TIP" label="无接口" /></dt>
      <dd>{{ attemptZh(b.executionAttempt) }}<span class="dim mono"> · {{ b.executionAttempt }}</span></dd>
      <dt>
        <template v-if="b.artifact">制品</template>
        <template v-else>触发 <NoApiTag :tip="b.trigger.kind === 'GITHUB' ? '分支和提交存在 github_trigger 表里，没有接口返回' : '触发方式没有接口返回'" label="无接口" /></template>
      </dt>
      <dd>
        <template v-if="b.artifact">
          <FileName :name="b.artifact.artifactName" />
          <span v-if="drift" class="warn-t">SNAPSHOT 已被重新上传</span>
        </template>
        <TriggerMain v-else :b="b" />
      </dd>
    </dl>
    <section>
      <h3 class="bx-h">阶段进度 <NoApiTag tip="没有接口返回阶段和任务的状态" /></h3>
      <p class="bx-sum" title="每个阶段已完成的任务 / 全部任务">{{ stages.map((x) => `${x.done}/${x.total}`).join(' · ') }}</p>
      <ol class="bx-stg">
        <li v-for="(x, i) in stages" :key="i">
          <span :class="'sdot s-' + x.status"></span>
          <span class="bx-sn" :title="x.s.name">{{ i + 1 }}. {{ x.s.name }}</span>
          <span class="bx-sc">{{ x.done }}/{{ x.total }}</span>
          <span :class="'bx-bar s-' + x.status">
            <span :style="{ width: pct(x.done, x.total) }"></span>
          </span>
        </li>
      </ol>
    </section>
    <section>
      <h3 class="bx-h">部署任务 <ApiTag m="GET" path="/pipeline-builds/{id}/deployments" /></h3>
      <ul v-if="deps.length" class="bx-deps">
        <li v-for="d in deps" :key="d.j.name" class="bx-dep">
          <div class="bx-dep-top">
            <span class="bx-dep-n" :title="d.j.name">{{ d.j.name }}</span>
            <StChip :s="recStatus(d.r)" />
          </div>
          <div :class="'bx-ph4' + d.tone" :title="phaseTrail(d.r)">
            <i v-for="(c, k) in d.bars" :key="k" :class="c"></i>
            <span>{{ d.r.phase }}{{ d.r.result ? ' · ' + d.r.result : '' }}</span>
          </div>
          <div class="bx-dep-s"><span class="mono">{{ d.r.instanceId }}</span>{{ d.head }}<span v-if="d.r.errorCode" class="mono">{{ d.r.errorCode }}</span>{{ d.rest }}<span v-if="d.over" class="warn-t" style="white-space:normal">已超过 {{ fmtDur(recTimeout(b, d.r)) }}的超时，还没有结论</span></div>
        </li>
      </ul>
      <p v-else class="help">这条流水线没有部署任务。它只有 TEXT 任务，后端没有接口返回它们的状态。</p>
    </section>
    <div class="bx-acts">
      <a class="btn sm primary" :href="`#/builds/${b.id}`" data-fk="open">打开执行状态</a>
      <a class="btn sm" :href="`#/pipelines/trigger?pipeline=${p.id}`" data-fk="again"><Icon name="play" />再次触发</a>
      <button
        v-if="b.status === 'FAILURE'"
        type="button"
        class="btn sm"
        data-act="retry"
        :data-id="b.id"
        data-kbd="retry"
        data-fk="retry"
        @click="requestRetry(b.id)"
      ><Icon name="retry" />重试</button>
    </div>
  </div>
</template>
