// 整块重画前后的焦点（静态页的 focusMemo 和 focusRestore）：重画之前记下焦点所在的元素——它在容器里的位置，
// 以及 data-act、data-job、href 这些能认出它的属性；重画之后先按位置找，位置上的元素对不上（结构变了）时再按属性找
// 同一个元素，找到了、能看见、没有禁用就把焦点放回去，否则焦点留在 body 上。
// 用在静态页调用它们的地方：执行状态页的整页重画（render({ keep: true })）和流水线列表的 draw()
import { kbxVisible } from './kbx'

const FK_ATTRS = ['id', 'data-act', 'data-job', 'data-att', 'data-id', 'data-pid', 'data-bid', 'data-lgv', 'data-det', 'data-fk', 'data-kbd-row', 'data-origin', 'data-status', 'name', 'value', 'href']

export interface FocusMemo {
  // 从容器往下，每一层是第几个子元素
  path: number[]
  tag: string
  attrs: Array<[string, string]>
}

// 焦点不在容器里时返回 null
export function focusMemo(box: HTMLElement | null): FocusMemo | null {
  const ae = document.activeElement
  if (!box || !ae || ae === document.body || ae === box || !box.contains(ae)) return null
  const path: number[] = []
  for (let x: Element = ae; x !== box && x.parentElement; x = x.parentElement) path.unshift(Array.prototype.indexOf.call(x.parentElement.children, x))
  const attrs = FK_ATTRS.flatMap((a): Array<[string, string]> => {
    const v = ae.getAttribute(a)
    return v === null ? [] : [[a, v]]
  })
  return { path, tag: ae.tagName, attrs }
}

// 焦点已经在容器里（重画之后有别的代码放过焦点）时什么也不做
export function focusRestore(box: HTMLElement | null, m: FocusMemo | null): void {
  const ae = document.activeElement
  if (!box || !m || (ae && ae !== document.body && box.contains(ae))) return
  const same = (el: Element | null): boolean => !!el && el.tagName === m.tag && m.attrs.every(([a, v]) => el.getAttribute(a) === v)
  let el: Element | null = box
  for (const i of m.path) el = el ? el.children[i] || null : null
  if (!same(el)) {
    const sel = m.attrs.map(([a, v]) => `[${a}="${CSS.escape(v)}"]`).join('')
    el = sel ? Array.from(box.querySelectorAll(m.tag.toLowerCase() + sel)).find(same) || null : null
  }
  if (el instanceof HTMLElement && !('disabled' in el && el.disabled) && kbxVisible(el)) el.focus({ preventScroll: true })
}
