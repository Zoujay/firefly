// 执行和流水线数据的小工具（纯函数，只读接口返回的数据）：执行是否还没有结论、开始计时的时刻和耗时、按顺序访问任务、
// 当前这一轮的部署记录、阶段进度、SNAPSHOT 是否被覆盖、触发方式的图标
import type { Artifact } from '../api/artifact'
import type { BuildArtifact, BuildDetail, BuildStatus, BuildSummary, BuildTriggerInfo, DeployJob, DeployRecord, JobBuild, JobConfig, PipelineDetail, StageBuild } from '../api/pipeline'
import type { IconName } from './icons'

// 还没有结论的执行：在排队（PENDING）或者正在运行（RUNNING）
export const buildLive = (b: { status: BuildStatus }): boolean => b.status === 'RUNNING' || b.status === 'PENDING'
// 还在走的耗时从什么时候算起：当前这一轮开始运行的时刻，还没开始时从触发时刻算
export const runSince = (b: Pick<BuildSummary, 'startedAt' | 'createdAt'>): string | null => b.startedAt ?? b.createdAt
// 已经结束的这一轮用了多少秒（结束 − 开始）；没有其中一个时间时是 null
export function buildDurationSec(b: Pick<BuildSummary, 'startedAt' | 'finishedAt'>): number | null {
  if (!b.startedAt || !b.finishedAt) return null
  return Math.max(0, (Date.parse(b.finishedAt) - Date.parse(b.startedAt)) / 1000)
}

// 按阶段、任务链、链里的顺序逐个访问流水线配置里的任务；k 是任务在整条流水线里的序号
export function eachConfigJob(p: Pick<PipelineDetail, 'stageConfigs'>, fn: (j: JobConfig, si: number, ci: number, ji: number, k: number) => void): void {
  let k = 0
  p.stageConfigs.forEach((s, si) => s.jobs.forEach((chain, ci) => chain.forEach((j, ji) => fn(j, si, ci, ji, k++))))
}
export function configJobsOf(p: Pick<PipelineDetail, 'stageConfigs'>): JobConfig[] {
  const out: JobConfig[] = []
  eachConfigJob(p, (j) => out.push(j))
  return out
}
export const deployConfigJobsOf = (p: Pick<PipelineDetail, 'stageConfigs'>): DeployJob[] => configJobsOf(p).filter((j): j is DeployJob => j.pluginType === 'VOLCANO_DEPLOY')

// 同样的顺序访问一次执行里的任务（和配置的顺序一致）；stage 是任务所在的阶段
export function eachBuildJob(b: Pick<BuildDetail, 'stages'>, fn: (j: JobBuild, stage: StageBuild, si: number, ci: number, ji: number, k: number) => void): void {
  let k = 0
  b.stages.forEach((s, si) => s.chains.forEach((chain, ci) => chain.forEach((j, ji) => fn(j, s, si, ci, ji, k++))))
}
export function buildJobsOf(b: Pick<BuildDetail, 'stages'>): JobBuild[] {
  const out: JobBuild[] = []
  eachBuildJob(b, (j) => out.push(j))
  return out
}
// 一个任务的全部部署记录：当前这一轮在前
export const recordsOf = (b: Pick<BuildDetail, 'deployments'>, jobBuildId: number): DeployRecord[] => b.deployments.filter((r) => r.jobBuildId === jobBuildId)
// 任务当前这一轮的部署记录（在更早一轮已经成功、这一轮跳过的任务，是成功的那一轮的）
export const currentRecord = (b: Pick<BuildDetail, 'deployments'>, job: Pick<JobBuild, 'jobBuildId' | 'executionAttempt'>): DeployRecord | undefined =>
  b.deployments.find((r) => r.jobBuildId === job.jobBuildId && r.executionAttempt === job.executionAttempt)
// 阶段进度：成功的任务数 / 任务总数
export const stageDone = (s: Pick<StageBuild, 'chains'>): number => s.chains.reduce((n, c) => n + c.filter((j) => j.status === 'SUCCESS').length, 0)
export const stageTotal = (s: Pick<StageBuild, 'chains'>): number => s.chains.reduce((n, c) => n + c.length, 0)

// 执行冻结的 SNAPSHOT 快照和制品库里现在的那一份还一样吗：sha256 或大小变了就是被覆盖过（内容完全相同的重新上传不算）
export function snapshotDrift(a: Pick<BuildArtifact, 'snapshot' | 'sha256' | 'sizeBytes'> | null | undefined, cur: Pick<Artifact, 'sha256' | 'sizeBytes'> | null | undefined): boolean {
  return !!a && a.snapshot && !!cur && (cur.sha256 !== a.sha256 || cur.sizeBytes !== a.sizeBytes)
}

// 触发方式的图标：制品库来源是盒子，GitHub 是分支，旧版来源是云
export function triggerIcon(b: BuildTriggerInfo): IconName {
  if (b.artifact || b.triggerOrigin === 'ARTIFACT') return 'box'
  if (b.github || b.triggerOrigin === 'GITHUB') return 'branch'
  return 'cloud'
}
// 按上传时间倒序（新的在前）
export const byUploadedDesc = (a: { uploadedAt: string }, b: { uploadedAt: string }): number => Date.parse(b.uploadedAt) - Date.parse(a.uploadedAt)
