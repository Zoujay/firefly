// 流水线服务（firefly-app）的类型和接口：控制台调用的每一个接口都在这里。类型的字段与接口的 JSON 一致；
// 编号都是 JSON 数字，控制台只用符合 ID_RE 的文字拼出编号（见 http.ts）
import type { Artifact, RepoType } from './artifact'
import { request, type ReqOpts } from './http'
import { listAll, type Page } from './paging'

export type BuildStatus = 'PENDING' | 'RUNNING' | 'SUCCESS' | 'FAILURE'
export type TriggerOrigin = 'ARTIFACT' | 'GITHUB' | 'VOLCANO'
export type TriggerMode = 'AUTOMATIC' | 'MANUAL'
export type TriggerMatch = 'ACCURATE' | 'PREFIX'
export type PluginType = 'TEXT' | 'VOLCANO_DEPLOY'
export type DeployPhase = 'PENDING' | 'DISPATCHING' | 'INVOKED' | 'FINISHED'

// 制品库来源的订阅：uploadName 为 '' 表示库里的任何制品都能选
export interface ArtifactOriginInfo {
  repositoryId: string
  uploadName: string
}
interface PipelineBase {
  id: number
  uuid: string
  name: string
  triggerMode: TriggerMode
  triggerMatch: TriggerMatch
  branchPattern: string
  stageCount: number
  jobCount: number
  deployJobCount: number
}
// 流水线：triggerOrigin 决定 originInfo 的形状（GitHub 和旧版来源是 null），先判断 p.triggerOrigin === 'ARTIFACT' 再读 originInfo
export type PipelineCore = PipelineBase & ({ triggerOrigin: 'ARTIFACT'; originInfo: ArtifactOriginInfo } | { triggerOrigin: 'GITHUB' | 'VOLCANO'; originInfo: null })
// GET /api/pipelines 的一项：带着最近一次执行（id 最大的那一次），还没有执行过时是 null
export type PipelineSummary = PipelineCore & { latestBuild: BuildSummary | null }
// GET /api/pipelines/{pipelineId}：带着完整的结构和插件配置（流水线不能修改，控制台在本次打开期间缓存它）
export type PipelineDetail = PipelineCore & { stageConfigs: StageConfig[] }
export type ArtifactPipelineSummary = Extract<PipelineSummary, { triggerOrigin: 'ARTIFACT' }>

// 阶段和任务的配置：与 GET /pipeline 的 stageConfigs 相同（大写 ID 的字段名照抄接口）
export interface TextPluginRaw {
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
  // 任务链的列表：同一阶段里的任务链并行，链里的任务按顺序执行；顺序就是创建请求里的顺序
  jobs: JobConfig[][]
}

