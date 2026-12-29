// 制品在某条流水线可选范围里的名次（静态页“精修：执行、制品库、上传”一节的 selectableRank），制品详情页用它判断每条流水线能不能选到这个制品
import type { Artifact } from '../../api/artifact'
import type { ArtifactPipelineSummary } from '../../api/pipeline'

// arts 是这条流水线所在制品库的全部制品，按接口的顺序（上传时间倒序）。在这条流水线的可选范围里（符合它的上传名限制）排第几；
// 0 表示不在范围里
export function selectableRank(arts: readonly Artifact[], p: ArtifactPipelineSummary, a: Pick<Artifact, 'artifactName'>): number {
  const all = p.originInfo.uploadName ? arts.filter((x) => x.uploadName === p.originInfo.uploadName) : arts
  return all.findIndex((x) => x.artifactName === a.artifactName) + 1
}
