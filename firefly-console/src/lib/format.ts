// 时间、时长、大小这些格式化工具，名字和行为都和静态页的“基础工具”一致

// 演示时钟：页面里的“现在”固定在 2026-12-17 15:18（UTC+8），再加上打开页面后真实经过的时间
export const MOCK_NOW = Date.parse('2026-12-17T07:18:00Z')
export const T0 = performance.now()
export const nowMs = (): number => MOCK_NOW + (performance.now() - T0)
export const nowIso = (): string => new Date(nowMs()).toISOString()
const TZ = 8 * 3600e3
export const pad = (n: number | string): string => String(n).padStart(2, '0')

interface TimeParts {
  y: number
  M: number
  d: number
  h: string
  m: string
  s: string
}
export function tparts(iso: string): TimeParts {
  const d = new Date(Date.parse(iso) + TZ)
  return { y: d.getUTCFullYear(), M: d.getUTCMonth() + 1, d: d.getUTCDate(), h: pad(d.getUTCHours()), m: pad(d.getUTCMinutes()), s: pad(d.getUTCSeconds()) }
}
export function fmtTime(iso: string | null | undefined, withSec?: boolean): string {
  if (!iso) return '—'
  const p = tparts(iso)
  return `${p.y}-${pad(p.M)}-${pad(p.d)} ${p.h}:${p.m}${withSec ? ':' + p.s : ''}`
}
export function dayDiff(iso: string): number {
  const p = tparts(iso), n = tparts(new Date(MOCK_NOW).toISOString())
  return Math.round((Date.UTC(n.y, n.M - 1, n.d) - Date.UTC(p.y, p.M - 1, p.d)) / 864e5)
}
export function fmtDay(iso: string | null | undefined): string {
  if (!iso) return '—'
  const p = tparts(iso), dd = dayDiff(iso), t = `${p.h}:${p.m}`
  if (dd === 0) return `今天 ${t}`
  if (dd === 1) return `昨天 ${t}`
  return `${pad(p.M)}-${pad(p.d)} ${t}`
}
export function rel(iso: string): string {
  const diff = (nowMs() - Date.parse(iso)) / 1000
  if (diff < 50) return '刚刚'
  if (diff < 3600) return `${Math.max(1, Math.round(diff / 60))} 分钟前`
  if (diff < 86400) return `${Math.round(diff / 3600)} 小时前`
  return `${Math.round(diff / 86400)} 天前`
}
export function fmtDur(sec: number): string {
  sec = Math.max(0, Math.round(sec))
  if (sec < 60) return `${sec} 秒`
  const h = Math.floor(sec / 3600), m = Math.floor((sec % 3600) / 60), s = sec % 60
  if (h) return `${h} 小时 ${m} 分`
  return s ? `${m} 分 ${s} 秒` : `${m} 分钟`
}
// 数字和单位之间用不换行空格，免得“46.2”和“MiB”被折到两行
export function fmtSize(b: number): string {
  if (b >= 1024 ** 3) return (b / 1024 ** 3).toFixed(2) + '\u00a0GiB'
  if (b >= 1024 ** 2) return (b / 1024 ** 2).toFixed(1) + '\u00a0MiB'
  if (b >= 1024) return (b / 1024).toFixed(1) + '\u00a0KiB'
  return b + '\u00a0B'
}
export const fmtInt = (n: number | string): string => Number(n).toLocaleString('en-US')
export const shortSha = (s: string | null | undefined): string => (s ? `${s.slice(0, 8)}…${s.slice(-6)}` : '—')
export const utcStamp = (iso: string): string => iso.replace(/[-:T]/g, '').slice(0, 14)
export const addSec = (iso: string, s: number): string => new Date(Date.parse(iso) + s * 1000).toISOString().replace('.000Z', 'Z')
export const bytesOf = (s: string): number => new TextEncoder().encode(s).length
