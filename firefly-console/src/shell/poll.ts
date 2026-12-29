// 页面的轮询：页面在 setup 里 await 到首屏数据之后调用 usePoll，挂载之后按 interval 定时重新读；
// 读到的数据和上一次的不一样（签名不同）时，页面把它放进自己的快照（apply），随后刷新页面（refreshPage：update 或
// renderInstant，见 page.ts），所以页面仍然只在静态页刷新的那些时刻刷新（PORTING 3.1）。
// 规则：
// - 首次读取在挂载之后（骨架期间不读），按 interval(initial) 安排；卸载时停止，并中止正在进行的请求；
// - 同一时间只有一个请求：reload()、restart() 中止正在进行的请求，它的结果丢掉，不算成功也不算失败；
// - 每次读完都按手上的数据重新算下一次的间隔 interval(data)，0 表示不按时间读，等下一次 reload() 或 restart()；
// - 页面不可见时不读（nextAt 为 null），重新可见时马上读；
// - 失败时 failures 加一，一连串失败的第一次弹出提示，下一次在 min(30 秒, interval(上一次读到的数据) × 2^min(failures, 4)) 之后；
// - nextAt 是下一次读取的时刻，读取进行中保持原值（倒计时停在 1，不会每 3 秒闪成“—”），没有安排时才是 null
import { onBeforeUnmount, onMounted, ref, type Ref } from 'vue'
import { errorText } from '../api/errors'
import { ApiError, type Service } from '../api/http'
import type { DeployRecord } from '../api/pipeline'
import { onClockTick } from '../lib/clock'
import { recOverdue } from '../lib/rec'
import { toast } from '../services/toast'
import { instanceGone, refreshPage } from './page'

export interface Poll<T> {
  // 马上读一次（interval 为 0 时也读），中止正在进行的请求；这次读取应用了、失败了或者被更新的 reload()/restart() 取代时结束，不会拒绝
  reload: () => Promise<void>
  // 换一个起点：把 initial 当作上一次读到的数据（签名的基准），failures 归零，中止正在进行的请求，按 interval(initial) 安排、不马上读
  restart: (initial: T) => void
  // 下一次读的时间（epoch 毫秒）
  nextAt: Ref<number | null>
  // 连续失败的次数
  failures: Ref<number>
}

export interface PollOptions<T> {
  // 这个轮询读的是哪个服务（给读代码的人看）。失败提示里的服务名取自 ApiError 自己的 service，usePoll 不读这个字段
  service: Service
  // setup 里 await 到的数据
  initial: T
  fetch: (signal: AbortSignal) => Promise<T>
  // 毫秒；0 = 不按时间读（reload() 仍然读）
  interval: (data: T) => number
  // 数据的签名，默认 JSON.stringify
  sig?: (data: T) => string
  // 签名变了：页面把新数据放进自己的快照，随后 usePoll 调用 refreshPage()
  apply: (data: T) => void
}

const MAX_DELAY_MS = 30000
const isAbort = (e: unknown): boolean => (e instanceof ApiError && e.kind === 'abort') || (e instanceof DOMException && e.name === 'AbortError')

