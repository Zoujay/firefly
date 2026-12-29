// 概览里会随读到的数据变化的一部分（静态页 ovxParts() 里的一项）怎么更新，和静态页的 ovxUpdate 一样：
// - 打开页面时算一次（静态页在显示骨架之前就算好了 P）；
// - 之后每次刷新（OVX.seq 变了：外壳调用页面的 update，只在页面显示出来以后）按当时的数据（data.ts 的 OVD）和时间重新算，别的时候不算；
// - 算出来的内容和上次一样时什么也不动；不一样时整块重新生成（模板里把 sig 当 key），相当于静态页的 innerHTML。
// 整块重新生成很要紧：静态页里这部分的旧元素都没了，浏览器的滚动锚点（scroll anchoring）跟着失效、页面不会自动滚动，
// j/k 选中框按 data-kbd-row 找回新的那一行，提示框重新隐藏，焦点按位置放回（见 keepFocus.ts）；Vue 原地修补的话这几样都会不一样。
// compute 必须返回普通数据（不能带响应式对象）：模板只读算好的结果，两次刷新之间数据变了也不跟着变
import { computed, shallowRef, watch, type ComputedRef, type ShallowRef } from 'vue'
import { OVX } from './state'

interface OvxPart<T> {
  cur: Readonly<ShallowRef<T>>
  // 内容的签名：内容变了它才变
  sig: ComputedRef<string>
  // 不等下一次刷新，马上按现在的数据重算（图表 / 表格切换时静态页立刻用现在的数据重画图表）
  recompute: () => void
}
export function useOvxPart<T>(compute: () => T): OvxPart<T> {
  const cur = shallowRef(compute())
  const recompute = (): void => { cur.value = compute() }
  watch(() => OVX.seq, recompute)
  return { cur, sig: computed(() => JSON.stringify(cur.value)), recompute }
}
