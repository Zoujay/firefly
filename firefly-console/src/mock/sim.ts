// 模拟执行：触发、重试之后每 1.3 秒推进一步。改的都是响应式的 BUILDS 里的对象，读到这些数据的地方会自动更新；
// 静态页在什么时候刷新正在看的页面，由 onBuildChange 通知外壳（见 shell/page.ts 的 usePageRefresh）
import { nowIso, utcStamp } from '../lib/format'
import { b36From, hexFrom } from '../lib/ids'
import { DEPLOY_MSG, SEQ } from './data'
import { BUILDS, artifactsOf, blankRecord, eachJob, fillRecord, mkBuild, okOutput, pipelineById, repoById, snapshotDrift, snapshotOf, sortDeployments, sortedBuilds, stageState } from './derived'
import type { Artifact, Build, DeployRecord, Pipeline, Repo } from './types'

const SIMS = new Map<number, ReturnType<typeof setInterval>>()

// 一次执行的数据变了，静态页会在这一刻刷新正在看的页面：模拟执行走了一步（step）、确认重试之后（retry，
// 由 services/retry.ts 在提示之后发出，和静态页的顺序一样）、一条正在运行的部署刚刚超过 timeoutSeconds（overdue，见 rec.ts）。
// 外壳登记了一个监听，按静态页的 refresh() 处理（见 shell/page.ts）
type BuildChangeCause = 'step' | 'retry' | 'overdue'
interface BuildChange {
  // 变化的是哪一次执行
  id: number
  cause: BuildChangeCause
}
const changeListeners = new Set<(c: BuildChange) => void>()
// 登记一个监听；返回取消登记的函数
export function onBuildChange(fn: (c: BuildChange) => void): () => void {
  changeListeners.add(fn)
  return () => {
    changeListeners.delete(fn)
  }
}
export function emitBuildChange(id: number, cause: BuildChangeCause): void {
  for (const fn of Array.from(changeListeners)) fn({ id, cause })
}