export function usePoll<T>(o: PollOptions<T>): Poll<T> {
  const nextAt = ref<number | null>(null)
  const failures = ref(0)
  // 组件已经卸载（离开页面时 setup 还在等首屏数据）：返回一个什么也不做的 Poll，不登记任何钩子
  if (instanceGone()) return { reload: () => Promise.resolve(), restart: () => {}, nextAt, failures }

  const sigOf = o.sig ?? ((d: T): string => JSON.stringify(d))
  let data = o.initial
  let lastSig = sigOf(data)
  let mounted = false
  let stopped = false
  let timer: ReturnType<typeof setTimeout> | null = null
  // 页面不可见时到了该读的时候：重新可见时马上读
  let dueWhileHidden = false
  // 正在进行的读取；waiters 是等着它的 reload()
  interface Flight {
    ctrl: AbortController
    waiters: Array<() => void>
  }
  let flight: Flight | null = null

  const hidden = (): boolean => document.visibilityState !== 'visible'
  function clearTimer(): void {
    if (timer !== null) {
      clearTimeout(timer)
      timer = null
    }
  }
  // 安排下一次读取：delay 毫秒之后；0（或者不是正数）、还没挂载、已经卸载时不安排；页面不可见时记下，等可见时再读
  function schedule(delay: number): void {
    clearTimer()
    dueWhileHidden = false
    if (stopped || !mounted || !(delay > 0)) {
      nextAt.value = null
      return
    }
    if (hidden()) {
      nextAt.value = null
      dueWhileHidden = true
      return
    }
    nextAt.value = Date.now() + delay
    timer = setTimeout(() => {
      timer = null
      if (!flight) void start()
    }, delay)
  }
  // 中止正在进行的读取：它的结果丢掉；等着它的 reload() 就此结束
  function supersede(): void {
    const f = flight
    if (!f) return
    flight = null
    f.ctrl.abort()
    for (const w of f.waiters) w()
  }
  function start(): Promise<void> {
    supersede()
    const f: Flight = { ctrl: new AbortController(), waiters: [] }
    flight = f
    const done = new Promise<void>((resolve) => f.waiters.push(resolve))
    // fetch 同步抛出的错误也按失败处理
    new Promise<T>((resolve) => resolve(o.fetch(f.ctrl.signal))).then(
      (d) => finish(f, () => succeeded(d)),
      (e: unknown) => finish(f, () => failed(e)),
    )
    return done
  }
  function finish(f: Flight, handle: () => void): void {
    // 已经被取代，或者组件已经卸载
    if (flight !== f) return
    flight = null
    try {
      handle()
    } catch (e) {
      console.error(e)
    } finally {
      for (const w of f.waiters) w()
    }
  }
  function succeeded(d: T): void {
    failures.value = 0
    data = d
    schedule(o.interval(d))
    const s = sigOf(d)
    if (s === lastSig) return
    lastSig = s
    o.apply(d)
    refreshPage()
  }
  function failed(e: unknown): void {
    // 不是这里中止的取消（比如 fetch 里还用了别的信号）：不算失败，照常安排下一次
    if (isAbort(e)) {
      schedule(o.interval(data))
      return
    }
    failures.value += 1
    if (failures.value === 1) toast(`${errorText(e)}页面上显示的是上一次读到的数据，恢复后会自动更新。`, 'bad', 5200)
    const base = o.interval(data)
    schedule(base > 0 ? Math.min(MAX_DELAY_MS, base * 2 ** Math.min(failures.value, 4)) : 0)
  }
  function onVisibility(): void {
    if (stopped || !mounted) return
    if (hidden()) {
      if (timer !== null) {
        clearTimer()
        dueWhileHidden = true
      }
      nextAt.value = null
    } else if (dueWhileHidden) {
      dueWhileHidden = false
      if (!flight) void start()
    }
  }

  onMounted(() => {
    mounted = true
    document.addEventListener('visibilitychange', onVisibility)
    // 挂载之前已经在读（比如骨架期间有 reload()）：读完时再安排
    if (!flight) schedule(o.interval(data))
  })
  onBeforeUnmount(() => {
    stopped = true
    clearTimer()
    nextAt.value = null
    document.removeEventListener('visibilitychange', onVisibility)
    supersede()
  })

  return {
    reload: () => {
      if (stopped) return Promise.resolve()
      clearTimer()
      return start()
    },
    restart: (initial: T) => {
      if (stopped) return
      supersede()
      data = initial
      lastSig = sigOf(initial)
      failures.value = 0
      schedule(o.interval(initial))
    },
    nextAt,
    failures,
  }
}

// 正在运行的部署刚刚超过 timeoutSeconds 的那一刻刷新一次页面（换成“超时还没有结论”的说明）。
// 每条记录（jobBuildId:executionAttempt）记下上一次是否已经超时：上一次没有、这一次有的，触发刷新；第一次见到的只记下来，
// 因为打开页面时、新数据到达时就已经超时的记录，当时就是按超时画的。有记录触发时只调用一次 refreshPage()
export function useOverdueRefresh(records: () => readonly DeployRecord[]): void {
  if (instanceGone()) return
  const keyOf = (r: DeployRecord): string => `${r.jobBuildId}:${r.executionAttempt}`
  const states = (): Map<string, boolean> => {
    const m = new Map<string, boolean>()
    for (const r of records()) m.set(keyOf(r), recOverdue(r))
    return m
  }
  let seen = new Map<string, boolean>()
  let off: (() => void) | null = null
  onMounted(() => {
    seen = states()
    off = onClockTick(() => {
      const now = states()
      let fired = false
      for (const [k, over] of now) if (over && seen.get(k) === false) fired = true
      seen = now
      if (fired) refreshPage()
    })
  })
  onBeforeUnmount(() => {
    if (off) off()
  })
}
