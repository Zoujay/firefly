// 外壳的全局事件（静态页“路由表与启动”一节的监听器）：点击、按键、滚动、窗口大小变化，以及 j/k 选中框的找回
import { kbxChord, kbxDialogOpen, kbxHelp, kbxKey, kbxReapply, kbxReset, kbxVisible, KBX } from './kbx'
import { openNav, setMenu, setTheme, toggleGroup, treeFade, ui } from './ui'

// 导航树里的方向键：上下移动、Home/End 到两头，右键展开分组，左键收起分组或回到所在的分组
function treeKeys(e: KeyboardEvent): void {
  const items = Array.from(document.querySelectorAll<HTMLElement>('#tree .t-item')).filter((el) => el.offsetParent !== null && !el.closest('.t-group.collapsed > .t-kids'))
  const i = items.indexOf(document.activeElement as HTMLElement)
  if (i < 0) return
  const el = items[i]
  const go = (n: number) => { const t = items[Math.max(0, Math.min(items.length - 1, n))]; if (t) { e.preventDefault(); t.focus() } }
  if (e.key === 'ArrowDown') go(i + 1)
  else if (e.key === 'ArrowUp') go(i - 1)
  else if (e.key === 'Home') go(0)
  else if (e.key === 'End') go(items.length - 1)
  else if (e.key === 'ArrowRight' && el.dataset.toggle) { e.preventDefault(); if (el.getAttribute('aria-expanded') === 'false') toggleGroup(el.dataset.toggle); else go(i + 1) }
  else if (e.key === 'ArrowLeft') {
    e.preventDefault()
    if (el.dataset.toggle && el.getAttribute('aria-expanded') === 'true') toggleGroup(el.dataset.toggle)
    else { const parent = el.closest('.t-kids'); if (parent && parent.parentElement) parent.parentElement.querySelector<HTMLElement>('.t-toggle')?.focus() }
  }
}

function onClick(e: MouseEvent): void {
  const t = e.target
  if (!(t instanceof Element)) return
  // “跳到主要内容”只移动焦点，不改 hash（否则会被当成路由）
  if (t.closest('.skip')) { e.preventDefault(); document.getElementById('main')?.focus(); return }
  if (t.closest('#kx-help-btn')) { kbxHelp(); return }
  const tg = t.closest<HTMLElement>('[data-toggle]')
  if (tg) { toggleGroup(tg.dataset.toggle || ''); return }
  const th = t.closest<HTMLElement>('[data-theme-set]')
  if (th) { setTheme(th.dataset.themeSet === 'dark' ? 'dark' : 'light'); return }
  // 复制按钮（CopyBtn、CopyButton）和重试按钮（页面调用 requestRetry）自己处理点击；这里照静态页的顺序在它们上面停下，不收起菜单
  if (t.closest('[data-copy]') || t.closest('[data-act="retry"]')) return
  if (t.closest('#new-btn')) { setMenu(!ui.menuOpen); return }
  if (ui.menuOpen && (!t.closest('#new-menu') || t.closest('.menu-item'))) setMenu(false)
  if (t.closest('#menu-btn')) { openNav(!document.body.classList.contains('nav-open')); return }
  if (t.closest('#scrim')) openNav(false, { returnFocus: true })
}

function onKeydown(e: KeyboardEvent): void {
  if (e.key === 'Escape') {
    // 对话框自己处理 Esc，关闭后焦点回到打开它的元素
    if (kbxDialogOpen()) return
    if (KBX.g) { kbxChord(false); return }
    if (ui.menuOpen) { setMenu(false, true); return }
    if (document.body.classList.contains('nav-open')) { openNav(false, { returnFocus: true }); return }
    if (KBX.sel) kbxReset()
    return
  }
  if (kbxDialogOpen()) return
  if (ui.menuOpen && (e.key === 'ArrowDown' || e.key === 'ArrowUp')) {
    const items = Array.from(document.querySelectorAll<HTMLElement>('#new-menu .menu-item')), i = items.indexOf(document.activeElement as HTMLElement)
    e.preventDefault()
    items[(i + (e.key === 'ArrowDown' ? 1 : -1) + items.length) % items.length].focus()
    return
  }
  if (e.target instanceof Element && e.target.closest('#tree')) { treeKeys(e); if (e.defaultPrevented) return }
  kbxKey(e)
}

const onScroll = (): void => { ui.scrolled = window.scrollY > 4 }
// 视口变宽、不再是抽屉时收起抽屉状态，主区恢复可操作
const drawerMq = matchMedia('(max-width: 859px)')
const onDrawerMq = (e: MediaQueryListEvent): void => { if (!e.matches && document.body.classList.contains('nav-open')) openNav(false, { focus: false }) }

// 在 App 挂载后调用，返回卸载用的清理函数
export function installShellEvents(view: HTMLElement): () => void {
  document.addEventListener('click', onClick)
  document.addEventListener('keydown', onKeydown)
  window.addEventListener('scroll', onScroll, { passive: true })
  window.addEventListener('resize', treeFade, { passive: true })
  drawerMq.addEventListener('change', onDrawerMq)
  // 页面重新渲染后，把 j/k 选中的行放回原处（Vue 改行的 class 时也会冲掉选中框，所以 class 的变化也要看）。
  // 选中的行还在、只是 class 被 Vue 整个换掉时，在这里马上加回 kx-sel：静态页用 classList 切换类名，选中框从不消失，
  // 页面自己的观察器（比如执行记录里“选中的行变了就换摘要”）排在这个观察器后面，看到的选中行不会忽有忽无
  const mo = new MutationObserver(() => {
    if (!KBX.sel) return
    if (KBX.sel.isConnected && !KBX.sel.classList.contains('kx-sel') && kbxVisible(KBX.sel)) KBX.sel.classList.add('kx-sel')
    requestAnimationFrame(kbxReapply)
  })
  mo.observe(view, { childList: true, subtree: true, attributes: true, attributeFilter: ['class'] })
  return () => {
    document.removeEventListener('click', onClick)
    document.removeEventListener('keydown', onKeydown)
    window.removeEventListener('scroll', onScroll)
    window.removeEventListener('resize', treeFade)
    drawerMq.removeEventListener('change', onDrawerMq)
    mo.disconnect()
  }
}
