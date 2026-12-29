// 页面上的计时：替代静态页每秒刷新 [data-elapsed]、[data-prog]、[data-poll] 的那个 setInterval。
// clock.tick 每秒加一；读它的计算属性和模板每秒重新计算一次，用的“现在”仍是 nowMs() 的精确值
import { reactive } from 'vue'
import { fmtDur, nowMs } from './format'

export const clock = reactive({ tick: 0 })

// 每秒先执行登记的检查（比如看部署记录是不是刚刚超时，见 shell/poll.ts 的 useOverdueRefresh），再让计时往前走一格。
// 返回取消登记的函数
const tickers: Array<() => void> = []
export function onClockTick(fn: () => void): () => void {
  tickers.push(fn)
  return () => {
    const i = tickers.indexOf(fn)
    if (i >= 0) tickers.splice(i, 1)
  }
}
const timer = setInterval(() => {
  // 先复制一份：检查里可能取消登记（比如刷新页面时卸载了组件）
  for (const fn of tickers.slice()) {
    try {
      fn()
    } catch (e) {
      console.error(e)
    }
  }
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
// 部署进度条的宽度：已用时间占 timeoutSeconds 的比例，最多 100%（和 [data-prog] 的计算一致）；
// 浏览器的时钟比服务端的 dispatchStartedAt 慢时已用时间是负的，按 0 算
export const progWidth = (since: string, timeoutSec: number): string =>
  Math.max(0, Math.min(100, ((tickNow() - Date.parse(since)) / 1000 / Number(timeoutSec)) * 100)).toFixed(1) + '%'