function simulate(b: Build): void {
  if (SIMS.has(b.id)) return
  const p = pipelineById(b.pipelineId) as Pipeline
  const timer = setInterval(() => {
    const changed = stepBuild(b, p)
    if (!changed) { clearInterval(timer); SIMS.delete(b.id) }
    else emitBuildChange(b.id, 'step')
  }, 1300)
  SIMS.set(b.id, timer)
}
// 同一台机器上同一个应用的另一次部署还没结束（记录停在 DISPATCHING 或 INVOKED）：Bootstrap 拿不到锁，以 201 退出
export function lockHolder(instanceId: string, appName: string, exceptBuild?: Build | null): { b: Build; r: DeployRecord } | null {
  for (const x of sortedBuilds()) {
    if (x === exceptBuild || x.status !== 'RUNNING') continue
    const r = x.deployments.find((d) => (d.phase === 'DISPATCHING' || d.phase === 'INVOKED') && d.instanceId === instanceId && d.appName === appName)
    if (r) return { b: x, r }
  }
  return null
}
export function recordOf(b: Build, name: string): DeployRecord | undefined { return b.deployments.find((r) => r.jobName === name && r.executionAttempt === b.jobs[name].executionAttempt) }
// 向制品服务要下载地址时发现快照对不上：记录从 PENDING 直接写成结论，命令不会发到实例上
function finishOverwritten(b: Build, r: DeployRecord): void {
  r.phase = 'FINISHED'; r.result = 'FAILURE'; r.errorCode = 'ARTIFACT_OVERWRITTEN'
  r.errorMessage = `Artifact ${b.artifact ? b.artifact.artifactName : ''} was uploaded again after it was selected; run the pipeline again`
  r.exitCode = null; r.output = null; r.finishedAt = nowIso()
}
function stepBuild(b: Build, p: Pipeline): boolean {
  if (b.status === 'PENDING') { b.status = 'RUNNING'; return true }
  if (b.status !== 'RUNNING') return false
  for (const s of p.stageConfigs) {
    const ss = stageState(b, s)
    if (ss.status === 'SUCCESS') continue
    let changed = false
    // 同一阶段里有任务失败之后，不再启动新的任务
    const failed = s.jobs.flat().some((x) => b.jobs[x.name].status === 'FAILURE')
    s.jobs.forEach((chain) => {
      const j = chain.find((x) => b.jobs[x.name].status !== 'SUCCESS')
      if (!j) return
      const js = b.jobs[j.name]
      if (js.status === 'FAILURE') return
      if (js.status === 'PENDING') {
        if (failed) return
        js.status = 'RUNNING'
        const r = j.pluginType === 'VOLCANO_DEPLOY' ? recordOf(b, j.name) : undefined
        if (r && snapshotDrift(b)) { finishOverwritten(b, r); js.status = 'FAILURE' }
        else if (r && j.pluginType === 'VOLCANO_DEPLOY') { fillRecord(b, j, r, { phase: 'DISPATCHING', start: nowIso() }, ++SEQ.deploy); r._ticks = 0 }
        changed = true
      } else if (js.status === 'RUNNING') {
        if (j.pluginType === 'TEXT') { js.status = 'SUCCESS'; changed = true; return }
        const r = recordOf(b, j.name) as DeployRecord
        r._ticks = (r._ticks || 0) + 1
        if (r.phase === 'DISPATCHING') { r.phase = 'INVOKED'; r.invocationId = 'ivk-' + b36From('ivk' + r.releaseId, 16); r.providerRequestId = utcStamp(nowIso()) + hexFrom('req' + r.releaseId, 18).toUpperCase(); changed = true }
        else if (r.phase === 'INVOKED' && r._ticks >= 2 && lockHolder(r.instanceId, r.appName, b)) {
          // 另一次执行正在同一台机器上部署同一个应用：Bootstrap 拿不到锁，以 201 退出，什么都没改
          r.phase = 'FINISHED'; r.result = 'FAILURE'; r.exitCode = 201; r.errorCode = 'VOLCANO_DEPLOY_LOCKED'; r.errorMessage = DEPLOY_MSG.VOLCANO_DEPLOY_LOCKED
          r.output = `firefly: another deployment of ${r.appName} is running on this host\n`; r.finishedAt = nowIso()
          js.status = 'FAILURE'; changed = true
        } else if (r.phase === 'INVOKED' && r._ticks >= 5) {
          r.phase = 'FINISHED'; r.result = 'SUCCESS'; r.exitCode = 0; r.finishedAt = nowIso()
          r.output = okOutput(b, j, r)
          js.status = 'SUCCESS'; changed = true
        } else changed = true
      }
    })
    // 阶段里有任务失败、又没有任务还在运行：阶段失败，整个执行随之失败
    const sts = s.jobs.flat().map((x) => b.jobs[x.name].status)
    if (sts.includes('FAILURE') && !sts.includes('RUNNING')) {
      b.status = 'FAILURE'
      b.finishedAt = nowIso()
      b.durationSec = (Date.parse(b.finishedAt) - Date.parse(b.createdAt)) / 1000
      return true
    }
    return changed
  }
  b.status = 'SUCCESS'
  b.finishedAt = nowIso()
  b.durationSec = (Date.parse(b.finishedAt) - Date.parse(b.createdAt)) / 1000
  return true
}
// 触发一次执行：新执行排在 BUILDS 最后，编号是现有最大编号加一，随即开始模拟。返回响应式的执行对象
export function triggerBuild(p: Pipeline, artifactName?: string | null): Build {
  const id = Math.max(...BUILDS.map((x) => x.id)) + 1
  const b = mkBuild(id, p.id, 'PENDING', 0, nowIso(), null, null)
  if (artifactName && p.triggerOrigin === 'ARTIFACT') {
    const repo = repoById(p.originInfo.repositoryId) as Repo
    b.artifact = snapshotOf(repo, artifactsOf(repo).find((a) => a.artifactName === artifactName) as Artifact)
  }
  const items: DeployRecord[] = []
  eachJob(p, (j) => { if (j.pluginType === 'VOLCANO_DEPLOY') items.push(blankRecord(j, b.jobs[j.name].jobBuildId, 0)) })
  b.deployments = items
  BUILDS.push(b)
  // 放进响应式数组之后再取出来，拿到的是代理对象：模拟执行改它，页面才会跟着更新
  const rb = BUILDS[BUILDS.length - 1]
  simulate(rb)
  return rb
}
// 重试：执行回到 RUNNING、轮次加一，没成功的任务回到 PENDING（其中的部署任务各新增一条这一轮的记录），随即开始模拟。
// 这里不发变化通知：静态页在确认重试、显示提示之后才刷新页面，通知由调用它的 confirmRetry 发出
export function retryBuild(b: Build): void {
  const p = pipelineById(b.pipelineId) as Pipeline
  b.status = 'RUNNING'
  b.executionAttempt += 1
  b.durationSec = null
  b.finishedAt = null
  eachJob(p, (j) => {
    const js = b.jobs[j.name]
    if (js.status === 'SUCCESS') return
    js.status = 'PENDING'
    js.executionAttempt = b.executionAttempt
    if (j.pluginType === 'VOLCANO_DEPLOY') b.deployments.push(blankRecord(j, js.jobBuildId, b.executionAttempt))
  })
  sortDeployments(b.deployments)
  simulate(b)
}
