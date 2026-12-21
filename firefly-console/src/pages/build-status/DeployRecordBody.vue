<script setup lang="ts">
// 一条部署记录展开后的内容（静态页的 deployRecordBody）：经过的阶段、进度、错误码说明、输出和全部字段
import { computed } from 'vue'
import CopyLine from '../../components/CopyLine.vue'
import DurText from '../../components/DurText.vue'
import Elapsed from '../../components/Elapsed.vue'
import Icon from '../../components/Icon.vue'
import ProgFill from '../../components/ProgFill.vue'
import { fmtDur, fmtTime } from '../../lib/format'
import { CODE_ZH } from '../../mock/data'
import { phaseSkipped, phaseTrail, recLive, recOverdue } from '../../mock/rec'
import type { Build, DeployPluginRaw, DeployRecord } from '../../mock/types'
import LogViewer from './LogViewer.vue'
import PhaseStepper from './PhaseStepper.vue'
import RecVal from './RecVal.vue'

const props = defineProps<{ b: Build; r: DeployRecord; cfg: DeployPluginRaw }>()
const emit = defineEmits<{ raw: [att: number] }>()

const z = computed(() => (props.r.errorCode ? CODE_ZH[props.r.errorCode] : undefined))
const took = computed(() => (props.r.finishedAt && props.r.dispatchStartedAt ? fmtDur((Date.parse(props.r.finishedAt) - Date.parse(props.r.dispatchStartedAt)) / 1000) : ''))
// 正在下发或运行；over：已经超过 timeoutSeconds 还没有结论
const live = computed(() => recLive(props.r))
const over = computed(() => recOverdue(props.b, props.r))
// output 为 null：命令没有发出，或者没有拿到结果；为空字符串：拿到了云助手的结果，但它没有返回输出
const empty = computed(() => {
  const r = props.r
  return r.phase === 'PENDING' ? '这一轮还没有轮到这个任务，所以没有输出。'
    : r.phase === 'FINISHED' ? (r.output === '' ? '空 · 云助手没有返回输出：命令没有送达实例，脚本没有运行。' : '没有输出（null）：命令没有发出，或者没有拿到结果。')
      : over.value ? '已经超过 timeoutSeconds，还在等服务端写回结论；结束后才会返回输出。' : '命令还在运行，结束后才会返回输出'
})
const dots = computed(() => live.value && !over.value)
const skipNote = computed(() => (phaseSkipped(props.r, 'DISPATCHING') ? '命令没有发出：准备命令时就失败了，记录从 PENDING 直接写成 FINISHED，目标机器没有任何变化。'
  : phaseSkipped(props.r, 'INVOKED') ? '没有拿到 invocationId：命令没有确认发到实例上，所以没有经过 INVOKED。' : ''))
const meta = computed(() => (props.r.output ? '脚本输出只回传最后 8 KiB · 整体不超过 16 KiB · 链接的查询串已脱敏 · 命令结束后返回' : props.r.output === '' ? '空字符串' : 'null'))
</script>

