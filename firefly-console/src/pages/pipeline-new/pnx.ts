// 新建流水线的数据和规则（静态页“页面：新建流水线”和“精修：外壳、概览、流水线”里 PNX 那一部分）：
// 草稿、模板、部署脚本、校验、请求体和规则清单，以及页面从制品库服务读到的数据。只给 PipelineNewPage 和它的子组件用
import { reactive } from 'vue'
import type { Artifact, Repo, RepoType } from '../../api/artifact'
import type { ApiError } from '../../api/http'
import type { CreatePipelineRequest, PluginType, TriggerMatch, TriggerMode, TriggerOrigin } from '../../api/pipeline'
import { byUploadedDesc } from '../../lib/builds'
import { ORIGIN_ZH } from '../../lib/constants'
import type { IconName } from '../../lib/icons'
import { bytesOf } from '../../lib/format'
import { uuid64 } from '../../lib/ids'
import { clen, RE, segOk } from '../../lib/validate'

// 页面从制品库服务（另一个服务）读到的数据，都是次要的：创建流水线本身不需要先读任何东西。
// - PNX_REPOS.list：制品库列表（新的在前，就是服务端的顺序），每次打开页面读一次。没读到（服务没有响应、出错，或者打开页面后
//   4 秒内没有读完）时是 null：只有“制品库”触发源这一块降级，下拉框是空的，校验一直提示“请选择一个制品库。”，GitHub 来源照常能建
// - repoArtifacts：每个库里最近上传的 100 个制品（新的在前），按库的 id 缓存，离开页面也留着。打开页面时读当时显示的那个库
//   （和列表一共最多等 4 秒，没等到时读到之后再记下），换库、或者重画之后显示的库还没有读过时读那个库；读失败时不动这个库原来的
//   那一项（没有就当作还没读到）
export const PNX_REPOS: { list: Repo[] | null } = { list: null }
export const repoArtifacts = new Map<string, Artifact[]>()
const repoById = (id: string): Repo | undefined => (PNX_REPOS.list || []).find((r) => r.id === id)
// 上传名按钮要显示的上传名（去重，按最近上传的顺序）。null 表示现在说不出来，什么也不显示：没有选库、库不在制品库列表里
// （列表没读到，或者草稿里原来选的库已经不在了，这时下拉框显示“请选择一个制品库”）、这个库的制品还没读到（或者没读到）
export function uploadNamesOf(id: string): string[] | null {
  if (!repoById(id)) return null
  const arts = repoArtifacts.get(id)
  return arts ? [...new Set(arts.map((a) => a.uploadName))] : null
}

export const ENV_VARS = ['FIREFLY_APP_NAME', 'FIREFLY_APP_DIR', 'FIREFLY_RELEASE_DIR', 'FIREFLY_ARTIFACT_FILE', 'FIREFLY_ARTIFACT_NAME', 'FIREFLY_ARTIFACT_VERSION', 'FIREFLY_ARTIFACT_SHA256', 'FIREFLY_PIPELINE_BUILD_ID']
export const PR_ACTIONS = ['opened', 'reopened', 'synchronize', 'ready_for_review']
export const DEFAULT_SCRIPT = 'set -euo pipefail\necho "restarting order-service with $FIREFLY_ARTIFACT_NAME"\nln -sfn "$FIREFLY_ARTIFACT_FILE" "$FIREFLY_APP_DIR/order-service.jar"\nsystemctl restart order-service\nsleep 5\nsystemctl is-active --quiet order-service\n'

