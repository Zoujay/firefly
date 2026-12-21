// 派生数据：按编号查找、排序、统计，以及执行和部署记录的生成。名字和行为都和静态页“派生数据”一节一致。
// 这些函数读的都是响应式数据：在模板或 computed 里调用，数据变了会自动重新计算
import { reactive } from 'vue'
import { addSec, dayDiff, utcStamp } from '../lib/format'
import { b36From, hexFrom } from '../lib/ids'
import { ARTIFACTS, BUILD_ROWS, DEPLOY_MSG, EXIT_CODES, PIPELINES, REPOS, SEQ, SPECIAL } from './data'
import type {
  ArtifactPipeline, Artifact, ArtifactSnapshot, Build, BuildJob, BuildStatus, DeployJob, DeployRecord, DeploySpec,
  GithubTriggerInput, JobConfig, Pipeline, Repo, RepoType, StageConfig,
} from './types'

export const pipelineById = (id: unknown): Pipeline | undefined => PIPELINES.find((p) => p.id === Number(id))
export const repoById = (id: string): Repo | undefined => REPOS.find((r) => r.id === id)
// 按短编号、id 或名字找制品库（路由和链接里三种写法都认）
export const findRepo = (k: unknown): Repo | undefined => REPOS.find((r) => String(r.seq) === String(k) || r.id === k || r.name === k)
// 制品库里的制品（按上传时间倒序）；还没有记录的库先放一个空列表进去
export const artifactsOf = (r: Repo): Artifact[] => ARTIFACTS[r.seq] || (ARTIFACTS[r.seq] = [])
export const reposByCreated = (): Repo[] => REPOS.slice().sort((a, b) => Date.parse(b.createdAt) - Date.parse(a.createdAt))
export const byUploadedDesc = (a: { uploadedAt: string }, b: { uploadedAt: string }): number => Date.parse(b.uploadedAt) - Date.parse(a.uploadedAt)
// 按阶段、任务链、链里的顺序逐个访问任务；k 是任务在整条流水线里的序号
export function eachJob(p: Pipeline, fn: (j: JobConfig, si: number, ci: number, ji: number, k: number) => void): void {
  let k = 0
  p.stageConfigs.forEach((s, si) => s.jobs.forEach((chain, ci) => chain.forEach((j, ji) => fn(j, si, ci, ji, k++))))
}
export const jobsOf = (p: Pipeline): JobConfig[] => { const out: JobConfig[] = []; eachJob(p, (j) => out.push(j)); return out }
export const deployJobsOf = (p: Pipeline): DeployJob[] => jobsOf(p).filter((j): j is DeployJob => j.pluginType === 'VOLCANO_DEPLOY')
export const snapshotOf = (repo: Repo, a: Artifact): ArtifactSnapshot => ({ repositoryName: repo.name, artifactName: a.artifactName, version: a.version, snapshot: a.snapshot, sizeBytes: a.sizeBytes, sha256: a.sha256 })

export function mkBuild(id: number, pipelineId: number, status: BuildStatus, att: number, createdAt: string, dur: number | null, trig: string | GithubTriggerInput | null): Build {
  const p = pipelineById(pipelineId) as Pipeline, sp = SPECIAL[id] || {}
  const b: Build = { id, pipelineId, status, executionAttempt: att, createdAt, durationSec: dur, finishedAt: dur != null ? addSec(createdAt, dur) : null, trigger: { kind: 'MANUAL' }, artifact: null, jobs: {}, deployments: [] }
  if (p.triggerOrigin === 'ARTIFACT' && typeof trig === 'string') {
    const repo = repoById(p.originInfo.repositoryId) as Repo, a = artifactsOf(repo).find((x) => x.artifactName === trig) as Artifact
    b.artifact = snapshotOf(repo, a)
    // 触发时冻结的是当时的内容；之后 SNAPSHOT 被覆盖过的执行，快照和制品库里现在的不一样
    if (sp.frozen) Object.assign(b.artifact, sp.frozen)
  } else if (p.triggerOrigin === 'GITHUB' && trig && typeof trig === 'object') b.trigger = { kind: 'GITHUB', ...trig }
  eachJob(p, (j, _si, _ci, _ji, k) => {
    const st = (sp.jobs && sp.jobs[j.name]) || (status === 'PENDING' ? ['PENDING', 0] : ['SUCCESS', 0])
    b.jobs[j.name] = { status: st[0], executionAttempt: st[1], jobBuildId: 7000 + (id - 1000) * 16 + k }
  })
  return b
}
// 全部执行：响应式数组，模拟执行和重试直接改里面的对象，看着它们的页面会自动更新
export const BUILDS = reactive<Build[]>(BUILD_ROWS.map((r) => mkBuild(...r)))
export const buildById = (id: unknown): Build | undefined => BUILDS.find((b) => b.id === Number(id))
export const sortedBuilds = (): Build[] => BUILDS.slice().sort((a, b) => b.id - a.id)
export const latestBuild = (): Build => sortedBuilds()[0]
export const latestBuildOf = (p: Pipeline): Build | undefined => sortedBuilds().find((b) => b.pipelineId === p.id)
// 还没有结论的执行：在排队（PENDING）或者正在运行（RUNNING）
export const buildLive = (b: Build): boolean => b.status === 'RUNNING' || b.status === 'PENDING'

