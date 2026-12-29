// 对话框（静态页的 openModal）：全页只有一个 <dialog id="modal">，由 ModalHost 渲染。
// 选项和行为都和静态页一样：确认按钮只生效一次（busy），操作进行中不响应 Esc，关闭后焦点回到打开它的元素；
// 另外 body 可以是一个 Vue 组件，组件里用 useModal() 禁用或启用确认按钮、在回车时确认
import { markRaw, nextTick, reactive, shallowRef, type Component } from 'vue'

interface ModalOptions {
  // 标题：HTML 字符串，里面的数据先用 esc() 转义
  title: string
  // 正文：HTML 字符串（数据先 esc），或者一个组件（props 放在 bodyProps）
  body?: string | Component
  bodyProps?: Record<string, unknown>
  // 按钮文字；传空串就不显示那个按钮
  confirm?: string
  cancel?: string
  // 危险操作：确认按钮是红色实心的，打开时焦点放在取消按钮上
  danger?: boolean
  // 点确认后执行；返回 Promise 时按钮转圈，结束后关闭对话框
  onConfirm?: () => unknown
  // 宽一些：min(640px, 100vw - 32px)
  wide?: boolean
  // 说明很长：底部按钮固定在下面，内容从头开始显示（静态页重试确认里加的 m-long）
  long?: boolean
  // 打开后把焦点放到对话框里的这个元素上（选择器），比如删除确认里要输入名字的输入框
  initialFocus?: string
}

// ModalHost 渲染用的状态；seq 每打开一次加一，正文组件每次都是新的实例
export const modal = reactive({
  seq: 0,
  title: '',
  confirm: '确定',
  cancel: '取消',
  danger: false,
  wide: false,
  long: false,
  busy: false,
  okDisabled: false,
})
export const modalBody = shallowRef<string | Component>('')
export const modalBodyProps = shallowRef<Record<string, unknown>>({})

let dialogEl: HTMLDialogElement | null = null
let onConfirm: (() => unknown) | undefined
let prevFocus: Element | null = null
export function registerModalDialog(el: HTMLDialogElement | null): void { dialogEl = el }

export function openModal(o: ModalOptions): void {
  prevFocus = document.activeElement
  onConfirm = o.onConfirm
  Object.assign(modal, {
    seq: modal.seq + 1, title: o.title, confirm: o.confirm ?? '确定', cancel: o.cancel ?? '取消',
    danger: !!o.danger, wide: !!o.wide, long: !!o.long, busy: false, okDisabled: false,
  })
  modalBody.value = o.body == null ? '' : typeof o.body === 'string' ? o.body : markRaw(o.body)
  modalBodyProps.value = o.bodyProps || {}
  // 等新内容渲染进 <dialog> 再打开，然后放焦点：危险操作放在取消按钮上，其余放在确认按钮上
  void nextTick(() => {
    const d = dialogEl
    if (!d) return
    if (!d.open) d.showModal()
    const target = o.danger ? d.querySelector<HTMLElement>('[data-m="close"]:not(.icon)') : d.querySelector<HTMLElement>('[data-m="ok"]')
    if (target) target.focus()
    if (o.initialFocus) d.querySelector<HTMLElement>(o.initialFocus)?.focus()
    if (o.long) d.scrollTop = 0
  })
}

function closeModal(): void {
  if (dialogEl && dialogEl.open) dialogEl.close()
}
// busy：确认操作已经开始。确认按钮只生效一次——连按两次回车、或者在输入框里再按回车，都不会把操作做两遍
async function runConfirm(): Promise<void> {
  modal.busy = true
  try {
    if (onConfirm) await onConfirm()
  } finally {
    modal.busy = false
    closeModal()
  }
}
// 对话框上的点击：点遮罩（dialog 本身）或 data-m="close" 关闭，点 data-m="ok" 确认
export function onModalClick(e: MouseEvent): void {
  if (modal.busy) return
  if (e.target === dialogEl) return closeModal()
  const b = (e.target as Element).closest<HTMLButtonElement>('[data-m]')
  if (!b) return
  if (b.dataset.m === 'close') return closeModal()
  if (b.disabled) return
  void runConfirm()
}
// 操作进行中不响应 Esc，免得对话框先关掉、操作却还在后台继续
export function onModalCancel(e: Event): void {
  if (modal.busy) e.preventDefault()
}
// 对话框开着时，静态页把页面上的一块整个重写了（比如每走一步模拟执行都重写导航树）：打开对话框之前焦点所在的元素随之没了，
// 关上对话框时焦点回不到那里（浏览器也放不回去），落在 body 上。Vue 保留了这些元素，关上时焦点会被放回去；
// 重写的地方在这里登记一下（选择器），关上对话框后焦点回到其中时再把它移走。对话框没开时什么也不做
const redrawn: string[] = []
export function markRedrawnUnderModal(selector: string): void {
  if (dialogEl && dialogEl.open && !redrawn.includes(selector)) redrawn.push(selector)
}
export function onModalClose(): void {
  modal.long = false
  const prev = prevFocus as HTMLElement | null
  if (prev && prev.focus && prev.isConnected) prev.focus({ preventScroll: true })
  // 对话框开着时被静态页整个重写过的地方：打开前焦点所在的元素在静态页里已经没了，焦点放不回去，留在 body 上
  if (redrawn.length) {
    const ae = document.activeElement
    if (ae instanceof HTMLElement && ae.closest(redrawn.join(', '))) ae.blur()
    redrawn.length = 0
  }
}

// 正文组件里用：控制确认按钮、在输入框里按回车时确认
interface ModalContext {
  // 禁用或启用确认按钮；确认已经开始（busy）后不再改
  setConfirmDisabled: (disabled: boolean) => void
  // 和点确认按钮一样：按钮被禁用或者已经在进行中时什么也不做
  confirm: () => void
  // 确认是否已经开始
  isBusy: () => boolean
  close: () => void
}
export function useModal(): ModalContext {
  return {
    setConfirmDisabled: (disabled) => { if (!modal.busy) modal.okDisabled = disabled },
    confirm: () => { if (!modal.busy && !modal.okDisabled && modal.confirm) void runConfirm() },
    isBusy: () => modal.busy,
    close: closeModal,
  }
}
