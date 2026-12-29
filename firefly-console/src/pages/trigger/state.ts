// 触发流水线页面私有的状态和工具（静态页“触发流水线”一节的 TGX、tgxFrom、tgxWhyNot，以及 pageTrigger 里的 locksOf）
import { reactive } from 'vue'
import { artifactsOf, deployJobsOf, repoById } from '../../mock/derived'
import { lockHolder } from '../../mock/sim'
import type { ArtifactPipeline, Build, DeployJob, DeployRecord, Pipeline } from '../../mock/types'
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

// 链接里的制品为什么不能选：和服务端触发时返回的错误码一致（静态页返回 HTML，这里是纯文字，由模板转义）
export function tgxWhyNot(p: ArtifactPipeline, name: string): string {
  const repo = repoById(p.originInfo.repositoryId)
  if (!repo) return '流水线的制品库已经不存在（ARTIFACT_REPOSITORY_NOT_FOUND）'
  const a = artifactsOf(repo).find((x) => x.artifactName === name)
  if (!a) return `${repo.name} 里没有这个制品（ARTIFACT_NOT_FOUND）`
  if (p.originInfo.uploadName && a.uploadName !== p.originInfo.uploadName) return `它的上传名是 ${a.uploadName}，这条流水线只能选 ${p.originInfo.uploadName}（ARTIFACT_SELECTION_NOT_ALLOWED）`
  return '它已经不在最近 100 个制品之内（ARTIFACT_SELECTION_OUT_OF_RANGE）'
}

// 这条流水线的部署任务里，目标机器上同一个应用还有别的部署没结束的那些
export function locksOf(x: Pipeline): Array<{ j: DeployJob; h: { b: Build; r: DeployRecord } }> {
  const out: Array<{ j: DeployJob; h: { b: Build; r: DeployRecord } }> = []
  for (const j of deployJobsOf(x)) {
    const h = lockHolder(j.pluginRaw.instanceId, j.pluginRaw.appName, null)
    if (h) out.push({ j, h })
  }
  return out
}