// 表单里的部署配置：输入框里的原文（timeoutSeconds 也是字符串，提交时再换成数字）
interface PnxDeploy {
  instanceId: string
  appName: string
  deployScript: string
  runAs: string
  timeoutSeconds: string
}
// key 只在页面里区分任务和阶段（v-for 的 key），不会发给后端
export interface PnxJob {
  key: number
  uuid: string
  name: string
  pluginType: PluginType
  text: string
  deploy: PnxDeploy
}
export interface PnxStage {
  key: number
  uuid: string
  name: string
  chains: PnxJob[][]
}
export interface PnxForm {
  uuid: string
  name: string
  triggerOrigin: TriggerOrigin
  triggerModel: TriggerMode
  triggerMatch: TriggerMatch
  branchPattern: string
  artifact: { repositoryId: string; uploadName: string }
  github: { subscriptionId: string; events: string[]; pullRequestActions: string[]; ignoreDeletePush: boolean }
  stages: PnxStage[]
}
export type TplId = 'artifact' | 'github' | 'blank'
// 草稿：表单、碰过的字段、是否已经点过提交、当前套用的模板、有没有改动、第几次打开、请求预览的设置
export interface PnxDraft {
  F: PnxForm
  touched: Set<string>
  showAll: boolean
  tpl: TplId | null
  dirty: boolean
  visits: number
  pvFull: boolean
  pvOpen: boolean
}