// 触发时冻结的制品快照（artifact_trigger）
export interface BuildArtifact {
  repositoryId: string
  repositoryName: string
  artifactName: string
  uploadName: string
  version: string
  snapshot: boolean
  sizeBytes: number
  sha256: string
}
// GitHub Webhook 触发的事件；没有 PR 编号（服务端没有保存）
export interface BuildGithub {
  eventType: string
  action: string | null
  sourceBranch: string | null
  targetBranch: string | null
  headSha: string | null
}
// 一次执行的摘要。createdAt 是触发时间；startedAt、finishedAt 是当前这一轮开始运行和结束的时间（重试时重新记），
// 还没有时是 null（v6 之前的旧执行可能都是 null）
export interface BuildSummary {
  id: number
  pipelineId: number
  pipelineName: string
  triggerOrigin: TriggerOrigin
  status: BuildStatus
  executionAttempt: number
  triggerKind: 'MANUAL' | 'WEBHOOK'
  createdAt: string | null
  startedAt: string | null
  finishedAt: string | null
  artifact: BuildArtifact | null
  github: BuildGithub | null
}
// 一次执行是怎么触发的（TriggerMain、TriggerSub、triggerIcon 只读这几项，在执行的一生里都不变）
export type BuildTriggerInfo = Pick<BuildSummary, 'triggerOrigin' | 'triggerKind' | 'artifact' | 'github'>
// 执行里的一个任务：jobId 是任务配置的 id（= stageConfigs[].jobs[][].id）
export interface JobBuild {
  jobId: number
  jobBuildId: number
  name: string
  pluginType: PluginType
  status: BuildStatus
  executionAttempt: number
  startedAt: string | null
  finishedAt: string | null
}
// 执行里的一个阶段：status 是服务端记下的阶段状态；chains 的结构和顺序与配置相同
export interface StageBuild {
  stageId: number
  stageBuildId: number
  name: string
  stageOrder: number
  status: BuildStatus
  executionAttempt: number
  startedAt: string | null
  finishedAt: string | null
  chains: JobBuild[][]
}
// 部署记录：与 GET /pipeline-builds/{id}/deployments 的 deployments[] 一致，最后加了这个部署任务配置的超时 timeoutSeconds。
// 按 jobBuildId 升序，同一个任务里当前这一轮在前
export interface DeployRecord {
  jobBuildId: number
  jobName: string
  executionAttempt: number
  instanceId: string
  appName: string
  phase: DeployPhase
  result: '' | 'SUCCESS' | 'FAILURE'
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
  timeoutSeconds: number
}
// GET /pipeline-builds/{id}：摘要的全部字段，加上每个阶段和任务、每一轮的部署记录（没有部署任务时是空数组）
export interface BuildDetail extends BuildSummary {
  stages: StageBuild[]
  deployments: DeployRecord[]
}
// GET /pipeline-builds：statusCounts 按除 status 以外的条件分别计数，四个状态都有
export interface BuildPage extends Page<BuildSummary> {
  statusCounts: Record<BuildStatus, number>
}
// GET /pipeline-builds/stats：每天按执行现在的状态计数，最早的一天在前，最后一天是今天
export interface BuildStats {
  utcOffsetMinutes: number
  days: Array<{ date: string; pending: number; running: number; success: number; failure: number }>
}
// GET /api/pipelines/{pipelineId}/deploy-locks 的一项：这条流水线的部署任务 jobId，被另一次正在运行的执行
// （pipelineBuildId，流水线 pipelineId）在同一台机器、同一个应用上的部署（holderJobBuildId）占着
export interface DeployLock {
  jobId: number
  jobName: string
  instanceId: string
  appName: string
  pipelineBuildId: number
  pipelineId: number
  holderJobBuildId: number
  holderJobName: string
  phase: 'DISPATCHING' | 'INVOKED'
  dispatchStartedAt: string | null
}
// GET /pipeline-builds/{id}/deployments 的完整响应（执行状态页“查看完整的 deployments 响应”用）
export interface DeploymentsResponse {
  pipelineBuildId: number
  pipelineBuildStatus: BuildStatus
  executionAttempt: number
  artifact: Omit<BuildArtifact, 'repositoryId' | 'uploadName'> | null
  deployments: DeployRecord[]
}
// GET /api/pipelines/{pipelineId}/selectable-artifacts：这条流水线现在能选的制品（最近的 selectableLimit 个以内）
export interface SelectableArtifactsPage {
  repository: { id: string; name: string; type: RepoType }
  uploadName: string
  selectableLimit: number
  items: Artifact[]
  page: number
  size: number
  total: number
}
// 创建流水线的请求体：由 pages/pipeline-new/pnx.ts 的 requestBody() 生成（注意请求里是 triggerModel，响应里是 triggerMode）
export interface CreatePipelineRequest {
  uuid: string
  name: string
  triggerModel: TriggerMode
  triggerMatch: TriggerMatch
  triggerOrigin: TriggerOrigin
  branchPattern?: string
  originInfo?: Record<string, unknown>
  stageConfigs?: Array<{ uuid: string; name: string; jobConfigs: Array<Array<{ uuid: string; name: string; pluginType: PluginType; pluginRaw: Record<string, string | number> }>> }>
}
// 手动触发的请求体：uuid、triggerModel、triggerMatch 服务端要求有，但不使用；制品库来源要带 triggerInput.artifactName
export interface TriggerRequest {
  pipelineId: number
  uuid: string
  triggerModel: TriggerMode
  triggerMatch: TriggerMatch
  triggerOrigin: TriggerOrigin
  triggerInput?: { artifactName: string }
}
// GET /pipeline-builds 的筛选条件：repositoryId 和 artifactName 要一起给（“用过这个制品的执行”，只看最新的 1000 次）
export interface BuildQuery {
  pipelineId?: number
  status?: BuildStatus[]
  repositoryId?: string
  artifactName?: string
  page?: number
  size?: number
}

