// 上传页面按需读的数据：“上传之后会怎样”（GET …/artifacts/{artifactName}）和版本建议（GET …/artifacts?uploadName=）。
// 按键缓存（键里有制品库的 id 和名字）。要的键变了先等 250 毫秒，这期间没有新的变化才发请求（输入时每个字都会变）；
// 同一时刻最多一个请求，要的键又变了就取消还没回来的那个，它的回应不会再显示。
// 失败的不缓存：记下错误给页面显示，等用户再输入时重新读（读到回应时引起的刷新不重读，免得服务端一直出错时反复请求）
import { asApiError, type ApiError } from '../../api/http'

// 读到的结果；null 表示还在读（或者还没开始读）
export type Got<T> = { ok: true; value: T } | { ok: false; error: ApiError } | null

export interface Lookup<T> {
  get: (key: string) => Got<T>
  // 页面现在要这个键（'' 表示什么也不要：等着的和正在读的都取消）。retry：之前读失败了也重新读（用户的输入引起的刷新）。
  // 返回 true 表示这次安排了读取，页面要按“正在读”重新算一遍
  want: (key: string, retry: boolean) => boolean
  // 页面自己知道的结果（比如上传成功后服务端返回的那一份）
  set: (key: string, value: T) => void
  peek: (key: string) => T | undefined
  // 忘掉这个键：下次要它时重新读
  drop: (key: string) => void
  // 页面卸载：取消等着的和正在读的，之后什么也不做
  stop: () => void
}

const DEBOUNCE_MS = 250

// read 读一个键；settled 在一个键读完（成功或者失败）之后调用，取消的不算
export function createLookup<T>(read: (key: string, signal: AbortSignal) => Promise<T>, settled: (key: string) => void): Lookup<T> {
  // 值本身可以是 null（比如 404 表示没有这个制品），所以用 has 判断有没有
  const cache = new Map<string, T>()
  const failed = new Map<string, ApiError>()
  let timer: ReturnType<typeof setTimeout> | null = null
  let timerKey = ''
  let flight: { key: string; ctl: AbortController } | null = null
  let stopped = false
  const busy = (key: string): boolean => timerKey === key || (!!flight && flight.key === key)
  // 取消等着的、正在读的：keep(键) 为 true 的留下
  function cancel(keep: (key: string) => boolean): void {
    if (timer && !keep(timerKey)) {
      clearTimeout(timer)
      timer = null
      timerKey = ''
    }
    if (flight && !keep(flight.key)) {
      flight.ctl.abort()
      flight = null
    }
  }
  function start(key: string): void {
    timer = null
    timerKey = ''
    const me = { key, ctl: new AbortController() }
    flight = me
    const done = (r: { ok: true; value: T } | { ok: false; error: ApiError }): void => {
      // 被取消、被新的请求取代，或者页面已经卸载：丢掉
      if (flight !== me || stopped) return
      flight = null
      if (r.ok) {
        cache.set(key, r.value)
        failed.delete(key)
      } else if (r.error.kind === 'abort') return
      else failed.set(key, r.error)
      settled(key)
    }
    read(key, me.ctl.signal).then((value) => done({ ok: true, value }), (e: unknown) => done({ ok: false, error: asApiError(e) }))
  }
  return {
    get(key) {
      if (cache.has(key)) return { ok: true, value: cache.get(key) as T }
      const e = failed.get(key)
      return e && !busy(key) ? { ok: false, error: e } : null
    },
    want(key, retry) {
      if (stopped) return false
      // 要的不是等着的、正在读的那一个：取消它们
      cancel((k) => k === key)
      if (!key || cache.has(key) || busy(key) || (failed.has(key) && !retry)) return false
      timerKey = key
      timer = setTimeout(() => start(key), DEBOUNCE_MS)
      return true
    },
    // 已经知道结果了：这个键还在等着或者正在读的，取消（回应可能比这个结果旧）
    set(key, value) {
      cancel((k) => k !== key)
      cache.set(key, value)
      failed.delete(key)
    },
    peek: (key) => cache.get(key),
    drop(key) {
      cancel((k) => k !== key)
      cache.delete(key)
      failed.delete(key)
    },
    stop() {
      stopped = true
      cancel(() => false)
    },
  }
}
