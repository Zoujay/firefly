// 部署记录的小工具：显示成什么状态、经过了哪些阶段，以及正在下发或运行的记录是不是已经超过 timeoutSeconds 还没有结论
// （静态页“页面：执行状态”开头的 recStatus、PHASES，“精修：执行、制品库、上传”一节的 phaseSkipped、phaseTrail 和 rec* 工具）。
// 执行记录的摘要面板、执行状态页和概览都用到它们；刚超时的那一刻由 shell/poll.ts 的 useOverdueRefresh 刷新页面
import type { BuildStatus, DeployPhase, DeployRecord } from '../api/pipeline'
import { nowMs } from './format'

// 一条部署记录显示成什么状态：结束了看结果，PENDING 是等待，其余是运行中
export const recStatus = (r: DeployRecord): BuildStatus => (r.phase === 'FINISHED' ? (r.result === 'SUCCESS' ? 'SUCCESS' : 'FAILURE') : r.phase === 'PENDING' ? 'PENDING' : 'RUNNING')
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

// 正在下发或已经发出、还没有结论
export const recLive = (r: DeployRecord): boolean => r.phase === 'DISPATCHING' || r.phase === 'INVOKED'
// 已经超过这个部署任务的 timeoutSeconds 还没有结论（从开始下发算起）
export const recOverdue = (r: DeployRecord): boolean =>
  recLive(r) && !!r.dispatchStartedAt && (nowMs() - Date.parse(r.dispatchStartedAt)) / 1000 >= r.timeoutSeconds
