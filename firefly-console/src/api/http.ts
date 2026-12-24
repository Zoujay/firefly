// 和两个后端服务通信的基础：服务前缀、请求、错误分类。
// 控制台只向自己的源发请求：/pipeline-api/ 开头的转给流水线服务（firefly-app），/artifact-api/ 开头的转给制品库服务（firefly-artifact），
// 转发时去掉前缀。开发和预览时由 vite.config.ts 的代理转发，部署时由反向代理按同样的规则转发
import { reactive } from 'vue'

export type Service = 'pipeline' | 'artifact'
export const SERVICE_BASE: Record<Service, string> = { pipeline: '/pipeline-api', artifact: '/artifact-api' }

// 每个服务最近一次请求（request()）的结果，侧边栏底部的服务状态读它：ok = 服务有响应（包括业务错误和其他 HTTP 错误），
// down = 没有响应（网络不通、代理连不上后端、超时），null = 还没有结果（启动时读导航树数字的请求还没回来）。取消的请求不算
export type ServiceState = 'ok' | 'down' | null
export const SERVICE_STATE = reactive<Record<Service, ServiceState>>({ pipeline: null, artifact: null })

// 请求失败：kind 区分网络不通、超时、代理连不上后端、业务错误（{code,message,timestamp}）、其他 HTTP 错误和取消
export type ApiErrorKind = 'network' | 'timeout' | 'unreachable' | 'business' | 'http' | 'abort'

interface ApiErrorInit {
  service: Service
  kind: ApiErrorKind
  status?: number
  code?: string
  detail?: string
  timeoutMs?: number
  // 出错的请求（比如 "GET /pipeline-builds/42"），只用在英文的 message 里，方便在控制台里看
  where?: string
  cause?: unknown
}

export class ApiError extends Error {
  readonly service: Service
  readonly kind: ApiErrorKind
  // HTTP 状态；network / timeout / abort 时为 0
  readonly status: number
  // 业务错误码；不是业务错误时为 ''
  readonly code: string
  // 业务错误的英文 message；其余为 ''（绝不保留 Spring 默认错误体里的 message、trace、errors）
  readonly detail: string
  // kind 为 timeout 时等了多少毫秒（errorText 要说“在几秒内没有响应”）；其余为 0
  readonly timeoutMs: number
  constructor(o: ApiErrorInit) {
    const status = o.status ?? 0, code = o.code ?? ''
    super(`${o.where ? o.where + ': ' : ''}${o.service} service ${o.kind}${status ? ' ' + status : ''}${code ? ' ' + code : ''}`, o.cause === undefined ? undefined : { cause: o.cause })
    this.name = 'ApiError'
    this.service = o.service
    this.kind = o.kind
    this.status = status
    this.code = code
    this.detail = o.detail ?? ''
    this.timeoutMs = o.timeoutMs ?? 0
  }
}

// 响应体怎么读：json 按 JSON 解析；jsonOrNull 空响应体得到 null（GET /pipeline?uuid= 查不到时是 200 加空响应体）；
// text 原样返回（POST /create/pipeline 的响应体是 uuid 原文）；none 不读内容（204）
export type Accept = 'json' | 'jsonOrNull' | 'text' | 'none'
// 读请求的选项：signal 用来取消（页面卸载、请求被新的请求取代）；timeoutMs 覆盖默认的超时
export interface ReqOpts {
  signal?: AbortSignal
  timeoutMs?: number
}
// 首屏里次要的数据（另一个服务、SNAPSHOT 对比）最多等 4 秒，超时就按读不到处理，不拖住整页
export const SECONDARY_TIMEOUT_MS = 4000
// 链接和输入里的编号：最多 15 位数字（JS 的数字精确、也装得下 Java 的 Long）；不符合的不发给后端
export const ID_RE = /^\d{1,15}$/
// 默认的超时：读 20 秒；写 60 秒（创建流水线时服务端还要检查制品库和 ECS 实例）
const GET_TIMEOUT_MS = 20000
const WRITE_TIMEOUT_MS = 60000

export type Query = Record<string, string | number | readonly string[] | null | undefined>
// 查询参数：跳过 null、undefined 和空数组（所以不会发出 status=），其余数组用“,”连起来；有参数时带上前面的“?”
export function queryString(q?: Query): string {
  if (!q) return ''
  const p = new URLSearchParams()
  for (const [k, v] of Object.entries(q)) {
    if (v == null) continue
    if (typeof v === 'object') {
      if (v.length) p.append(k, v.join(','))
    } else p.append(k, String(v))
  }
  const s = p.toString()
  return s ? '?' + s : ''
}

