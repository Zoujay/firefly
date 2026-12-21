// 重试（静态页全局点击处理里的 [data-act="retry"] 和 confirmRetry）：页面上的重试按钮调用 requestRetry(编号)。
// 按钮上照旧保留 data-act="retry" data-id 属性（以及需要时的 data-kbd="retry"），键盘的 r 靠它们找到按钮
import { fmtDay } from '../lib/format'
import { buildById, eachJob, pipelineById, snapshotDrift } from '../mock/derived'
import { emitBuildChange, retryBuild } from '../mock/sim'
import type { Build, JobConfig, Pipeline } from '../mock/types'
import { openModal } from './modal'
import RetryConfirmBody, { type RetryInfo } from './RetryConfirmBody.vue'
import { toast } from './toast'
import { wait } from './wait'

// 重试确认：把后端的重试规则讲清楚
export function confirmRetry(b: Build): void {
  const p = pipelineById(b.pipelineId) as Pipeline, next = b.executionAttempt + 1
  const keep: JobConfig[] = [], redo: JobConfig[] = []
  eachJob(p, (j) => (b.jobs[j.name].status === 'SUCCESS' ? keep : redo).push(j))
  const deploys = redo.filter((j) => j.pluginType === 'VOLCANO_DEPLOY')
  const lastErr = b.deployments.find((r) => r.result === 'FAILURE' && r.executionAttempt === b.executionAttempt)
  const risky = !!lastErr && ['VOLCANO_DISPATCH_UNKNOWN', 'VOLCANO_DEPLOY_RESULT_UNKNOWN'].includes(lastErr.errorCode)
  const useless = !!lastErr && ['ARTIFACT_OVERWRITTEN', 'VOLCANO_DEPLOY_ARTIFACT_MISSING'].includes(lastErr.errorCode)
  // 之前的部署记录还停在 DISPATCHING 或 INVOKED 时，重试会抛 IllegalStateException，整个重试回滚
  const stuck = b.deployments.filter((r) => r.phase === 'DISPATCHING' || r.phase === 'INVOKED')
  const drift = snapshotDrift(b)
  const info: RetryInfo = {
    id: b.id, attempt: b.executionAttempt, next,
    keep: keep.map((j) => j.name), redo: redo.map((j) => j.name), deploys: deploys.map((j) => j.name),
    artifact: b.artifact ? { name: b.artifact.artifactName, sha12: b.artifact.sha256.slice(0, 12), snapshot: b.artifact.snapshot } : null,
    drift: drift ? { sha12: drift.sha256.slice(0, 12), uploaded: fmtDay(drift.uploadedAt) } : null,
    risky: risky && lastErr ? lastErr.errorCode : '',
    useless: useless && lastErr ? lastErr.errorCode : '',
    stuck: stuck.map((r) => ({ jobName: r.jobName, phase: r.phase })),
  }
  openModal({
    // 说明比较长：底部按钮固定在下面，内容从头开始显示
    title: `重试执行 #${b.id}？`, confirm: '确认重试', wide: true, long: true,
    body: RetryConfirmBody, bodyProps: { info },
    onConfirm: async () => {
      await wait(650)
      // 服务端用 FAILURE → RUNNING 的条件更新：同时发起的重试只有一次成功，其余得到 409
      if (b.status !== 'FAILURE') { toast(`执行 #${b.id} 已经不是失败状态，重试得到 409 Conflict。`, 'info'); return }
      retryBuild(b)
      toast(`执行 #${b.id} 已开始第 ${next} 次重试`)
      // 和静态页一样在提示之后刷新：看着这次执行的页面刷新，其余页面只重画导航树（见 shell/page.ts）
      emitBuildChange(b.id, 'retry')
    },
  })
}

// 页面上的重试按钮：只有失败的执行能重试，其他状态说明会得到 409
export function requestRetry(id: number | string): void {
  const b = buildById(id)
  if (b && b.status === 'FAILURE') confirmRetry(b)
  else toast('只有失败的执行可以重试，其他状态会得到 409。', 'info')
}
