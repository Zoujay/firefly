// 右下角的提示：和静态页的 toast(msg, kind, ms) 一样。msg 是 HTML（静态页就是这样拼的），里面的数据先用 esc() 转义
import { reactive } from 'vue'

type ToastKind = 'ok' | 'bad' | 'info'
interface ToastItem {
  id: number
  msg: string
  kind: ToastKind
  out: boolean
}
// ToastHost 按顺序渲染这个列表
export const toasts = reactive<ToastItem[]>([])
let seq = 0

export function toast(msg: string, kind: ToastKind = 'ok', ms = 3400): void {
  toasts.push({ id: ++seq, msg, kind, out: false })
  const t = toasts[toasts.length - 1]
  // 到时间先淡出（.out），0.22 秒后再移走
  setTimeout(() => {
    t.out = true
    setTimeout(() => {
      const i = toasts.indexOf(t)
      if (i >= 0) toasts.splice(i, 1)
    }, 220)
  }, ms)
}
