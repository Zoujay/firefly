// 触发流水线页面私有的状态和工具（静态页“触发流水线”一节的 TGX、tgxFrom，以及 pageTrigger 里的 locksOf）
import { reactive } from 'vue'
import type { DeployLock, PipelineDetail } from '../../api/pipeline'
import { deployConfigJobsOf } from '../../lib/builds'
import { ROUTEX } from '../../shell/routex'

// 请求预览是否展开、uuid 是否显示完整（跨导航保留，刷新页面后恢复默认）
export const TGX = reactive({ pvOpen: false, full: false })

// 预选的制品是从哪个页面带过来的
export function tgxFrom(): string {
  const h = ROUTEX.prev || ''
  if (/^#\/repositories\/[^/?]+\/artifacts\//.test(h)) return '制品详情页的「用它触发」'
  if (h === '#/') return '概览里的建议'
  if (/^#\/upload/.test(h)) return '上传完成后的链接'
  if (/^#\/repositories\//.test(h)) return '制品库页面的链接'
  if (/^#\/builds\//.test(h)) return '执行状态页的链接'
  return '链接里的 artifact 参数'
}

// 部署锁的一项：这条流水线的部署任务 name 要部署到 instanceId 上的 appName，而执行 #bid 的部署任务 jobName
// 还在那里部署同一个应用（phase 是那条部署记录现在的阶段）
export interface TgxLock {
  bid: number
  jobName: string
  phase: DeployLock['phase']
  instanceId: string
  appName: string
  name: string
}
// 这条流水线的部署任务里，目标机器上同一个应用还有别的部署没结束的那些（GET /api/pipelines/{pipelineId}/deploy-locks 的结果）：
// 按流水线里任务的顺序，每个任务一项；同一个任务被几次执行占着时，取执行编号最大（最新）的那一次
export function locksOf(p: Pick<PipelineDetail, 'stageConfigs'>, locks: readonly DeployLock[]): TgxLock[] {
  const out: TgxLock[] = []
  for (const j of deployConfigJobsOf(p)) {
    let h: DeployLock | null = null
    for (const l of locks) if (l.jobId === j.id && (!h || l.pipelineBuildId > h.pipelineBuildId)) h = l
    if (h) out.push({ bid: h.pipelineBuildId, jobName: h.holderJobName, phase: h.phase, instanceId: h.instanceId, appName: h.appName, name: h.jobName })
  }
  return out
}
