// 分页：两个服务的列表接口都是 page 从 1 开始、size 1–100，响应是 {items, page, size, total}，新的在前
import type { ReqOpts } from './http'

export interface Page<T> {
  items: T[]
  page: number
  size: number
  total: number
}

const ALL_SIZE = 100
const PARALLEL = 4

// 读出全部：先读第 1 页（每页 100 条），再读第 2 到 ceil(total / 100) 页，最多同时 4 个请求，按页的顺序接起来。
// o 原样传给每一个请求，所以超时按单个请求算；有一页失败时取消其余的请求，整体失败。
// 尽力而为：列表是新的在前，读的过程中有新上传（或者 SNAPSHOT 被覆盖）时，那一条挪到了已经读过的第 1 页，这次读不到，
// 被它挤下去的那一条会在两页的交界处出现两次。给了 key 时只保留每个 key 第一次出现的那一条（去掉后一种情况），前一种等下一次读取
export async function listAll<T>(
  fetchPage: (page: number, size: number, o?: ReqOpts) => Promise<Page<T>>,
  o: ReqOpts & { key?: (x: T) => string } = {},
): Promise<T[]> {
  const stop = new AbortController()
  const ro: ReqOpts = { signal: o.signal ? AbortSignal.any([o.signal, stop.signal]) : stop.signal, timeoutMs: o.timeoutMs }
  const first = await fetchPage(1, ALL_SIZE, ro)
  const pages = Math.ceil(first.total / ALL_SIZE)
  const rest: T[][] = []
  let next = 2
  const worker = async (): Promise<void> => {
    while (next <= pages) {
      const n = next++
      rest[n - 2] = (await fetchPage(n, ALL_SIZE, ro)).items
    }
  }
  try {
    await Promise.all(Array.from({ length: Math.min(PARALLEL, Math.max(0, pages - 1)) }, worker))
  } catch (e) {
    stop.abort()
    throw e
  }
  const all = first.items.concat(...rest)
  const key = o.key
  if (!key) return all
  const seen = new Set<string>()
  return all.filter((x) => {
    const k = key(x)
    if (seen.has(k)) return false
    seen.add(k)
    return true
  })
}
