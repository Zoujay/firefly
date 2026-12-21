// 制品在某条流水线可选范围里的名次（静态页“精修：执行、制品库、上传”一节的 selectableRank），制品详情页用它判断每条流水线能不能选到这个制品
import { artifactsOf, byUploadedDesc, repoById } from '../../mock/derived'
import type { Artifact, ArtifactPipeline } from '../../mock/types'

// 在这条流水线的可选范围里（同一个库、符合上传名限制）按上传时间排第几；0 表示不在范围里
export function selectableRank(p: ArtifactPipeline, a: Artifact): number {
  const repo = repoById(p.originInfo.repositoryId)
  if (!repo) return 0
  let all = artifactsOf(repo).slice().sort(byUploadedDesc)
  if (p.originInfo.uploadName) all = all.filter((x) => x.uploadName === p.originInfo.uploadName)
  return all.findIndex((x) => x.artifactName === a.artifactName) + 1
}
