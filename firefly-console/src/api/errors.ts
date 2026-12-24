// 请求失败时给人看的中文说明。结果可以直接放进 toast（HTML），也可以放进模板插值：
// 里面来自服务端的部分（REQUEST_CODE_ZH 里没有的错误码和它的英文消息）和意外错误的文字只转义了 & < >。
// 这几个字符在这些文字里几乎不会出现；真出现时 toast 里显示正常，模板插值里会显示成 &lt; 这样的实体
import { ApiError, type Service } from './http'

const SERVICE_ZH: Record<Service, string> = { pipeline: '流水线服务（firefly-app）', artifact: '制品库服务（firefly-artifact）' }

// 业务错误码的说明（两个服务的接口直接返回的那些）。制品库的几个页面在自己的字段旁边还有更具体的说明
export const REQUEST_CODE_ZH: Record<string, string> = {
  // 流水线服务：查询
  PIPELINE_NOT_FOUND: '没有这条流水线（PIPELINE_NOT_FOUND）。',
  PIPELINE_BUILD_NOT_FOUND: '没有这次执行（PIPELINE_BUILD_NOT_FOUND）。',
  PIPELINE_QUERY_INVALID: 'repositoryId 和 artifactName 要一起给出（PIPELINE_QUERY_INVALID）。',
  // 流水线服务：创建、触发流水线时检查制品库来源
  ARTIFACT_SERVICE_UNAVAILABLE: '流水线服务连不上制品库服务（ARTIFACT_SERVICE_UNAVAILABLE），稍后再试。',
  ARTIFACT_REPOSITORY_NOT_FOUND: '制品库不存在或者已经被删除（ARTIFACT_REPOSITORY_NOT_FOUND）。',
  ARTIFACT_NOT_FOUND: '制品库里没有这个制品（ARTIFACT_NOT_FOUND）。',
  ARTIFACT_SELECTION_REQUIRED: '还没有选制品（ARTIFACT_SELECTION_REQUIRED）。',
  ARTIFACT_SELECTION_INVALID: '选择制品的请求不合规则（ARTIFACT_SELECTION_INVALID）。',
  ARTIFACT_SELECTION_NOT_ALLOWED: '这条流水线只能选指定上传名的制品（ARTIFACT_SELECTION_NOT_ALLOWED）。',
  ARTIFACT_SELECTION_OUT_OF_RANGE: '这个制品已经不在可选的最近 100 个之内（ARTIFACT_SELECTION_OUT_OF_RANGE），请重新选一个。',
  ARTIFACT_REPOSITORY_INVALID: '制品库的参数不合规则（ARTIFACT_REPOSITORY_INVALID）。',
  ARTIFACT_NAME_INVALID: '名字或版本不合命名规则（ARTIFACT_NAME_INVALID）。',
  ARTIFACT_AUTOMATIC_TRIGGER_UNSUPPORTED: '制品库来源的流水线只能手动触发（ARTIFACT_AUTOMATIC_TRIGGER_UNSUPPORTED）。',
  // 流水线服务：创建带部署任务的流水线
  VOLCANO_NOT_CONFIGURED: '流水线服务没有配置火山引擎 ECS 凭据，不能建部署任务（VOLCANO_NOT_CONFIGURED）。',
  VOLCANO_DEPLOY_CONFIG_INVALID: '部署任务的配置不合规则（VOLCANO_DEPLOY_CONFIG_INVALID）。',
  VOLCANO_DEPLOY_TRIGGER_ORIGIN_INVALID: '有部署任务的流水线只能用制品库来源（VOLCANO_DEPLOY_TRIGGER_ORIGIN_INVALID）。',
  VOLCANO_INSTANCE_NOT_ALLOWED: '实例不在允许部署的白名单里（VOLCANO_INSTANCE_NOT_ALLOWED）。',
  VOLCANO_INSTANCE_NOT_FOUND: '在配置的地域里找不到这台实例（VOLCANO_INSTANCE_NOT_FOUND）。',
  VOLCANO_INSTANCE_NOT_SUPPORTED: '实例不是 Linux，不能部署（VOLCANO_INSTANCE_NOT_SUPPORTED）。',
  VOLCANO_AGENT_NOT_RUNNING: '实例上的云助手 Agent 没有在运行（VOLCANO_AGENT_NOT_RUNNING）。',
  VOLCANO_API_FAILED: '调用火山引擎 OpenAPI 失败（VOLCANO_API_FAILED），稍后再试。',
  VOLCANO_DEPLOYMENT_NOT_FOUND: '这次执行没有部署记录（VOLCANO_DEPLOYMENT_NOT_FOUND）。',
  GITHUB_SUBSCRIPTION_NOT_ACTIVE: 'GitHub 订阅还没有生效（GITHUB_SUBSCRIPTION_NOT_ACTIVE），要等 GitHub 的 ping 送达之后才能用。',
  // 制品库服务
  ARTIFACT_REPOSITORY_NAME_EXISTS: '这个制品库名称已经被占用（ARTIFACT_REPOSITORY_NAME_EXISTS）。',
  ARTIFACT_REPOSITORY_NOT_EMPTY: '制品库里还有制品，不能删除（ARTIFACT_REPOSITORY_NOT_EMPTY）。',
  ARTIFACT_BUCKET_NOT_FOUND: '这个 bucket 不存在（ARTIFACT_BUCKET_NOT_FOUND）。',
  ARTIFACT_BUCKET_REGION_MISMATCH: '这个 bucket 不在制品库服务所在的地域（ARTIFACT_BUCKET_REGION_MISMATCH）。',
  ARTIFACT_BUCKET_CHECK_FAILED: '检查 bucket 失败（ARTIFACT_BUCKET_CHECK_FAILED），通常是凭证、权限或网络的问题。',
  ARTIFACT_FILE_TYPE_NOT_ALLOWED: '这个制品库不接受这种文件（ARTIFACT_FILE_TYPE_NOT_ALLOWED）。',
  ARTIFACT_LENGTH_REQUIRED: '文件是空的，或者请求里没有文件长度（ARTIFACT_LENGTH_REQUIRED）。',
  ARTIFACT_TOO_LARGE: '文件超过了上传大小的上限（ARTIFACT_TOO_LARGE）。',
  ARTIFACT_UPLOAD_BUSY: '服务端同时处理的上传已满（ARTIFACT_UPLOAD_BUSY），稍后再试。',
  ARTIFACT_ALREADY_EXISTS: '同名的正式版本已经存在，不能再上传（ARTIFACT_ALREADY_EXISTS）。',
  ARTIFACT_NAME_CONFLICT: '这个制品名已经属于另一个上传名和版本（ARTIFACT_NAME_CONFLICT）。',
  ARTIFACT_UPLOAD_INCOMPLETE: '上传没有完成（ARTIFACT_UPLOAD_INCOMPLETE）。',
  ARTIFACT_CHECKSUM_MISMATCH: '上传的内容和给出的 SHA-256 对不上（ARTIFACT_CHECKSUM_MISMATCH）。',
  ARTIFACT_STORAGE_FAILED: '写入或读取 TOS 失败（ARTIFACT_STORAGE_FAILED），稍后再试。',
  ARTIFACT_OVERWRITTEN: '选中的 SNAPSHOT 在选择之后被重新上传了（ARTIFACT_OVERWRITTEN）。',
  ARTIFACT_OBJECT_MISSING: 'TOS 里找不到这个制品的对象（ARTIFACT_OBJECT_MISSING）。',
  ARTIFACT_OBJECT_CHANGED: 'TOS 里这个制品的对象和索引对不上（ARTIFACT_OBJECT_CHANGED）。',
}

