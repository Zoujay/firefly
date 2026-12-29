<script setup lang="ts">
// 一条部署记录收起时的一行摘要：错误码、退出码和用时（静态页的 deployRecordSummary）。
// 每一段文字和静态页拼出来的一样是一个整体（文字节点的切分会影响字形位置）
import { computed } from 'vue'
import type { BuildDetail, DeployRecord } from '../../api/pipeline'
import Elapsed from '../../components/Elapsed.vue'
import { fmtDur } from '../../lib/format'
import { recOverdue } from '../../lib/rec'

const props = defineProps<{ b: BuildDetail; r: DeployRecord }>()
const took = computed(() => (props.r.finishedAt && props.r.dispatchStartedAt ? fmtDur((Date.parse(props.r.finishedAt) - Date.parse(props.r.dispatchStartedAt)) / 1000) : ''))
// 刚超时的那一刻页面整页重画（useOverdueRefresh），这里按重画那一刻算
const overdue = computed(() => recOverdue(props.r))
</script>

<template>
  <template v-if="r.phase === 'FINISHED' && r.result === 'FAILURE'">
    <span class="mono">{{ r.errorCode }}</span>
    <template v-if="r.exitCode != null"> · <span class="nobr">退出码 {{ r.exitCode }}</span></template>
    <template v-if="took"> · <span class="nobr">用时 {{ took }}</span></template>
    <template v-else> · 命令没有发出</template>
  </template>
  <template v-else-if="r.phase === 'FINISHED' && took">部署成功 · <span class="nobr">用时 {{ took }}</span> · 发布 <span class="mono">{{ r.releaseId }}</span></template>
  <template v-else-if="r.phase === 'FINISHED'">部署成功 · 发布 <span class="mono">{{ r.releaseId }}</span></template>
  <template v-else-if="r.phase === 'PENDING'">{{ r.executionAttempt < b.executionAttempt ? 'PENDING · 那一轮没有轮到这个任务' : 'PENDING · 还没有开始' }}</template>
  <template v-else-if="overdue">{{ r.phase }} · <span class="warn-t" style="white-space:normal">已超过 {{ fmtDur(r.timeoutSeconds) }}的超时，还没有结论</span></template>
  <template v-else>{{ r.phase }} · <span class="nobr">已用 <Elapsed :since="r.dispatchStartedAt ?? ''" /></span></template>
</template>