// 草稿只存在内存里：离开页面再回来还在，刷新页面就没有了；创建成功后作废。
// sending 是正在提交的草稿和这次提交的结果（成功时是 null，失败时是错误）：点了“创建流水线”、服务端还没有回应时离开页面再回来，
// 页面照样显示“正在检查并创建…”并等这次提交回应，不会用同一个 uuid 再提交一次
export const PNX: { draft: PnxDraft | null; seq: number; sending: { draft: PnxDraft; done: Promise<ApiError | null> } | null } = { draft: null, seq: 0, sending: null }
export const pnxJob = (name = '', type: PluginType = 'TEXT', text = '', deploy: Partial<PnxDeploy> = {}): PnxJob => ({ key: ++PNX.seq, uuid: uuid64(), name, pluginType: type, text, deploy: Object.assign({ instanceId: '', appName: '', deployScript: '', runAs: 'root', timeoutSeconds: '300' }, deploy) })
export const pnxStage = (name = '', chains?: PnxJob[][]): PnxStage => ({ key: ++PNX.seq, uuid: uuid64(), name, chains: chains || [[pnxJob()]] })
// 默认的制品库：列表里的第一个（最新建的）；一个库也没有、或者列表没读到时没有
const pnxDefaultRepo = (): Repo | null => (PNX_REPOS.list && PNX_REPOS.list[0]) || null
// 模板里的应用名：优先用上传名，否则用库名去掉 -artifacts，再整理成 appName 允许的字符
function pnxAppName(repo: Repo | null, uploadName: string): string {
  const raw = uploadName || (repo ? repo.name.replace(/-artifacts$/, '') : 'app')
  return raw.toLowerCase().replace(/[^a-z0-9_-]+/g, '-').replace(/^[^a-z0-9]+/, '').replace(/-+$/, '').slice(0, 40) || 'app'
}
// 按制品库类型给一份能直接用的部署脚本（单文件放置、Go 二进制、Python 包解开后的目录）
function pnxScript(type: RepoType, app: string, ext: string): string {
  if (type === 'GOLANG') return `set -euo pipefail\necho "installing ${app} $FIREFLY_ARTIFACT_VERSION"\ninstall -m 0755 "$FIREFLY_ARTIFACT_FILE" "$FIREFLY_APP_DIR/${app}"\nsystemctl restart ${app}\nsystemctl is-active --quiet ${app}\n`
  if (type === 'PYTHON') return `set -euo pipefail\necho "preparing ${app} $FIREFLY_ARTIFACT_VERSION in $FIREFLY_RELEASE_DIR"\npython3 -m venv .venv\n.venv/bin/pip install --quiet -r requirements.txt\nsystemctl restart ${app}\n`
  return `set -euo pipefail\necho "restarting ${app} with $FIREFLY_ARTIFACT_NAME"\nln -sfn "$FIREFLY_ARTIFACT_FILE" "$FIREFLY_APP_DIR/${app}.${ext || 'jar'}"\nsystemctl restart ${app}\nsleep 5\nsystemctl is-active --quiet ${app}\n`
}
interface PnxTpl {
  title: string
  badge?: string
  icon: IconName
  desc: string
  apply: (F: PnxForm) => void
}
// 模板：套用后名称、触发源、阶段、任务链、任务和插件配置都满足后端规则
export const PNX_TPL: Record<TplId, PnxTpl> = {
  artifact: { title: '制品发布到 ECS', badge: '推荐', icon: 'server', desc: '每次运行前挑一个制品：先打一条发布检查，再用云助手部署到一台 ECS，最后做一次验证。',
    apply(F) {
      const repo = repoById(F.artifact.repositoryId) || pnxDefaultRepo()
      // 库里最近上传的制品决定上传名和 .war / .jar；这个库的制品还没读到时按没有制品处理（上传名留空，.jar）
      const newest = repo ? (repoArtifacts.get(repo.id) || []).slice().sort(byUploadedDesc)[0] : null
      const up = newest ? newest.uploadName : ''
      const app = pnxAppName(repo, up)
      const ext = newest && newest.artifactName.endsWith('.war') ? 'war' : 'jar'
      Object.assign(F, { name: `${app}-ecs-release`, triggerOrigin: 'ARTIFACT', triggerModel: 'MANUAL', triggerMatch: 'ACCURATE', branchPattern: '' } satisfies Partial<PnxForm>)
      F.artifact = { repositoryId: repo ? repo.id : '', uploadName: up }
      // 实例 ID 留空：没有列出 ECS 实例的接口，要手动填一台真实的实例
      F.stages = [
        pnxStage('prepare-release', [[pnxJob('release-notice', 'TEXT', `${app} release check`)]]),
        pnxStage('deploy-to-ecs', [[
          pnxJob(`deploy-${app}-node`, 'VOLCANO_DEPLOY', '', { instanceId: '', appName: app, deployScript: pnxScript(repo ? repo.type : 'JAVA', app, ext) }),
          pnxJob(`verify-${app}-node`, 'TEXT', `verify ${app} on the node`)]]),
      ]
    } },
  github: { title: 'GitHub 分支 CI', icon: 'branch', desc: 'release/ 开头的分支有推送或 PR 时自动运行：两条检查任务链并行，再汇总一次。',
    apply(F) {
      Object.assign(F, { name: 'release-branch-ci-check', triggerOrigin: 'GITHUB', triggerModel: 'AUTOMATIC', triggerMatch: 'PREFIX', branchPattern: 'release/' } satisfies Partial<PnxForm>)
      // subscriptionId 留空：没有列出 GitHub 订阅的接口，要手动填写创建仓库订阅时返回的 ID
      F.github = { subscriptionId: '', events: ['push', 'pull_request'], pullRequestActions: PR_ACTIONS.slice(), ignoreDeletePush: true }
      F.stages = [
        pnxStage('lint-and-unit-test', [[pnxJob('checkstyle-report-job', 'TEXT', 'checkstyle passed')], [pnxJob('unit-test-report-job', 'TEXT', 'unit tests passed')]]),
        pnxStage('package-summary', [[pnxJob('package-summary-note', 'TEXT', 'package summary ready')]]),
      ]
    } },
  blank: { title: '空白流水线', icon: 'file', desc: '一个阶段、一个 TEXT 任务，名称都是占位的，按自己的需要往上搭。',
    apply(F) {
      const repo = repoById(F.artifact.repositoryId) || pnxDefaultRepo()
      Object.assign(F, { name: 'untitled-pipeline', triggerOrigin: 'ARTIFACT', triggerModel: 'MANUAL', triggerMatch: 'ACCURATE', branchPattern: '' } satisfies Partial<PnxForm>)
      F.artifact = { repositoryId: repo ? repo.id : '', uploadName: '' }
      F.stages = [pnxStage('untitled-stage', [[pnxJob('untitled-text-job', 'TEXT', 'hello from firefly')]])]
    } },
}
export const TPL_IDS = Object.keys(PNX_TPL) as TplId[]
export function pnxBlankForm(): PnxForm {
  const repo = pnxDefaultRepo()
  return { uuid: uuid64(), name: '', triggerOrigin: 'ARTIFACT', triggerModel: 'MANUAL', triggerMatch: 'ACCURATE', branchPattern: '',
    artifact: { repositoryId: repo ? repo.id : '', uploadName: '' },
    github: { subscriptionId: '', events: ['push', 'pull_request'], pullRequestActions: PR_ACTIONS.slice(), ignoreDeletePush: true },
    stages: [pnxStage()] }
}
// 新草稿：先套用“制品发布到 ECS”。整个草稿是响应式的，页面直接读写它
export function pnxNewDraft(): PnxDraft {
  const D: PnxDraft = { F: pnxBlankForm(), touched: new Set(), showAll: false, tpl: 'artifact', dirty: false, visits: 0, pvFull: false, pvOpen: true }
  PNX_TPL.artifact.apply(D.F)
  return reactive(D) as PnxDraft
}
// 打开页面时草稿里的制品库不在这次读到的列表 list 里（上次打开页面时还没有库、列表没读到，或者选的库后来被删除了）：
// 下拉框里没有它，显示的和要发送的会对不上。返回要换成的 repositoryId，不用换（在列表里，或者列表没读到）时是 null。
// 改动过的草稿里确实选过一个库时清空，让人重新选，不替人换成别的库（流水线创建后不能修改）；其余的换成默认的库（列表里的第一个）
export function pnxRepoFix(D: PnxDraft, list: Repo[] | null): string | null {
  const id = D.F.artifact.repositoryId
  if (!list || list.some((r) => r.id === id)) return null
  const to = D.dirty && id ? '' : list.length ? list[0].id : ''
  return to === id ? null : to
}
// 按 pnxRepoFix 的结果改草稿（PNX_REPOS.list 已经是这次读到的列表）：没有改动过的“制品发布到 ECS”草稿按新的库把模板再套用一次，
// 名称、上传名和部署脚本都跟着这个库
export function pnxApplyRepoFix(D: PnxDraft, to: string): void {
  D.F.artifact.repositoryId = to
  if (!D.dirty && D.tpl === 'artifact') PNX_TPL.artifact.apply(D.F)
}
// 模板卡片上的一句结构说明（按模板实际生成的内容数）
export function pnxTplMeta(id: TplId): string {
  const tmp = pnxBlankForm()
  PNX_TPL[id].apply(tmp)
  const jobs = tmp.stages.flatMap((s) => s.chains.flat()), dep = jobs.filter((j) => j.pluginType === 'VOLCANO_DEPLOY').length
  const par = Math.max(...tmp.stages.map((s) => s.chains.length))
  return `${ORIGIN_ZH[tmp.triggerOrigin]} · ${tmp.stages.length} 个阶段 · ${jobs.length} 个任务${dep ? ` · ${dep} 个部署` : ''}${par > 1 ? ` · ${par} 条链并行` : ''}`
}

