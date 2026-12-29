// 上传制品页面用到的命名推导和结果预判（静态页“页面：上传制品”一节开头的 checkVersion、resolveName、outcomeFor、cleanName，
// 以及 pageUpload 里的 guessVersion）。都是纯函数，不碰页面状态
import { segOk } from '../../lib/validate'
import { artifactsOf } from '../../mock/derived'
import type { Artifact, Repo, RepoType } from '../../mock/types'

// 示例文件没有内容，只有名字和大小；真实文件是浏览器的 File
interface MockFile {
  name: string
  size: number
  mock: true
}
export type UpFile = File | MockFile
export const isMock = (f: UpFile): f is MockFile => 'mock' in f && f.mock === true

export function checkVersion(v: string): string {
  if (!v) return '请填写版本。'
  if (!segOk(v, 64)) return '1–64 个字母、数字、点、下划线或短横线，以字母或数字开头，不能包含 ..（不能有 /、空格、+ 或中文）。'
  if (/snapshot/i.test(v) && !/-SNAPSHOT$/.test(v)) return '只要提到 snapshot，就必须以大写的 -SNAPSHOT 结尾，例如 1.9.0-SNAPSHOT。'
  return ''
}

// 推导出来的制品：上传名、版本、扩展名、制品名，以及是不是 SNAPSHOT
export interface Resolved {
  uploadName: string
  version: string
  ext: string
  artifactName: string
  snapshot: boolean
}
// 与 ArtifactNaming.resolve 一致：按类型取扩展名，去掉同版本后缀，再拼出制品名
export function resolveName(type: RepoType, fileName: string, version: string): Resolved | { error: string } {
  let ext = ''
  if (type === 'JAVA') { if (fileName.endsWith('.jar')) ext = 'jar'; else if (fileName.endsWith('.war')) ext = 'war'; else return { error: 'JAVA 制品库只接受以小写 .jar 或 .war 结尾的文件（ARTIFACT_FILE_TYPE_NOT_ALLOWED）。' } }
  if (type === 'PYTHON') { if (fileName.endsWith('.tar.gz')) ext = 'tar.gz'; else if (fileName.endsWith('.zip')) ext = 'zip'; else return { error: 'PYTHON 制品库只接受 .tar.gz 或 .zip（.tgz、.whl 都不行，ARTIFACT_FILE_TYPE_NOT_ALLOWED）。' } }
  let base = ext ? fileName.slice(0, -(ext.length + 1)) : fileName
  if (base.endsWith('-' + version)) base = base.slice(0, -(version.length + 1))
  if (type === 'GOLANG' && base.includes('.')) return { error: 'GOLANG 制品没有扩展名：去掉版本后缀后，名字里不能再有点（ARTIFACT_FILE_TYPE_NOT_ALLOWED）。' }
  if (!segOk(base, 128)) return { error: '推导出的上传名不合法：需要 1–128 个字母、数字、点、下划线或短横线，以字母或数字开头（ARTIFACT_NAME_INVALID）。' }
  return { uploadName: base, version, ext, artifactName: `${base}-${version}${ext ? '.' + ext : ''}`, snapshot: version.endsWith('-SNAPSHOT') }
}

// 上传之后会怎样：新制品 201、覆盖 SNAPSHOT 200、正式版本已存在 409、同名但上传名或版本不同 409
export type Outcome =
  | { kind: 'new'; code: 201 }
  | { kind: 'conflict'; code: 409; err: 'ARTIFACT_NAME_CONFLICT'; ex: Artifact }
  | { kind: 'over'; code: 200; ex: Artifact }
  | { kind: 'exists'; code: 409; err: 'ARTIFACT_ALREADY_EXISTS'; ex: Artifact }
export function outcomeFor(r: Repo, res: Resolved): Outcome {
  const ex = artifactsOf(r).find((a) => a.artifactName === res.artifactName)
  if (!ex) return { kind: 'new', code: 201 }
  if (ex.uploadName !== res.uploadName || ex.version !== res.version) return { kind: 'conflict', code: 409, err: 'ARTIFACT_NAME_CONFLICT', ex }
  if (ex.snapshot) return { kind: 'over', code: 200, ex }
  return { kind: 'exists', code: 409, err: 'ARTIFACT_ALREADY_EXISTS', ex }
}

// 文件名不合规则时给出的改法：非法字符换成短横线，再去掉多余的短横线和点
export const cleanName = (n: string): string => n.replace(/[^A-Za-z0-9._-]+/g, '-').replace(/-+/g, '-').replace(/-(\.)/g, '$1').replace(/^[^A-Za-z0-9]+/, '').replace(/\.\.+/g, '.')

// 从文件名猜版本：先去掉扩展名，免得把 .jar 也算进 -SNAPSHOT 后面的部分
export const guessVersion = (n: string): string => { const m = n.replace(/\.(jar|war|zip|tar\.gz)$/, '').match(/-(\d+(?:\.\d+)*(?:-[A-Za-z0-9.]+)?)$/); return m ? m[1] : '' }