// 部署记录：字段和顺序与 GET /pipeline-builds/{id}/deployments 的 deployments[] 一致
export function okOutput(b: Build, j: DeployJob, r: DeployRecord): string {
  const a = b.artifact, v = (a && a.version) || '', n = (a && a.artifactName) || ''
  const lines = ({
    'order-service': [`restarting order-service with ${n}`, 'waiting for order-service to become healthy'],
    'admin-console': [`publishing ${n} to tomcat`, 'admin console is up'],
    gateway: [`installing gateway ${v}`, `gateway ${v} is active`],
    'report-job': [`preparing report-job ${v} in /opt/firefly/report-job/releases/${r.releaseId}`, 'report-job restarted'],
  } as Record<string, string[]>)[j.pluginRaw.appName] || []
  return lines.concat(`firefly: deployed ${r.releaseId}`).join('\n') + '\n'
}
export function fillRecord(b: Build, j: DeployJob, r: DeployRecord, s: DeploySpec, rid: number): DeployRecord {
  r.phase = s.phase || 'FINISHED'
  if (r.phase === 'PENDING') return r
  if (s.nodispatch) {
    // 准备命令时就失败了（例如向制品服务要下载地址时得到 ARTIFACT_OVERWRITTEN）：命令没有发出，只写下结论
    r.result = 'FAILURE'; r.errorCode = s.code || ''; r.errorMessage = s.msg || DEPLOY_MSG[s.code || ''] || ''; r.exitCode = null; r.output = null; r.finishedAt = s.end || null
    return r
  }
  const start = s.start || ''
  r.invocationName = 'firefly-' + hexFrom('inv' + rid, 32)
  r.releaseId = utcStamp(start) + '-' + rid
  r.dispatchStartedAt = start
  if (r.phase === 'DISPATCHING') return r
  r.invocationId = 'ivk-' + b36From('ivk' + rid, 16)
  r.providerRequestId = utcStamp(start) + hexFrom('req' + rid, 18).toUpperCase()
  if (r.phase === 'INVOKED') return r
  r.result = s.result || ''
  r.exitCode = s.exit === undefined ? (s.result === 'SUCCESS' ? 0 : null) : s.exit
  if (s.result === 'FAILURE') {
    r.errorCode = s.code || (r.exitCode != null ? EXIT_CODES[r.exitCode] : '') || (r.exitCode == null ? 'VOLCANO_DEPLOY_COMMAND_FAILED' : 'VOLCANO_DEPLOY_SCRIPT_FAILED')
    // 206 是 Bootstrap 自己发现时间不够，和云助手报告的 Timeout 用同一个错误码，消息不同
    r.errorMessage = s.msg || (r.exitCode === 206 ? 'the deployment ran out of time before the command timeout' : DEPLOY_MSG[r.errorCode]) || (r.exitCode === 210 ? 'deploy script exited with a code between 200 and 210' : `deploy script exited with ${r.exitCode}`)
    r.providerErrorCode = s.pcode || ''
    r.providerErrorMessage = s.pmsg || ''
  }
  r.output = s.out !== undefined ? s.out : okOutput(b, j, r)
  r.finishedAt = s.end || null
  return r
}
export function blankRecord(j: DeployJob, jobBuildId: number, att: number): DeployRecord {
  return { jobBuildId, jobName: j.name, executionAttempt: att, instanceId: j.pluginRaw.instanceId, appName: j.pluginRaw.appName,
    phase: 'PENDING', result: '', errorCode: '', errorMessage: '', exitCode: null, providerErrorCode: '', providerErrorMessage: '', providerRequestId: '',
    invocationName: null, invocationId: '', releaseId: '', output: null, dispatchStartedAt: null, finishedAt: null }
}
export function sortDeployments(list: DeployRecord[]): DeployRecord[] { return list.sort((x, y) => x.jobBuildId - y.jobBuildId || y.executionAttempt - x.executionAttempt) }
function genDeployments(b: Build): void {
  const p = pipelineById(b.pipelineId) as Pipeline, sp = SPECIAL[b.id] || {}, items: Array<{ j: DeployJob; js: BuildJob; s: DeploySpec; rid?: number }> = []
  eachJob(p, (j, si) => {
    if (j.pluginType !== 'VOLCANO_DEPLOY') return
    const js = b.jobs[j.name]
    let specs = sp.deploy && sp.deploy[j.name]
    if (!specs) {
      if (js.status === 'SUCCESS') {
        const start = addSec(b.createdAt, 6 + si * 22 + (js.jobBuildId % 5))
        specs = [{ att: js.executionAttempt, result: 'SUCCESS', start: start.replace('Z', '.' + String(js.jobBuildId * 7919 % 999999).padStart(6, '0') + 'Z'), end: addSec(start, 28 + (b.id % 17)).replace('Z', '.' + String(js.jobBuildId * 104729 % 999999).padStart(6, '0') + 'Z') }]
      } else specs = [{ att: js.executionAttempt, phase: 'PENDING' }]
    }
    specs.forEach((s) => items.push({ j, js, s }))
  })
  // 记录按创建先后编号：先按尝试，再按任务
  items.slice().sort((x, y) => (x.s.att ?? 0) - (y.s.att ?? 0) || x.js.jobBuildId - y.js.jobBuildId).forEach((it) => { it.rid = ++SEQ.deploy })
  b.deployments = sortDeployments(items.map((it) => fillRecord(b, it.j, blankRecord(it.j, it.js.jobBuildId, it.s.att ?? 0), it.s, it.rid ?? 0)))
}
BUILDS.forEach(genDeployments)

