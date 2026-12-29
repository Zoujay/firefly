// 页面上的计时：替代静态页每秒刷新 [data-elapsed]、[data-prog]、[data-poll] 的那个 setInterval。
// clock.tick 每秒加一；读它的计算属性和模板每秒重新计算一次，用的“现在”仍是 nowMs() 的精确值
import { reactive } from 'vue'
import { T0, fmtDur, nowMs } from './format'

export const clock = reactive({ tick: 0 })

// 每秒先执行登记的检查（比如标出刚超时的部署记录），再让计时往前走一格
const tickers: Array<() => void> = []
export function onClockTick(fn: () => void): void {
  tickers.push(fn)
}
const timer = setInterval(() => {
  for (const fn of tickers) fn()
  clock.tick += 1
}, 1000)
// 开发时模块热替换会重新执行这个文件：先停掉旧的计时器
if (import.meta.hot) import.meta.hot.dispose(() => clearInterval(timer))

// 依赖 clock.tick 的“现在”：在模板或 computed 里用它，每秒会重新取值
function tickNow(): number {
  void clock.tick
  return nowMs()
}
// 从 since 到现在过了多久（和 [data-elapsed] 的内容一致）
export const elapsedText = (since: string): string => fmtDur((tickNow() - Date.parse(since)) / 1000)
// 部署进度条的宽度：已用时间占 timeoutSeconds 的比例，最多 100%（和 [data-prog] 的计算一致）
export const progWidth = (since: string, timeoutSec: number): string =>
  Math.min(100, ((tickNow() - Date.parse(since)) / 1000 / Number(timeoutSec)) * 100).toFixed(1) + '%'
// 打开页面后过了几秒：[data-poll] 的“几秒后刷新”按它每 3 秒循环一次
export const pollSec = (): number => Math.floor((performance.now() - T0) / 1000)