// 字段路径：name、branchPattern、artifact.uploadName、github.subscriptionId、s.<阶段>.name、j.<阶段>.<链>.<任务>.<字段>
export const jobAt = (F: PnxForm, path: string): PnxJob => { const p = path.split('.'); return F.stages[+p[1]].chains[+p[2]][+p[3]] }
type TopKey = 'name' | 'branchPattern'
type SubKey = 'artifact' | 'github'
// 读写字段的值（读是给计数用的）
export function getField(F: PnxForm, path: string): string {
  const p = path.split('.')
  if (p[0] === 'j') { const j = jobAt(F, path), f = p[4]; return f === 'name' || f === 'text' ? j[f] : j.deploy[f as keyof PnxDeploy] }
  if (p[0] === 's') return F.stages[+p[1]].name
  if (p.length === 2) return (F[p[0] as SubKey] as Record<string, unknown>)[p[1]] as string
  return F[path as TopKey]
}
export function setField(F: PnxForm, path: string, v: string): void {
  const p = path.split('.')
  if (p[0] === 'j') { const j = jobAt(F, path), f = p[4]; if (f === 'name' || f === 'text') j[f] = v; else j.deploy[f as keyof PnxDeploy] = v }
  else if (p[0] === 's') F.stages[+p[1]].name = v
  else if (p.length === 2) (F[p[0] as SubKey] as Record<string, unknown>)[p[1]] = v
  else F[path as TopKey] = v
}

