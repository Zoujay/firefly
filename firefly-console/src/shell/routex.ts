// 路由辅助（静态页“精修：外壳、概览、流水线”一节开头）：上一个和当前的地址、地址的规范化

// prev/cur：上一个和当前的 hash（触发页用来说明预选的制品从哪来）。每次导航后由路由更新，页面在 setup 里读到的已经是新的
export const ROUTEX = { prev: '', cur: '' }
// 把 #pipelines、#/pipelines/、#//builds 这类写法规范成 #/pipelines；已经规范时返回 null
export function routexCanon(hash: string): string | null {
  const s = String(hash || '').replace(/^#/, '')
  if (!s) return null
  const qi = s.indexOf('?')
  const path = qi >= 0 ? s.slice(0, qi) : s, qs = qi >= 0 ? s.slice(qi) : ''
  let p = ('/' + path).replace(/\/{2,}/g, '/')
  if (p.length > 1) p = p.replace(/\/+$/, '')
  const out = '#' + p + qs
  return out === '#' + s ? null : out
}
