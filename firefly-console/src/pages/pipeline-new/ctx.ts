// 新建流水线页面传给子组件的东西（provide / inject）：草稿和表单、最近一次 sync 的结果、
// 字段的错误、aria-invalid 和计数、各块重画的次数，以及从制品库页面带过来的提示
import { inject, type InjectionKey, type ShallowRef } from 'vue'
import type { CreatePipelineRequest } from '../../api/pipeline'
import type { Errors, PnxDraft, PnxForm, PnxRule } from './pnx'

// 最近一次 sync（静态页的 sync()）算出来的：校验结果、请求体、规则清单
export interface Synced {
  E: Errors
  body: CreatePipelineRequest
  rules: PnxRule[]
}
// 链接里带了 ?repository= 时显示在制品库下拉框下面的说明：找到了库，或者库不存在
export type LinkNote = { found: true; name: string; type: string } | { found: false; key: string }
// 各块重画的次数：静态页用 innerHTML 重画的地方，这里换一个 key 让 Vue 整块重新创建（焦点、动画和滚动位置都和静态页一样）
export interface PnxGen {
  tpls: number
  trig: number
  stages: number
  chips: number
  sync: number
}
interface PnxCtx {
  D: PnxDraft
  F: PnxForm
  synced: ShallowRef<Synced>
  gen: PnxGen
  linkNote: LinkNote | null
  // 字段下面显示的错误：碰过这个字段、点过提交，或者是插件类型不允许（.type）时才显示
  errOf: (k: string) => string
  // 输入框的 aria-invalid：错误显示出来时是 "true"，否则不写这个属性
  inv: (k: string) => 'true' | undefined
  // 字段的计数和是否超出
  countOf: (k: string) => { text: string; over: boolean }
}
export const PNX_CTX: InjectionKey<PnxCtx> = Symbol('pnx')
export function usePnx(): PnxCtx {
  const c = inject(PNX_CTX)
  if (!c) throw new Error('PNX_CTX is not provided')
  return c
}