// 会不会监听 pull_request：选了它，或者一个事件都没选（后端按两种都监听）
export const prOn = (g: PnxForm['github']): boolean => !g.events.length || g.events.includes('pull_request')

// 名称和文本的长度，按后端的数法：流水线名称、阶段名称和 branchPattern 由 @Size 检查，数的是 UTF-16 单元（String.length()，
// emoji 这类字符算 2 个）；任务名称和 TEXT 的 text 后端不校验，存进 VARCHAR(64) 时数的是字符（码点）。k 是字段路径
export const lenOf = (k: string, v: string): number => (k === 'name' || k === 'branchPattern' || /^s\.\d+\.name$/.test(k) ? v.length : clen(v))

export type Errors = Record<string, string>
// 和后端一样的校验：键是字段路径，值是提示
export function validate(F: PnxForm): Errors {
  const E: Errors = {}
  const nameRule = (k: string, v: string, what: string) => { const n = lenOf(k, v); if (n < 10 || n > 64) E[k] = `${what}需要 10–64 个字符，现在是 ${n} 个。` }
  nameRule('name', F.name, '流水线名称')
  if (F.triggerOrigin === 'ARTIFACT') {
    // 制品库列表没读到、或者选的库不在列表里时也算没有选：下拉框里看不到选的是哪个库
    if (!repoById(F.artifact.repositoryId)) E['artifact.repositoryId'] = '请选择一个制品库。'
    const u = F.artifact.uploadName
    if (u && !segOk(u, 128)) E['artifact.uploadName'] = '只能用 1–128 个字母、数字、点、下划线和短横线，以字母或数字开头，不能有连续两个点（..），否则返回 ARTIFACT_NAME_INVALID。'
  }
  if (F.triggerOrigin === 'GITHUB') {
    if (!F.github.subscriptionId.trim()) E['github.subscriptionId'] = '请填写仓库订阅的 subscriptionId。'
    // 事件和 PR 动作后端都不校验：events 为空按两种都监听；pullRequestActions 为空会原样保存，PR 永远不会触发（只在页面上提醒）
    const bn = lenOf('branchPattern', F.branchPattern)
    if (F.triggerModel === 'AUTOMATIC' && !F.branchPattern.trim()) E.branchPattern = '自动触发必须填写分支规则；缺少时后端会返回 500。'
    else if (bn > 512) E.branchPattern = `最多 512 个字符，现在是 ${bn} 个。`
  }
  F.stages.forEach((s, si) => {
    nameRule(`s.${si}.name`, s.name, '阶段名称')
    s.chains.forEach((c, ci) => c.forEach((j, ji) => {
      const k = `j.${si}.${ci}.${ji}`
      nameRule(k + '.name', j.name, '任务名称')
      if (j.pluginType === 'TEXT') {
        if (!j.text) E[k + '.text'] = 'TEXT 插件需要 text，留空会让后端返回 500。'
        else if (clen(j.text) > 64) E[k + '.text'] = `最多 64 个字符，现在是 ${clen(j.text)} 个。`
        return
      }
      if (F.triggerOrigin !== 'ARTIFACT') E[k + '.type'] = 'VOLCANO_DEPLOY 只能用在触发来源为「制品库」的流水线里（VOLCANO_DEPLOY_TRIGGER_ORIGIN_INVALID）。'
      const d = j.deploy, script = d.deployScript.replace(/\r\n/g, '\n')
      if (!RE.instanceId.test(d.instanceId)) E[k + '.instanceId'] = '格式是 i- 加 1–62 个字母或数字。'
      if (!RE.appName.test(d.appName)) E[k + '.appName'] = '1–64 个小写字母、数字、下划线或短横线，以字母或数字开头。'
      if (!script.trim()) E[k + '.deployScript'] = '请填写部署脚本。'
      else if (script.includes('\0')) E[k + '.deployScript'] = '脚本里不能有 NUL 字符。'
      else if (bytesOf(script) > 2048) E[k + '.deployScript'] = `超过 2048 字节（现在 ${bytesOf(script)} 字节），一个中文字符占 3 字节。`
      if (d.runAs !== '' && !RE.runAs.test(d.runAs)) E[k + '.runAs'] = '小写字母或下划线开头，1–32 个字符。'
      if (d.timeoutSeconds !== '' && (!/^\d+$/.test(d.timeoutSeconds) || +d.timeoutSeconds < 30 || +d.timeoutSeconds > 480)) E[k + '.timeoutSeconds'] = '需要 30–480 之间的整数，留空表示默认 300。'
    }))
  })
  return E
}