const enc = (id: number | string): string => encodeURIComponent(String(id))

// 流水线列表：新的在前
export const listPipelines = (page: number, size: number, o?: ReqOpts): Promise<Page<PipelineSummary>> =>
  request<Page<PipelineSummary>>('pipeline', 'GET', '/api/pipelines', { ...o, query: { page, size } })
export const listAllPipelines = (o?: ReqOpts): Promise<PipelineSummary[]> => listAll(listPipelines, { ...o, key: (p) => String(p.id) })

// 流水线创建后不能修改，详情在本次打开期间按编号缓存；失败的不缓存
const detailCache = new Map<number, PipelineDetail>()
export async function getPipeline(id: number, o?: ReqOpts): Promise<PipelineDetail> {
  const hit = detailCache.get(id)
  if (hit) return hit
  const d = await request<PipelineDetail>('pipeline', 'GET', `/api/pipelines/${enc(id)}`, o)
  detailCache.set(id, d)
  return d
}
export const getDeployLocks = (id: number, o?: ReqOpts): Promise<DeployLock[]> =>
  request<DeployLock[]>('pipeline', 'GET', `/api/pipelines/${enc(id)}/deploy-locks`, o)
// 执行列表：新的在前（id 倒序）
export const listBuilds = (q: BuildQuery, o?: ReqOpts): Promise<BuildPage> =>
  request<BuildPage>('pipeline', 'GET', '/pipeline-builds', {
    ...o,
    query: { pipelineId: q.pipelineId, status: q.status, repositoryId: q.repositoryId, artifactName: q.artifactName, page: q.page, size: q.size },
  })
export const getBuild = (id: number, o?: ReqOpts): Promise<BuildDetail> => request<BuildDetail>('pipeline', 'GET', `/pipeline-builds/${enc(id)}`, o)
// 最近 days 天的计数；utcOffsetMinutes 决定按哪个时区分天（控制台按 UTC+8，480）
export const getBuildStats = (days: number, utcOffsetMinutes: number, o?: ReqOpts): Promise<BuildStats> =>
  request<BuildStats>('pipeline', 'GET', '/pipeline-builds/stats', { ...o, query: { days, utcOffsetMinutes } })
// 没有部署记录的执行是 404 VOLCANO_DEPLOYMENT_NOT_FOUND
export const getDeployments = (id: number, o?: ReqOpts): Promise<DeploymentsResponse> =>
  request<DeploymentsResponse>('pipeline', 'GET', `/pipeline-builds/${enc(id)}/deployments`, o)
// GET /pipeline?uuid=：查不到时服务端回 200 加空响应体，这里得到 null
export const getPipelineByUuid = (uuid: string, o?: ReqOpts): Promise<({ id: number } & Record<string, unknown>) | null> =>
  request<({ id: number } & Record<string, unknown>) | null>('pipeline', 'GET', '/pipeline', { ...o, query: { uuid }, accept: 'jsonOrNull' })
// 创建流水线：响应体是 uuid 原文（不是 JSON），数字 id 要用 getPipelineByUuid 读回来
export const createPipeline = (body: CreatePipelineRequest): Promise<string> => request<string>('pipeline', 'POST', '/create/pipeline', { body, accept: 'text' })
export const listSelectableArtifacts = (pipelineId: number, page: number, size: number, o?: ReqOpts): Promise<SelectableArtifactsPage> =>
  request<SelectableArtifactsPage>('pipeline', 'GET', `/api/pipelines/${enc(pipelineId)}/selectable-artifacts`, { ...o, query: { page, size } })
// 手动触发：响应体是新执行的编号（一个 JSON 数字）
export const triggerPipeline = (body: TriggerRequest): Promise<number> => request<number>('pipeline', 'POST', '/manual_trigger/pipeline', { body })
// 重试失败的执行：响应里是大写 ID 的 pipelineBuildID（服务端就是这样写的）和新的轮次；不是 FAILURE 时是 409（没有 code）
export const retryBuild = (id: number): Promise<{ pipelineBuildID: number; executionAttempt: number }> =>
  request<{ pipelineBuildID: number; executionAttempt: number }>('pipeline', 'POST', `/pipeline-builds/${enc(id)}/retry`)