const escText = (s: string): string => s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')

// 任意一个错误的中文说明（toast、ServiceErrorView、页面里的错误说明都用它）
export function errorText(e: unknown): string {
  if (!(e instanceof ApiError)) return `出了点问题：${escText(String(e))}`
  const svc = SERVICE_ZH[e.service]
  switch (e.kind) {
    case 'network':
    case 'unreachable':
      return `${svc}没有响应，请确认它已经启动。`
    case 'timeout':
      return `${svc}在 ${Math.ceil(e.timeoutMs / 1000)} 秒内没有响应。`
    case 'abort':
      return '请求已经取消。'
    case 'business':
      return REQUEST_CODE_ZH[e.code] ?? `${svc}返回 ${escText(e.code)}：${escText(e.detail)}`
    case 'http':
      // 不是请求本身的错误（asApiError 包起来的）：原来的错误在 cause 里
      if (e.status === 0) return `出了点问题：${escText(String(e.cause ?? e.message))}`
      if (e.status >= 200 && e.status < 300) return `${svc}返回的内容读不懂（HTTP ${e.status}）。`
      if (e.status === 400) return `${svc}拒绝了这个请求（400）。`
      if (e.status === 404) return `${svc}没有这个接口（404），可能还是旧版本。`
      if (e.status === 409) return '请求和服务端现在的状态冲突（409）。'
      if (e.status >= 500) return `${svc}出错了（HTTP ${e.status}）。`
      return `${svc}返回了 HTTP ${e.status}。`
  }
}