// 发给 POST /create/pipeline 的请求体（api/pipeline.ts 的 CreatePipelineRequest，键的顺序和静态页一样）里的一个任务
type ReqJob = NonNullable<CreatePipelineRequest['stageConfigs']>[number]['jobConfigs'][number][number]
function deployRaw(d: PnxDeploy): Record<string, string | number> {
  const o: Record<string, string | number> = { instanceId: d.instanceId, appName: d.appName, deployScript: d.deployScript }
  if (d.runAs !== '') o.runAs = d.runAs
  if (d.timeoutSeconds !== '') o.timeoutSeconds = /^\d+$/.test(d.timeoutSeconds) ? Number(d.timeoutSeconds) : d.timeoutSeconds
  return o
}
export function requestBody(F: PnxForm): CreatePipelineRequest {
  const b: CreatePipelineRequest = { uuid: F.uuid, name: F.name, triggerModel: F.triggerModel, triggerMatch: F.triggerMatch, triggerOrigin: F.triggerOrigin }
  if (F.triggerOrigin === 'GITHUB' && F.triggerModel === 'AUTOMATIC') b.branchPattern = F.branchPattern
  if (F.triggerOrigin === 'ARTIFACT') { const o: Record<string, unknown> = { repositoryId: F.artifact.repositoryId }; if (F.artifact.uploadName) o.uploadName = F.artifact.uploadName; b.originInfo = o }
  else {
    const g = F.github
    // 一个事件都没选时不发送 events，后端按 push 和 pull_request 都监听
    const o: Record<string, unknown> = { subscriptionId: g.subscriptionId }
    if (g.events.length) o.events = g.events.slice()
    if (prOn(g)) o.pullRequestActions = g.pullRequestActions.slice()
    o.ignoreDeletePush = g.ignoreDeletePush
    b.originInfo = o
  }
  b.stageConfigs = F.stages.map((s) => ({ uuid: s.uuid, name: s.name, jobConfigs: s.chains.map((c) => c.map((j): ReqJob => ({ uuid: j.uuid, name: j.name, pluginType: j.pluginType, pluginRaw: j.pluginType === 'TEXT' ? { text: j.text } : deployRaw(j.deploy) }))) }))
  return b
}