// 非 2xx 的响应变成 ApiError：JSON 对象里有字符串 code 的是业务错误；否则 502/503/504 算后端连不上
// （后端没启动时 Vite 的代理回 502、响应体为空），其余按 HTTP 状态处理。上传（XMLHttpRequest）也用它
export function responseError(service: Service, status: number, text: string, where?: string): ApiError {
  let body: unknown = null
  try {
    body = text ? JSON.parse(text) : null
  } catch {
    body = null
  }
  if (body && typeof body === 'object' && !Array.isArray(body)) {
    const b = body as { code?: unknown; message?: unknown }
    if (typeof b.code === 'string' && b.code) return new ApiError({ service, kind: 'business', status, code: b.code, detail: typeof b.message === 'string' ? b.message : '', where })
  }
  if (status === 502 || status === 503 || status === 504) return new ApiError({ service, kind: 'unreachable', status, where })
  return new ApiError({ service, kind: 'http', status, where })
}

// 请求没有拿到响应：调用方取消的是 abort（调用方忽略它），到了超时是 timeout，其余（fetch 的 TypeError）是 network
function failure(service: Service, e: unknown, caller: AbortSignal | undefined, timeout: AbortSignal, ms: number, where: string): ApiError {
  if (e instanceof ApiError) return e
  if (caller && caller.aborted) return new ApiError({ service, kind: 'abort', where, cause: e })
  if (timeout.aborted) return new ApiError({ service, kind: 'timeout', timeoutMs: ms, where, cause: e })
  return new ApiError({ service, kind: 'network', where, cause: e })
}

// 按请求失败的方式记下服务有没有响应（SERVICE_STATE），再把错误交给调用方抛出
function noted(e: ApiError): ApiError {
  if (e.kind === 'network' || e.kind === 'unreachable' || e.kind === 'timeout') SERVICE_STATE[e.service] = 'down'
  else if (e.kind !== 'abort') SERVICE_STATE[e.service] = 'ok'
  return e
}

// 发一个请求。地址 = 服务前缀 + path + 查询参数；path 里的编号、名字由调用方用 encodeURIComponent 编码。
// 有 body 时按 JSON 发送。失败时抛出 ApiError（见上面的分类）
export async function request<T>(
  service: Service,
  method: 'GET' | 'POST' | 'PUT' | 'DELETE',
  path: string,
  o: ReqOpts & { query?: Query; body?: unknown; accept?: Accept } = {},
): Promise<T> {
  const where = `${method} ${path}`
  const ms = o.timeoutMs ?? (method === 'GET' ? GET_TIMEOUT_MS : WRITE_TIMEOUT_MS)
  const timeout = AbortSignal.timeout(ms)
  const init: RequestInit = { method, cache: 'no-store', signal: o.signal ? AbortSignal.any([o.signal, timeout]) : timeout }
  if (o.body !== undefined) {
    init.body = JSON.stringify(o.body)
    init.headers = { 'Content-Type': 'application/json' }
  }
  let res: Response
  let text: string
  try {
    res = await fetch(SERVICE_BASE[service] + path + queryString(o.query), init)
    text = await res.text()
  } catch (e) {
    throw noted(failure(service, e, o.signal, timeout, ms, where))
  }
  if (!res.ok) throw noted(responseError(service, res.status, text, where))
  SERVICE_STATE[service] = 'ok'
  const accept = o.accept ?? 'json'
  if (accept === 'none') return undefined as T
  if (accept === 'text') return text as T
  if (accept === 'jsonOrNull' && !text.trim()) return null as T
  try {
    return JSON.parse(text) as T
  } catch (e) {
    // 2xx 但响应体不是 JSON（比如反向代理把请求转错了地方，回了一个 HTML 页面）
    throw new ApiError({ service, kind: 'http', status: res.status, where, cause: e })
  }
}

// 不是请求本身的错误（比如读响应的代码出了错）也变成 ApiError：kind 为 http、status 为 0，原来的错误放在 cause 里，
// errorText 显示成“出了点问题：…”。服务不知道是哪一个，记成 pipeline
export function asApiError(e: unknown): ApiError {
  if (e instanceof ApiError) return e
  if (e instanceof DOMException && e.name === 'AbortError') return new ApiError({ service: 'pipeline', kind: 'abort', cause: e })
  console.error(e)
  return new ApiError({ service: 'pipeline', kind: 'http', status: 0, where: 'unexpected error', cause: e })
}

// 把一次读取包起来，永远不抛出：页面在 setup 里 await 它，再按 ok 决定显示内容、NotFoundView 还是 ServiceErrorView
export async function attempt<T>(fn: () => Promise<T>): Promise<{ ok: true; value: T } | { ok: false; error: ApiError }> {
  try {
    return { ok: true, value: await fn() }
  } catch (e) {
    return { ok: false, error: asApiError(e) }
  }
}

// 404，并且（给了 code 时）是这个业务错误码
export const isNotFound = (e: ApiError, code?: string): boolean => e.status === 404 && (!code || e.code === code)
