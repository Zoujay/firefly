<script setup lang="ts">
// 执行还在排队或运行时的说明（静态页 pageBuild 里的 callout）：正在部署哪个任务；正在部署的那条记录超过 timeoutSeconds
// 还没有结论时，说明会怎样收场；以及服务重启后一直停在“运行中”时该怎么办。
// 最下面一行是页面轮询的倒计时：nextAt、failures 是 BuildPage 的 usePoll 提供的；一连串读取失败时改说“读不到最新状态”，
// 因为失败后会退避，下一次读取可能在 30 秒之后
import { computed, inject, ref } from 'vue'
import type { BuildDetail } from '../../api/pipeline'
import Elapsed from '../../components/Elapsed.vue'
import Icon from '../../components/Icon.vue'
import PollCountdown from '../../components/PollCountdown.vue'
import { fmtDur } from '../../lib/format'
import { recLive, recOverdue } from '../../lib/rec'
import { BUILD_POLL } from './data'

const props = defineProps<{ b: BuildDetail; stuckOpen: boolean }>()
const emit = defineEmits<{ toggleStuck: [open: boolean] }>()
// 页面只在登记了轮询之后才显示这段说明；没有提供时按“没有安排下一次读取”显示（倒计时是“—”）
const { nextAt, failures } = inject(BUILD_POLL, () => ({ nextAt: ref<number | null>(null), failures: ref(0) }), true)
// 正在部署的那条记录
const runRec = computed(() => props.b.deployments.find(recLive))
const runTo = computed(() => (runRec.value ? runRec.value.timeoutSeconds : 0))
// 刚超时的那一刻页面整页重画（useOverdueRefresh），这里按重画那一刻算
const runOver = computed(() => !!runRec.value && recOverdue(runRec.value))
</script>

<template>
  <div class="callout warn">
    <Icon name="activity" />
    <div style="min-width:0">
      <div class="co-t">
        <template v-if="runRec && runOver"><span class="mono">{{ runRec.jobName }}</span> 超过了 {{ fmtDur(runTo) }}的超时，还没有结论</template>
        <template v-else-if="runRec">正在部署 <span class="mono">{{ runRec.jobName }}</span></template>
        <template v-else>{{ b.status === 'PENDING' ? '正在排队' : '正在运行' }}</template>
      </div>
      <div class="co-d">
        <template v-if="runRec && runOver">命令下发到 <code class="idn">{{ runRec.instanceId }}</code> 已经 <Elapsed :since="runRec.dispatchStartedAt ?? ''" />，超过了 timeoutSeconds（{{ fmtDur(runTo) }}），记录还停在 {{ runRec.phase }}。云助手报告 Timeout 后，服务端会记成 <code>VOLCANO_DEPLOY_COMMAND_TIMEOUT</code>；到截止时间还拿不到结果，会记成 <code>VOLCANO_DEPLOY_RESULT_UNKNOWN</code>。</template>
        <template v-else-if="runRec">命令{{ runRec.phase === 'INVOKED' ? '已经通过云助手下发到' : '正在下发到' }} <code class="idn">{{ runRec.instanceId }}</code>（{{ runRec.phase }}），正在等结果。服务每 3 秒向火山引擎查询一次。</template>
        <template v-else>新执行先保存为 PENDING，再经 Outbox 和 Kafka 异步变成 RUNNING。</template>
      </div>
      <div class="co-a">
        <span v-if="failures === 0" class="poll"><span class="pdot"></span>每 3 秒刷新部署记录 · <PollCountdown :at="nextAt" /> 秒后刷新</span>
        <span v-else class="poll"><span class="pdot"></span>读不到最新状态 · <PollCountdown :at="nextAt" /> 秒后重试</span>
      </div>
      <details
        class="more-info"
        data-det="stuck"
        :open="stuckOpen"
        @toggle="emit('toggleStuck', ($event.target as HTMLDetailsElement).open)"
      >
        <summary><Icon name="chevR" />服务重启后一直停在“运行中”怎么办</summary>
        <div class="co-d" style="margin-top:6px">部署记录停在 DISPATCHING 或 INVOKED、执行却一直是 RUNNING，说明执行器没能得出结论（比如服务重启了）。这时不要重试整个执行——运行中的执行重试会得到 409，之前的记录没结束时重试会得到 500 并整体回滚。请在运维页面用 <code>POST /admin/kafka-messages/JOB/{messageUUID}/retry</code> 重新处理对应的 JOB 消息。</div>
      </details>
    </div>
  </div>
</template>
