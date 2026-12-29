// 命名规则：与 firefly-artifact 的 ArtifactNaming.resolve 和 ArtifactRepositoryType 一致（静态页“精修：执行、制品库、上传”一节）。
// 例子的第 4 列是说明文字，NAMING_COMMON 里有的含 HTML（<span class="nobr">），按静态页的写法用 v-html 显示
import type { Artifact, RepoType } from '../api/artifact'
import { byUploadedDesc } from './builds'

// 每一条例子：[文件名, 版本, 得到的制品名或错误码, 说明]
type NamingExample = [string, string, string, string]
interface NamingRule {
  name: string
  accept: string
  note: string
  ok: NamingExample[]
  bad: NamingExample[]
}
export const NAMING_RULES: Record<RepoType, NamingRule> = {
  JAVA: { name: 'Java', accept: '.jar 或 .war 文件', note: '扩展名只认小写，不检查文件内容；部署时作为单个文件放进发布目录。',
    ok: [['order-service.jar', '1.8.2', 'order-service-1.8.2.jar', ''], ['order-service-1.8.2.jar', '1.8.2', 'order-service-1.8.2.jar', '文件名里已经带着同一个版本，只去掉一次'], ['order-service.jar', '1.9.0-SNAPSHOT', 'order-service-1.9.0-SNAPSHOT.jar', 'SNAPSHOT，之后可以被同名上传覆盖'], ['app-1.0.jar', '2.0', 'app-1.0-2.0.jar', '版本不同，文件名里的 1.0 留在上传名里']],
    bad: [['order-service.JAR', '1.8.2', 'ARTIFACT_FILE_TYPE_NOT_ALLOWED', '扩展名是大写的'], ['app.zip', '1.0', 'ARTIFACT_FILE_TYPE_NOT_ALLOWED', 'JAVA 只接受 .jar 和 .war'], ['app.jar.sha1', '1.0', 'ARTIFACT_FILE_TYPE_NOT_ALLOWED', '最后的扩展名不是 .jar']] },
  GOLANG: { name: 'Go', accept: '没有扩展名的 Linux 可执行文件', note: '前 4 个字节必须是 ELF 文件头（用 GOOS=linux 编译），不检查 CPU 架构；部署时作为单个可执行文件放置。',
    ok: [['gateway', '0.4.0', 'gateway-0.4.0', ''], ['gateway-0.4.0', '0.4.0', 'gateway-0.4.0', '文件名里已经带着同一个版本，只去掉一次']],
    bad: [['gateway-0.4.0', '0.5.0', 'ARTIFACT_FILE_TYPE_NOT_ALLOWED', '版本不同，去掉不了；上传名 gateway-0.4.0 里有“.”'], ['gateway.exe', '0.4.2', 'ARTIFACT_FILE_TYPE_NOT_ALLOWED', 'GOLANG 制品不能带扩展名'], ['gateway', '0.4.2', 'ARTIFACT_FILE_TYPE_NOT_ALLOWED', '内容不是 ELF：在 macOS 或 Windows 上编译的']] },
  PYTHON: { name: 'Python', accept: '.tar.gz 或 .zip 包', note: '.tar.gz 整体算一个扩展名，不检查文件内容；部署时自动解包到发布目录。',
    ok: [['report-job.tar.gz', '1.0.0', 'report-job-1.0.0.tar.gz', ''], ['report.job.tar.gz', '1.0', 'report.job-1.0.tar.gz', '上传名是 report.job，可以带点'], ['report.zip', '0.9', 'report-0.9.zip', '']],
    bad: [['report.tgz', '1.0', 'ARTIFACT_FILE_TYPE_NOT_ALLOWED', '.tgz 不认，要写成 .tar.gz'], ['report.whl', '1.0', 'ARTIFACT_FILE_TYPE_NOT_ALLOWED', 'wheel 包不行'], ['report.tar', '1.0', 'ARTIFACT_FILE_TYPE_NOT_ALLOWED', '没有压缩的 .tar 不行']] },
}
// 三种类型都一样的规则：先检查版本和文件名本身
export const NAMING_COMMON: NamingExample[] = [['order-service.jar', '1.9.0-snapshot', 'ARTIFACT_NAME_INVALID', '提到 snapshot 就必须以大写的 <span class="nobr">-SNAPSHOT</span> 结尾'], ['app (1).jar', '1.0', 'ARTIFACT_NAME_INVALID', '文件名里有空格和括号'], ['app.jar', '1.0+build.7', 'ARTIFACT_NAME_INVALID', '版本里不能有 +']]
export const acceptLine = (t: RepoType): string => `只接受${/^[.A-Za-z]/.test(NAMING_RULES[t].accept) ? ' ' : ''}${NAMING_RULES[t].accept}`

// POST /api/artifacts/repositories 可能返回的错误：[错误码, HTTP 状态, 什么时候]
export const REPO_CREATE_ERRORS: Array<[string, number, string]> = [
  ['ARTIFACT_REPOSITORY_INVALID', 400, '请求体缺失或不是合法的 JSON，或者名称、类型、描述、bucket 有一项不合规则；只报告第一个'],
  ['ARTIFACT_BUCKET_NOT_FOUND', 400, 'HeadBucket 说这个 bucket 不存在'],
  ['ARTIFACT_BUCKET_REGION_MISMATCH', 400, 'bucket 不在 cn-beijing 地域'],
  ['ARTIFACT_BUCKET_CHECK_FAILED', 502, 'HeadBucket 本身失败（凭证、权限或网络），消息里带 TOS 的状态码、错误码和 requestId'],
  ['ARTIFACT_REPOSITORY_NAME_EXISTS', 409, '名称已经被占用，和类型无关'],
  ['', 415, 'Content-Type 不是 application/json；这是 Spring 的默认错误体，没有 code 字段'],
]

// 版本建议：这个上传名最新正式版本的下一个补丁版本；已经有 SNAPSHOT 时，给出覆盖它的选项。arts 是这个制品库的制品
export function versionSuggestions(arts: readonly Artifact[] | null | undefined, uploadName: string | null | undefined): { latest: Artifact | null; next: string; snaps: Artifact[]; all: Artifact[] } | null {
  if (!arts || !uploadName) return null
  const mine = arts.filter((a) => a.uploadName === uploadName).sort(byUploadedDesc)
  if (!mine.length) return null
  const num = (v: string): number[] | null => (/^\d+(\.\d+)*$/.test(v) ? v.split('.').map(Number) : null)
  const cmp = (x: number[], y: number[]): number => { for (let i = 0; i < Math.max(x.length, y.length); i++) { const d = (x[i] || 0) - (y[i] || 0); if (d) return d } return 0 }
  const rel = mine.filter((a) => !a.snapshot && num(a.version)).sort((a, b) => cmp(num(b.version) as number[], num(a.version) as number[]))
  let next = ''
  if (rel.length) {
    const n = num(rel[0].version) as number[]
    while (n.length < 3) n.push(0)
    do { n[n.length - 1] += 1; next = n.join('.') } while (mine.some((a) => a.version === next))
  }
  return { latest: rel[0] || null, next, snaps: mine.filter((a) => a.snapshot), all: mine }
}