// 规则清单的一条：t 是说明（静态页的原文，<code> 标出代码），bad 是不满足的字段，na 表示这次用不到
export interface PnxRule {
  t: string
  bad: string[]
  na?: boolean
}
// 规则清单：和表单校验是同一套规则（validate 的结果），按条目汇总
export function pnxRules(F: PnxForm, E: Errors): PnxRule[] {
  const keys = Object.keys(E), pick = (re: RegExp) => keys.filter((k) => re.test(k))
  const jobs = F.stages.flatMap((s) => s.chains.flat())
  const anyD = jobs.some((j) => j.pluginType === 'VOLCANO_DEPLOY'), anyT = jobs.some((j) => j.pluginType === 'TEXT')
  const ids = [F.uuid, ...F.stages.map((s) => s.uuid), ...jobs.map((j) => j.uuid)]
  const idBad = ids.some((u) => String(u).length !== 64) || new Set(ids).size !== ids.length
  const shapeOk = F.stages.length > 0 && F.stages.every((s) => s.chains.length > 0 && s.chains.every((c) => c.length > 0))
  const auto = F.triggerOrigin === 'GITHUB' && F.triggerModel === 'AUTOMATIC'
  const br = pick(/^branchPattern$/)
  return [
    { t: '流水线、阶段和任务的 <code>uuid</code> 都正好 64 个字符，互不重复', bad: idBad ? ['uuid'] : [] },
    { t: '流水线、阶段和任务的名称都是 10–64 个字符', bad: pick(/^name$|\.name$/) },
    { t: '至少一个阶段；每个阶段至少一条任务链，每条链至少一个任务', bad: shapeOk ? [] : ['name'] },
    F.triggerOrigin === 'GITHUB'
      ? { t: 'GitHub：填写 <code>subscriptionId</code>（<code>events</code> 可以不选，不选按 push 和 pull_request 都监听）', bad: pick(/^github\./) }
      : { t: '制品库：选好 <code>repositoryId</code>；<code>uploadName</code> 留空，或 1–128 个合法字符且不含连续两个点（<code>..</code>）', bad: pick(/^artifact\./) },
    { t: 'GitHub 自动触发必须填写 <code>branchPattern</code>，最多 512 个字符', bad: br, na: !auto && !br.length },
    { t: 'TEXT 任务的 <code>text</code> 必填，最多 64 个字符', bad: pick(/\.text$/), na: !anyT },
    { t: 'VOLCANO_DEPLOY 只能用在触发源为制品库的流水线里', bad: pick(/\.type$/), na: !anyD },
    { t: '<code>instanceId</code>、<code>appName</code>、<code>runAs</code> 符合格式', bad: pick(/\.(instanceId|appName|runAs)$/), na: !anyD },
    { t: '部署脚本不为空、没有 NUL，CRLF 换成 LF 后不超过 2048 字节（UTF-8）', bad: pick(/\.deployScript$/), na: !anyD },
    { t: '<code>timeoutSeconds</code> 是 30–480 的整数，留空按 300', bad: pick(/\.timeoutSeconds$/), na: !anyD },
  ]
}
// 把带 <code> 的说明切成几段：偶数位是文字，奇数位是代码（模板里分别渲染成文字和 <code>，不用 v-html）
export const codeParts = (t: string): string[] => t.split(/<code>(.*?)<\/code>/)

// 结构预览上方的计数：几个阶段、几个任务、几个部署
export function structMeta(F: PnxForm): string {
  const jobs = F.stages.flatMap((s) => s.chains.flat()), dep = jobs.filter((j) => j.pluginType === 'VOLCANO_DEPLOY').length
  return `${F.stages.length} 个阶段 · ${jobs.length} 个任务${dep ? ` · ${dep} 个部署` : ''}`
}
// 错误属于哪个分区（分区导航上的计数）
export const secOf = (k: string): '1' | '2' | '3' => (k === 'name' ? '1' : /^(artifact|github)\.|^branchPattern$/.test(k) ? '2' : '3')
// 任务链的字母：A、B、C…
export const chainLetter = (ci: number): string => String.fromCharCode(65 + ci)
