// 执行状态页自己的、跨导航保留的状态（静态页的 UI.build 和 LOG_PREF）
import { reactive } from 'vue'

// 页面状态按执行记住：选中的任务、展开的部署记录、展开的说明
export interface BuildUi {
  // 选中的任务：任务配置的 jobId（= GET /pipeline-builds/{id} 里 stages[].chains[][].jobId）；执行里一个任务也没有时为 null
  job: number | null
  // 部署记录的展开状态，键是“jobId:轮次”；没有记下的按“当前这一轮展开、旧的收起”
  open: Record<string, boolean>
  // open 记下时执行所在的轮次：执行进入新的一轮之后重新收起
  openAtt: number
  // 展开的说明（details 的 data-det：stuck、exit）
  det: Record<string, boolean>
}
export const BUILD_UI = reactive<Record<number, BuildUi>>({})

// 部署输出和部署脚本查看器的选择：工具条上的按钮只改那一块，选择记在这里，页面下次重画、下次打开时沿用
export const LOG_PREF = { wrap: true, full: false }
