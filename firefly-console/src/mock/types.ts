// 模拟数据的类型：字段和静态页里的对象一致，静态页的注释写明了它们和哪个后端接口对应

export type RepoType = 'JAVA' | 'GOLANG' | 'PYTHON'
// 制品库：字段与 GET /api/artifacts/repositories 一致；seq 只是本页路由里用的短编号
export interface Repo {
  seq: number
  id: string
  name: string
  type: RepoType
  description: string
  storageType: string
  bucket: string
  status: string
  createdAt: string
}
// 制品：字段与 GET .../artifacts 的 8 个字段一致
export interface Artifact {
  artifactName: string
  uploadName: string
  version: string
  snapshot: boolean
  sizeBytes: number
  sha256: string
  uploadedAt: string
  uploadedBy: string
}

export type PluginType = 'TEXT' | 'VOLCANO_DEPLOY'
interface TextPluginRaw {
  text: string
  jobConfigID: number
  id: number
}
export interface DeployPluginRaw {
  instanceId: string
  appName: string
  deployScript: string
  runAs: string
  timeoutSeconds: number
  jobConfigID: number
  id: number
}
interface JobBase {
  id: number
  stageID: number
  uuid: string
  name: string
  pluginID: number
}
export interface TextJob extends JobBase {
  pluginType: 'TEXT'
  pluginRaw: TextPluginRaw
}
export interface DeployJob extends JobBase {
  pluginType: 'VOLCANO_DEPLOY'
  pluginRaw: DeployPluginRaw
}
// 任务：pluginType 决定 pluginRaw 的形状，用 j.pluginType === 'VOLCANO_DEPLOY' 判断后再读部署字段
export type JobConfig = TextJob | DeployJob
export interface StageConfig {
  id: number
  pipelineID: number
  uuid: string
  name: string
  stageOrder: number
  // 任务链的列表：同一阶段里的任务链并行，链里的任务按顺序执行
  jobs: JobConfig[][]
}

export type TriggerOrigin = 'ARTIFACT' | 'GITHUB' | 'VOLCANO'
export type TriggerMode = 'MANUAL' | 'AUTOMATIC'
export type TriggerMatch = 'ACCURATE' | 'PREFIX'
interface ArtifactOriginInfo {
  repositoryId: string
  uploadName: string
}
interface GithubOriginInfo {
  subscriptionId: string
  events: string[]
  pullRequestActions?: string[]
  ignoreDeletePush: boolean
}
interface PipelineBase {
  id: number
  uuid: string
  name: string
  triggerMode: TriggerMode
  triggerMatch: TriggerMatch
  branchPattern: string
  stageConfigs: StageConfig[]
}
export interface ArtifactPipeline extends PipelineBase {
  triggerOrigin: 'ARTIFACT'
  originInfo: ArtifactOriginInfo
}
interface GithubPipeline extends PipelineBase {
  triggerOrigin: 'GITHUB'
  originInfo: GithubOriginInfo
}
interface VolcanoPipeline extends PipelineBase {
  triggerOrigin: 'VOLCANO'
  originInfo: null
}
// 流水线：补全成 GET /pipeline 的响应形状（originInfo 是控制台自己记下的，接口不返回）。
// triggerOrigin 决定 originInfo 的形状，用 p.triggerOrigin === 'ARTIFACT' 判断后再读 originInfo.repositoryId
export type Pipeline = ArtifactPipeline | GithubPipeline | VolcanoPipeline

// mkPipeline 的输入：和 Pipeline 一样，只是 uuid 可以省略，阶段写成 stages（任务链里是 T()、D() 造出来的任务）
export type JobDef =
  | { name: string; uuid?: string; pluginType: 'TEXT'; pluginRaw: { text: string } }
  | { name: string; uuid?: string; pluginType: 'VOLCANO_DEPLOY'; pluginRaw: { instanceId: string; appName: string; deployScript: string; runAs: string; timeoutSeconds: number } }
export interface StageDef {
  name: string
  uuid?: string
  chains: JobDef[][]
}
type DistributiveOmit<T, K extends PropertyKey> = T extends unknown ? Omit<T, K> : never
export type PipelineDef = DistributiveOmit<Pipeline, 'uuid' | 'stageConfigs'> & { uuid?: string; stages: StageDef[] }

export type BuildStatus = 'SUCCESS' | 'FAILURE' | 'RUNNING' | 'PENDING'
// 一次执行里一个任务的状态和轮次
export interface BuildJob {
  status: BuildStatus
  executionAttempt: number
  jobBuildId: number
}
// 触发时冻结的制品快照
export interface ArtifactSnapshot {
  repositoryName: string
  artifactName: string
  version: string
  snapshot: boolean
  sizeBytes: number
  sha256: string
}
// GitHub 触发的输入：push 或 pull_request
export interface GithubTriggerInput {
  event: string
  branch: string
  sha: string
  head?: string
  pr?: number
  action?: string
}
type BuildTrigger = { kind: 'MANUAL' } | ({ kind: 'GITHUB' } & GithubTriggerInput)
export type DeployPhase = 'PENDING' | 'DISPATCHING' | 'INVOKED' | 'FINISHED'
type DeployResult = '' | 'SUCCESS' | 'FAILURE'
// 部署记录：字段和顺序与 GET /pipeline-builds/{id}/deployments 的 deployments[] 一致；_ticks、_over 是模拟用的内部字段，jsonHtml 不显示
export interface DeployRecord {
  jobBuildId: number
  jobName: string
  executionAttempt: number
  instanceId: string
  appName: string
  phase: DeployPhase
  result: DeployResult
  errorCode: string
  errorMessage: string
  exitCode: number | null
  providerErrorCode: string
  providerErrorMessage: string
  providerRequestId: string
  invocationName: string | null
  invocationId: string
  releaseId: string
  output: string | null
  dispatchStartedAt: string | null
  finishedAt: string | null
  // 模拟执行里这条记录已经走了几步
  _ticks?: number
  // 已经超过 timeoutSeconds 还没有结论（每秒的检查标出来，同时通知外壳刷新看着这次执行的页面，见 rec.ts）
  _over?: boolean
}
export interface Build {
  id: number
  pipelineId: number
  status: BuildStatus
  executionAttempt: number
  createdAt: string
  durationSec: number | null
  finishedAt: string | null
  trigger: BuildTrigger
  artifact: ArtifactSnapshot | null
  jobs: Record<string, BuildJob>
  deployments: DeployRecord[]
}
// 一次执行是怎么触发的：哪条流水线、触发输入、冻结的制品快照（TriggerMain、TriggerSub 只读这几项，在执行的一生里都不变）
export type BuildTriggerInfo = Pick<Build, 'pipelineId' | 'trigger' | 'artifact'>

// 执行的原始行：[id, pipelineId, status, executionAttempt, 创建时间, 耗时秒, 触发输入]
export type BuildRow = [number, number, BuildStatus, number, string, number | null, string | GithubTriggerInput | null]
// 需要特别说明的执行：任务状态 [status, executionAttempt] 和部署记录的写法（新的尝试在前）
export interface DeploySpec {
  att?: number
  phase?: DeployPhase
  result?: 'SUCCESS' | 'FAILURE'
  exit?: number | null
  code?: string
  msg?: string
  pcode?: string
  pmsg?: string
  start?: string
  end?: string
  out?: string
  nodispatch?: boolean
}
export interface SpecialBuild {
  frozen?: { sizeBytes: number; sha256: string }
  jobs?: Record<string, [BuildStatus, number]>
  deploy?: Record<string, DeploySpec[]>
}