// 阶段的状态：有任务在运行就是运行中，有失败就是失败，全部成功才是成功
export function stageState(b: Build, s: StageConfig): { status: BuildStatus; executionAttempt: number } {
  const js = s.jobs.flat().map((j) => b.jobs[j.name])
  const sts = js.map((x) => x.status)
  let status: BuildStatus = 'PENDING'
  if (sts.includes('RUNNING')) status = 'RUNNING'
  else if (sts.includes('FAILURE')) status = 'FAILURE'
  else if (sts.every((x) => x === 'SUCCESS')) status = 'SUCCESS'
  else if (sts.includes('SUCCESS') && b.status === 'RUNNING') status = 'RUNNING'
  return { status, executionAttempt: Math.max(...js.map((x) => x.executionAttempt)) }
}
// 一条制品库来源的流水线现在能选哪些制品：和 GET /api/pipelines/{pipelineId}/selectable-artifacts 一致
export function selectableFor(p: ArtifactPipeline): { repository: { id: string; name: string; type: RepoType }; uploadName: string; selectableLimit: number; items: Artifact[]; total: number } {
  const repo = repoById(p.originInfo.repositoryId) as Repo
  let items = artifactsOf(repo).slice().sort(byUploadedDesc)
  if (p.originInfo.uploadName) items = items.filter((a) => a.uploadName === p.originInfo.uploadName)
  items = items.slice(0, 100)
  return { repository: { id: repo.id, name: repo.name, type: repo.type }, uploadName: p.originInfo.uploadName || '', selectableLimit: 100, items, total: items.length }
}
// 所有库的制品放在一起，带上所属的库，按上传时间倒序
export function allArtifacts(): Array<Artifact & { repo: Repo }> {
  const out: Array<Artifact & { repo: Repo }> = []
  REPOS.forEach((r) => artifactsOf(r).forEach((a) => out.push({ ...a, repo: r })))
  return out.sort(byUploadedDesc)
}
export function stats() {
  const today = BUILDS.filter((b) => dayDiff(b.createdAt) === 0)
  const fin = BUILDS.filter((b) => b.status === 'SUCCESS' || b.status === 'FAILURE')
  const ok = fin.filter((b) => b.status === 'SUCCESS').length
  const arts = allArtifacts()
  return {
    pipelines: PIPELINES.length, byOrigin: (o: Pipeline['triggerOrigin']) => PIPELINES.filter((p) => p.triggerOrigin === o).length,
    today: today.length, todayRunning: today.filter(buildLive).length, todayFailed: today.filter((b) => b.status === 'FAILURE').length,
    rate: fin.length ? ok / fin.length : 0, finished: fin.length, repos: REPOS.length, artifacts: arts.length, uploadsToday: arts.filter((a) => dayDiff(a.uploadedAt) === 0).length,
  }
}
// 用过某个制品的执行（新的在前）
export const usedBy = (repo: Repo, name: string): Build[] => sortedBuilds().filter((b) => b.artifact && b.artifact.repositoryName === repo.name && b.artifact.artifactName === name)
// 执行冻结的 SNAPSHOT 快照和制品库里现在的内容还一致吗：不一致时返回现在的制品（内容完全相同的重新上传不算覆盖）
export function snapshotDrift(b: Build | null | undefined): Artifact | null {
  const a = b && b.artifact
  if (!a || !a.snapshot) return null
  const repo = REPOS.find((r) => r.name === a.repositoryName)
  const cur = repo && artifactsOf(repo).find((x) => x.artifactName === a.artifactName)
  return cur && (cur.sha256 !== a.sha256 || cur.sizeBytes !== a.sizeBytes) ? cur : null
}
