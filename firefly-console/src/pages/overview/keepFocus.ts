// 概览里会变的部分更新时保住焦点（静态页 ovxUpdate 的做法）：更新前焦点在这部分里时，记下它从容器往下的位置（ovxPath）；
// 这部分整块重新生成之后（见 part.ts），把焦点放回同一位置的同类元素上（ovxAt），那里没有同类元素时焦点落在 body 上，和静态页一样。
// 比如建议的下一步里，焦点所在的卡片没了或挪了位置，焦点留在原来的位置上（那里现在是另一张卡片）。
// 内容没变、没有重新生成时，焦点所在的元素还在原位，什么也不用做。
// skipNext()：下一次更新不按位置放回，由调用的一方自己放焦点（图表 / 表格切换，见 OvxChart.vue）
import { onBeforeUpdate, onUpdated, type Ref } from 'vue'
import { ovxAt, ovxPath } from './ovx'

export function useKeepFocus(box: Ref<HTMLElement | null>): { skipNext: () => void } {
  let keep: { path: number[]; tag: string } | null = null
  let skip = false
  onBeforeUpdate(() => {
    const b = box.value, ae = document.activeElement
    keep = !skip && b && ae && ae !== b && b.contains(ae) ? { path: ovxPath(ae, b), tag: ae.tagName } : null
    skip = false
  })
  onUpdated(() => {
    const b = box.value, k = keep
    keep = null
    if (!b || !k) return
    const el = ovxAt(b, k.path)
    if (el instanceof HTMLElement && el.tagName === k.tag && el !== document.activeElement) el.focus({ preventScroll: true })
  })
  return { skipNext: () => { skip = true } }
}
