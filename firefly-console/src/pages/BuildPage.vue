<script setup lang="ts">
// 执行状态（静态页的 pageBuild）：一次执行的状态、轮次、阶段与任务，选中任务的部署记录、输出和部署脚本。
// 这里登记页面信息和刷新、处理编号对不上的情况；正文在 build-status/BuildView.vue
import { nextTick, ref } from 'vue'
import NotFoundView from '../components/NotFoundView.vue'
import { CORS_NOTE } from '../mock/constants'
import { buildById, deployJobsOf, pipelineById } from '../mock/derived'
import type { Pipeline } from '../mock/types'
import { focusMemo, focusRestore } from '../shell/focusMemo'
import { apiRef, usePage, usePageRefresh } from '../shell/page'
import BuildView from './build-status/BuildView.vue'

const props = defineProps<{ id: string }>()
// 和静态页一样，打开页面时按编号找一次执行
const b = buildById(props.id)
const p = b ? (pipelineById(b.pipelineId) as Pipeline) : undefined
const hasDeploy = !!p && deployJobsOf(p).length > 0
usePage(() => (b
  ? { title: `执行 #${b.id}`, nav: 'build-status', crumbs: [['流水线', '#/pipelines'], ['执行记录', '#/builds'], [`#${b.id}`]], wide: true,
    api: !hasDeploy
      ? { level: 'no', title: '执行状态', uses: [[apiRef('GET', '/pipeline?uuid={uuid}'), '只有结构：阶段顺序、任务链和任务']], missing: ['GET /pipeline-builds/{id}/deployments 对没有部署任务的执行返回 404 VOLCANO_DEPLOYMENT_NOT_FOUND：这次执行的状态、轮次和触发信息都读不到', '没有接口返回阶段、任务的状态与轮次，TEXT 任务完全没有状态和日志', 'GitHub 触发的分支和提交存在 github_trigger 表里，没有接口返回', '这一页的状态、轮次、时间和触发信息都是演示数据', '可以新增 GET /pipeline-builds/{id}，返回 pipelineId、状态、轮次和每个阶段、任务的状态'] }
      : { level: 'partial', title: '执行状态', uses: [[apiRef('GET', '/pipeline?uuid={uuid}'), '结构：阶段顺序、任务链和任务；部署脚本 pluginRaw.deployScript 也在这里，明文返回'], [apiRef('GET', '/pipeline-builds/{pipelineBuildID}/deployments'), '执行状态、轮次、制品快照和每一轮的部署记录（只限含部署任务的执行）'], [apiRef('GET', '/api/artifacts/repositories/{repositoryId}/artifacts/{artifactName}', 9998), '和快照对比 sha256 与大小，看 SNAPSHOT 有没有被重新上传'], [apiRef('POST', '/pipeline-builds/{pipelineBuildID}/retry'), '重试，只接受 FAILURE；其余 409，之前的部署记录没结束时 500']], missing: ['没有接口返回阶段、任务和插件的状态与轮次，TEXT 任务完全没有状态', '没有从执行编号反查流水线的接口，deployments 响应里也没有 pipelineId', '除了部署的 dispatchStartedAt 和 finishedAt，没有任何开始或结束时间', '部署输出要等命令结束才返回，脚本自己的输出只回传最后 8 KiB（整体不超过 16 KiB），没有实时日志', '可以新增 GET /pipeline-builds/{id}，返回 pipelineId、状态、轮次和每个阶段、任务的状态', CORS_NOTE] } }
  : { title: '找不到页面', nav: '', crumbs: [['找不到页面']] }))

// 只看这次执行（静态页的 watch: (bid) => bid === b.id），没有 update：这次执行变化（模拟执行走了一步、确认重试、
// 部署刚刚超过 timeoutSeconds）时外壳原地重画整页（renderInstant，静态页的 render({ instant: true, keep: true, focus: false })），
// 点任务、“查看部署输出”换了任务时页面自己也这样重画。静态页这时重新执行页面函数、用 innerHTML 重写整个页面：这里同样换一个新的 BuildView，
// 页面状态按这一刻重新整理，计时、日志查看器、复制按钮、展开的说明都是新的，选中的文字、日志里的滚动位置也随之没了；
// 焦点按静态页的办法放回去（shell/focusMemo.ts）。面包屑、顶栏按钮、h1、窗口的滚动位置和导航树由外壳处理
const draws = ref(0)
if (b) {
  usePageRefresh({
    watch: (bid) => bid === b.id,
    rerender: () => {
      const view = document.getElementById('view')
      const memo = focusMemo(view)
      draws.value += 1
      void nextTick(() => focusRestore(view, memo))
    },
  })
}
</script>

<template>
  <BuildView v-if="b && p" :key="draws" :b="b" :p="p" />
  <NotFoundView v-else :path="`/builds/${id}`">没有编号为 <span class="mono">#{{ id }}</span> 的执行。真实的后端对 <code>GET /pipeline-builds/{{ id }}/deployments</code> 会返回 404 <code>VOLCANO_DEPLOYMENT_NOT_FOUND</code>：执行不存在、或者执行里没有部署任务时都是这个错误码，控制台分不清是哪一种。</NotFoundView>
</template>