<template>
  <div class="dep-top">
    <div class="phases" :aria-label="`部署阶段：${phaseTrail(r)}`">
      <PhaseStepper :r="r" />
    </div>
    <span class="spacer"></span>
    <button
      type="button"
      class="btn sm ghost"
      data-act="raw"
      :data-att="r.executionAttempt"
      @click="emit('raw', r.executionAttempt)"
    ><Icon name="code" />JSON</button>
  </div>
  <p v-if="skipNote" class="help ph-skipn">{{ skipNote }}</p>
  <div v-if="live" class="dep-prog">
    <div :class="['prog run', { over }]">
      <ProgFill :since="r.dispatchStartedAt ?? ''" :timeout="cfg.timeoutSeconds" />
    </div>
    <span class="help">
      <template v-if="over">已用 <Elapsed :since="r.dispatchStartedAt ?? ''" />，超过了 <DurText :sec="cfg.timeoutSeconds" />的超时，还没有结论：云助手报告 Timeout 后会记成 <code>VOLCANO_DEPLOY_COMMAND_TIMEOUT</code>，到截止时间还拿不到结果会记成 <code>VOLCANO_DEPLOY_RESULT_UNKNOWN</code>。</template>
      <template v-else>已用 <Elapsed :since="r.dispatchStartedAt ?? ''" /> / 超时 <DurText :sec="cfg.timeoutSeconds" /></template>
    </span>
  </div>
  <div v-if="z" class="explain">
    <Icon name="info" />
    <div><b class="mono">{{ r.errorCode }}</b> {{ r.errorCode === 'VOLCANO_DEPLOY_SCRIPT_FAILED' ? `部署脚本以 ${r.exitCode} 退出。` : z[0] }}{{ z[1] }}</div>
  </div>
  <div v-if="r.phase === 'PENDING' && r.executionAttempt < b.executionAttempt" class="explain">
    <Icon name="info" />
    <div>这一轮的记录停在 PENDING，说明那一轮没有执行到这个任务。</div>
  </div>
  <LogViewer
    :text="r.output === '' ? null : r.output"
    :id="`dep-log-${r.executionAttempt}`"
    :meta="meta"
    :empty="empty"
    :dots="dots"
  />
  <dl class="dl">
    <div class="">
      <dt>阶段<code>phase</code></dt>
      <dd class="mono">{{ r.phase }}</dd>
    </div>
    <div class="">
      <dt>结果<code>result</code></dt>
      <dd class="mono">
        <RecVal :x="r.result" />
      </dd>
    </div>
    <div class="">
      <dt>错误码<code>errorCode</code></dt>
      <dd class="mono">
        <RecVal :x="r.errorCode" />
      </dd>
    </div>
    <div class="">
      <dt>退出码<code>exitCode</code></dt>
      <dd class="mono">
        <RecVal :x="r.exitCode" />
      </dd>
    </div>
    <div class="full">
      <dt>错误信息<code>errorMessage</code></dt>
      <dd class="mono">
        <RecVal :x="r.errorMessage" />
      </dd>
    </div>
    <div class="">
      <dt>云助手错误码<code>providerErrorCode</code></dt>
      <dd class="mono">
        <RecVal :x="r.providerErrorCode" />
      </dd>
    </div>
    <div class="">
      <dt>云助手请求 ID<code>providerRequestId</code></dt>
      <dd class="mono">
        <CopyLine v-if="r.providerRequestId" :text="r.providerRequestId" />
        <RecVal v-else :x="r.providerRequestId" />
      </dd>
    </div>
    <div class="full">
      <dt>云助手错误信息<code>providerErrorMessage</code></dt>
      <dd class="mono">
        <RecVal :x="r.providerErrorMessage" />
      </dd>
    </div>
    <div class="">
      <dt>调用名<code>invocationName</code></dt>
      <dd class="mono">
        <CopyLine v-if="r.invocationName" :text="r.invocationName" />
        <RecVal v-else :x="r.invocationName" />
      </dd>
    </div>
    <div class="">
      <dt>调用 ID<code>invocationId</code></dt>
      <dd class="mono">
        <CopyLine v-if="r.invocationId" :text="r.invocationId" />
        <RecVal v-else :x="r.invocationId" />
      </dd>
    </div>
    <div class="">
      <dt>发布 ID<code>releaseId</code></dt>
      <dd class="mono">
        <CopyLine v-if="r.releaseId" :text="r.releaseId" />
        <RecVal v-else :x="r.releaseId" />
      </dd>
    </div>
    <div class="">
      <dt>执行轮次<code>executionAttempt</code></dt>
      <dd class="mono">{{ r.executionAttempt }}</dd>
    </div>
    <div class="">
      <dt>开始下发<code>dispatchStartedAt</code></dt>
      <dd class="mono">
        <template v-if="r.dispatchStartedAt">{{ fmtTime(r.dispatchStartedAt, true) }}</template>
        <RecVal v-else :x="null" />
      </dd>
    </div>
    <div class="">
      <dt>结束<code>finishedAt</code></dt>
      <dd class="mono">
        <template v-if="r.finishedAt">{{ fmtTime(r.finishedAt, true) }}<span v-if="took" class="t2 nobr" style="font-family:var(--sans)"> · 用时 {{ took }}</span></template>
        <RecVal v-else :x="null" />
      </dd>
    </div>
  </dl>
</template>
