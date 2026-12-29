// 部署记录的小工具：状态、经过的阶段，以及正在下发或运行的记录已经用了多少秒、超时是多少、是不是已经超过 timeoutSeconds 还没有结论
// （静态页“页面：执行状态”开头的 recStatus、PHASES，“精修：执行、制品库、上传”一节的 phaseSkipped、phaseTrail 和 rec* 工具，
// 以及每秒检查超时的那段代码）。执行记录的摘要面板和执行状态页都用到它们
import { onClockTick } from '../lib/clock'
import { nowMs } from '../lib/format'
import { BUILDS, jobsOf, pipelineById } from './derived'
import { emitBuildChange } from './sim'
import type { Build, BuildStatus, DeployPhase, DeployRecord, Pipeline } from './types'

// 一条部署记录显示成什么状态：结束了看结果，PENDING 是等待，其余是运行中
export const recStatus = (r: DeployRecord): BuildStatus => (r.phase === 'FINISHED' ? (r.result as BuildStatus) : r.phase === 'PENDING' ? 'PENDING' : 'RUNNING')
export const PHASES: readonly DeployPhase[] = ['PENDING', 'DISPATCHING', 'INVOKED', 'FINISHED']
// 这一轮没有经过的阶段：准备命令时就失败（比如要下载地址时得到 ARTIFACT_OVERWRITTEN），记录从 PENDING 直接写成
// FINISHED，invocationName 一直是 null；命令没有确认发出时 invocationId 是空字符串，INVOKED 也没有经过
export function phaseSkipped(r: DeployRecord, ph: DeployPhase): boolean {
  if (r.phase !== 'FINISHED') return false
  if (ph === 'DISPATCHING') return r.invocationName == null
  if (ph === 'INVOKED') return !r.invocationId
  return false
}
export function phaseTrail(r: DeployRecord): string {
  const went = PHASES.slice(0, PHASES.indexOf(r.phase) + 1).filter((ph) => !phaseSkipped(r, ph))
  const skipped = PHASES.filter((ph) => phaseSkipped(r, ph))
  return went.join(' → ') + (skipped.length ? `（没有经过 ${skipped.join('、')}）` : '')
}

export function recLive(r: DeployRecord): boolean { return r.phase === 'DISPATCHING' || r.phase === 'INVOKED' }
function recElapsed(r: DeployRecord): number { return (nowMs() - Date.parse(r.dispatchStartedAt ?? '')) / 1000 }
export function recTimeout(b: Build, r: DeployRecord): number {
  const j = jobsOf(pipelineById(b.pipelineId) as Pipeline).find((x) => x.name === r.jobName)
  return j && j.pluginType === 'VOLCANO_DEPLOY' ? j.pluginRaw.timeoutSeconds : 300
}
// 读一下 r._over：每秒的检查把刚超时的记录标上 _over 时，用到这个结果的模板和 computed 跟着重新计算
// （“现在”不是响应式的，不读它的话，刚超时那一刻不会重新算）
export function recOverdue(b: Build, r: DeployRecord): boolean {
  void r._over
  return recLive(r) && !!r.dispatchStartedAt && recElapsed(r) >= recTimeout(b, r)
}

// 一条正在运行的部署刚刚超过 timeoutSeconds：标上 _over，通知外壳（在看它的页面刷新一次，换成“超时还没有结论”的说明）。
// 每一条记录通知一次，和静态页每秒的计时器一样
onClockTick(() => {
  BUILDS.forEach((b) => b.deployments.forEach((r) => {
    if (r._over || !recOverdue(b, r)) return
    r._over = true
    emitBuildChange(b.id, 'overdue')
  }))
})
