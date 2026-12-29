// 制品库页面和上传页面共用的小工具（静态页“页面：制品库”一节开头的 extOf、pipesFor、sampleFile、curlUpload）
import { PIPELINES } from './data'
import type { Artifact, ArtifactPipeline, Repo, RepoType } from './types'

// 制品的扩展名：GOLANG 没有扩展名，.tar.gz 算一个整体
export const extOf = (type: RepoType, name: string): string => (type === 'GOLANG' ? '' : name.endsWith('.tar.gz') ? 'tar.gz' : name.split('.').pop() || '')
// 控制台记得的、从这个库（以及这个制品的上传名）里选制品的流水线；a 只用到上传名
export const pipesFor = (r: Repo, a?: Pick<Artifact, 'uploadName'> | null): ArtifactPipeline[] =>
  PIPELINES.filter((p): p is ArtifactPipeline => p.triggerOrigin === 'ARTIFACT' && p.originInfo.repositoryId === r.id && (!a || !p.originInfo.uploadName || p.originInfo.uploadName === a.uploadName))
// 命令示例里的本地文件名
export const sampleFile = (type: RepoType): string => ({ JAVA: 'target/app.jar', GOLANG: 'bin/app', PYTHON: 'dist/app.tar.gz' })[type]
// 用 curl 上传的命令：-T 发送文件本身，可选的 X-Firefly-Sha256 让服务端校验内容
export const curlUpload = (r: Repo, version: string, local: string, fileName?: string | null, sha?: string | null): string =>
  `curl --fail -T ${local}${sha ? ` \\\n  -H "X-Firefly-Sha256: ${sha}"` : ''} \\\n  "http://localhost:9998/api/artifacts/repositories/${r.id}/uploads/${version}/${fileName || ''}"`
