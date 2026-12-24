// 制品库页面和上传页面共用的小工具（静态页“页面：制品库”一节开头的 extOf、pipesFor、sampleFile、curlUpload），
// 以及流水线来源那一行要用的制品库状态 repoState
import type { RepoType } from '../api/artifact'
import type { ArtifactPipelineSummary, PipelineSummary } from '../api/pipeline'

// 制品的扩展名：GOLANG 没有扩展名，.tar.gz 算一个整体
export const extOf = (type: RepoType, name: string): string => (type === 'GOLANG' ? '' : name.endsWith('.tar.gz') ? 'tar.gz' : name.split('.').pop() || '')
// 从这个库里选制品的流水线；给了 uploadName（一个制品的上传名）时，只要能选到它的：不限上传名的，或者限定的就是它
export const pipesFor = (pipelines: readonly PipelineSummary[], repoId: string, uploadName?: string | null): ArtifactPipelineSummary[] =>
  pipelines.filter((p): p is ArtifactPipelineSummary => p.triggerOrigin === 'ARTIFACT' && p.originInfo.repositoryId === repoId && (!uploadName || !p.originInfo.uploadName || p.originInfo.uploadName === uploadName))
// 命令示例里的本地文件名
export const sampleFile = (type: RepoType): string => ({ JAVA: 'target/app.jar', GOLANG: 'bin/app', PYTHON: 'dist/app.tar.gz' })[type]
// 用 curl 上传的命令：-T 发送文件本身，可选的 X-Firefly-Sha256 让服务端校验内容。地址经过控制台自己的源（和页面上传走同一个代理）
export const curlUpload = (repoId: string, version: string, local: string, fileName?: string | null, sha?: string | null): string =>
  `curl --fail -T ${local}${sha ? ` \\\n  -H "X-Firefly-Sha256: ${sha}"` : ''} \\\n  "${location.origin}/artifact-api/api/artifacts/repositories/${repoId}/uploads/${version}/${fileName || ''}"`

// 一条制品库来源的流水线引用的制品库现在怎么样：读到了名字；已经删除；制品库列表没读到（不知道）。
// 不用 undefined 表示“删除了”：没读到列表时 names.get(id) 也是 undefined
export type RepoState = { name: string } | 'gone' | 'unknown'
// names 是读到的制品库列表（id → 名字），没读到时传 null
export function repoState(names: ReadonlyMap<string, string> | null, id: string): RepoState {
  if (!names) return 'unknown'
  const name = names.get(id)
  return name === undefined ? 'gone' : { name }
}
