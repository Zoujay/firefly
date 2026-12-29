// SNAPSHOT 有没有在触发之后被重新上传（静态页的 snapshotDrift 和 REPOS.find）：页面每次重画时读一次制品库，
// 取出要显示的值复制一份（制品库里现在那一份的大小、sha256、上传时间，以及制品库的短编号）
import { REPOS } from '../../mock/data'
import { snapshotDrift } from '../../mock/derived'
import type { Build } from '../../mock/types'

export interface DriftInfo {
  sizeBytes: number
  sha256: string
  uploadedAt: string
  // 制品库的短编号（“查看现在的内容”链接用）；库已经不在时为 null
  repoSeq: number | null
}
export function driftInfo(b: Build): DriftInfo | null {
  const cur = snapshotDrift(b)
  if (!cur || !b.artifact) return null
  const name = b.artifact.repositoryName
  const repo = REPOS.find((r) => r.name === name)
  return { sizeBytes: cur.sizeBytes, sha256: cur.sha256, uploadedAt: cur.uploadedAt, repoSeq: repo ? repo.seq : null }
}
