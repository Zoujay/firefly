<script setup lang="ts">
// 执行记录页的摘要面板（静态页的 buildPeekHtml），数据是 GET /pipeline-builds/{id}：状态、轮次、时间、触发信息、
// 每个阶段和任务这一轮的状态、每个部署任务这一轮的部署记录。
// 摘要面板很窄：制品名放不下一行时在“上传名-”和“版本.扩展名”之间折成两行，不省略版本和扩展名
import { computed } from 'vue'
import type { BuildDetail, DeployRecord } from '../../api/pipeline'
import ApiTag from '../../components/ApiTag.vue'
import DurText from '../../components/DurText.vue'
import Elapsed from '../../components/Elapsed.vue'
import FileName from '../../components/FileName.vue'
import FileNameOne from '../../components/FileNameOne.vue'
import Icon from '../../components/Icon.vue'
import StChip from '../../components/StChip.vue'
import TriggerMain from '../../components/TriggerMain.vue'
import { buildDurationSec, buildJobsOf, buildLive, currentRecord, runSince, stageDone, stageTotal } from '../../lib/builds'
import { ORIGIN_ZH, attemptZh } from '../../lib/constants'
import { fmtDay, fmtDur } from '../../lib/format'
import { PHASES, phaseSkipped, phaseTrail, recOverdue, recStatus } from '../../lib/rec'
import { requestRetry } from '../../services/retry'

// drift：冻结的 SNAPSHOT 快照和制品库里现在的那一份不一样（页面读摘要时一起问过制品库服务）
const props = defineProps<{ b: BuildDetail; drift: boolean }>()
const emit = defineEmits<{ close: [] }>()

const live = computed(() => buildLive(props.b))
// 开始是触发时间；耗时是当前这一轮的（没结束时从这一轮开始运行的时刻算起，还没开始时从触发时刻），没有时间时是“—”
const since = computed(() => runSince(props.b))
const dur = computed(() => buildDurationSec(props.b))
// 阶段进度：服务端记下的阶段状态，已经成功的任务数 / 任务总数
const stages = computed(() => props.b.stages.map((s) => ({ s, done: stageDone(s), total: stageTotal(s) })))

// 部署任务这一轮的记录：阶段条、结果，以及实例、轮次、错误码、退出码和超时说明那一行。
// 那一行里连着的文字和静态页拼出来的一样是同一个文字节点：没有错误码时，退出码和超时前的“ · ”接在轮次后面
const deps = computed(() => buildJobsOf(props.b).filter((j) => j.pluginType === 'VOLCANO_DEPLOY')
  .map((j) => ({ j, r: currentRecord(props.b, j) })).filter((x): x is { j: typeof x.j; r: DeployRecord } => !!x.r).map(({ j, r }) => {
    const i = PHASES.indexOf(r.phase)
    const tone = r.phase === 'FINISHED' ? (r.result === 'SUCCESS' ? ' good' : ' bad') : ''
    const over = recOverdue(r)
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
    <FileNameOne :name="b.pipelineName" />
    <span class="t2">{{ ORIGIN_ZH[b.triggerOrigin] }} · 流水线 #{{ b.pipelineId }}</span>
  </div>
  <div class="bx-pb">
    <dl class="bx-kv">
      <dt>开始 · 耗时</dt>
      <dd>{{ fmtDay(b.createdAt) }}<span class="dim"> · </span><span class="num"><Elapsed v-if="live && since" :since="since" /><DurText v-else-if="!live && dur != null" :sec="dur" /><template v-else>—</template></span></dd>
      <dt>轮次</dt>
      <dd>{{ attemptZh(b.executionAttempt) }}<span class="dim mono"> · {{ b.executionAttempt }}</span></dd>
      <dt>{{ b.artifact ? '制品' : '触发' }}</dt>
      <dd>
        <template v-if="b.artifact">
          <FileName :name="b.artifact.artifactName" />
          <span v-if="drift" class="warn-t">SNAPSHOT 已被重新上传</span>
        </template>
        <TriggerMain v-else :b="b" />
      </dd>
    </dl>
    <section>
      <h3 class="bx-h">阶段进度 <ApiTag m="GET" path="/pipeline-builds/{id}" note="stages[]：每个阶段和任务这一轮的状态" /></h3>
      <p class="bx-sum" title="每个阶段已完成的任务 / 全部任务">{{ stages.map((x) => `${x.done}/${x.total}`).join(' · ') }}</p>
      <ol class="bx-stg">
        <li v-for="(x, i) in stages" :key="x.s.stageBuildId">
          <span :class="'sdot s-' + x.s.status"></span>
          <span class="bx-sn" :title="x.s.name">{{ i + 1 }}. {{ x.s.name }}</span>
          <span class="bx-sc">{{ x.done }}/{{ x.total }}</span>
          <span :class="'bx-bar s-' + x.s.status">
            <span :style="{ width: pct(x.done, x.total) }"></span>
          </span>
        </li>
      </ol>
    </section>
    <section>
      <h3 class="bx-h">部署任务 <ApiTag m="GET" path="/pipeline-builds/{id}" note="deployments[]：每个部署任务每一轮的部署记录" /></h3>
      <ul v-if="deps.length" class="bx-deps">
        <li v-for="d in deps" :key="d.j.jobBuildId" class="bx-dep">
          <div class="bx-dep-top">
            <span class="bx-dep-n" :title="d.j.name">{{ d.j.name }}</span>
            <StChip :s="recStatus(d.r)" />
          </div>
          <div :class="'bx-ph4' + d.tone" :title="phaseTrail(d.r)">
            <i v-for="(c, k) in d.bars" :key="k" :class="c"></i>
            <span>{{ d.r.phase }}{{ d.r.result ? ' · ' + d.r.result : '' }}</span>
          </div>
          <div class="bx-dep-s"><span class="mono">{{ d.r.instanceId }}</span>{{ d.head }}<span v-if="d.r.errorCode" class="mono">{{ d.r.errorCode }}</span>{{ d.rest }}<span v-if="d.over" class="warn-t" style="white-space:normal">已超过 {{ fmtDur(d.r.timeoutSeconds) }}的超时，还没有结论</span></div>
        </li>
      </ul>
      <p v-else class="help">这条流水线没有部署任务。</p>
    </section>
    <div class="bx-acts">
      <a class="btn sm primary" :href="`#/builds/${b.id}`" data-fk="open">打开执行状态</a>
      <a class="btn sm" :href="`#/pipelines/trigger?pipeline=${b.pipelineId}`" data-fk="again"><Icon name="play" />再次触发</a>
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
