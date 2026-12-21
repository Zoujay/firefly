// 执行的触发方式和耗时（静态页“通用片段”的 triggerSummary、buildDuration）。
// triggerSummary 的两段 HTML 换成了组件：<TriggerMain :b="b" /> 和 <TriggerSub :b="b" />，图标用 triggerIcon(b)
import type { IconName } from '../lib/icons'
import { fmtDur, nowMs } from '../lib/format'
import { pipelineById } from './derived'
import type { Build, Pipeline } from './types'

export function triggerIcon(b: Build): IconName {
  const p = pipelineById(b.pipelineId) as Pipeline
  if (b.artifact) return 'box'
  if (b.trigger.kind === 'GITHUB' || p.triggerOrigin === 'GITHUB') return 'branch'
  return 'cloud'
}
// 已经结束的执行显示耗时；还在运行的显示从创建到现在过了多久（模板里请用 <Elapsed :since="b.createdAt" /> 让它每秒走）
export function buildDuration(b: Build): string {
  if (b.durationSec != null) return fmtDur(b.durationSec)
  return fmtDur((nowMs() - Date.parse(b.createdAt)) / 1000)
}
