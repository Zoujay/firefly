<script setup lang="ts">
// 执行状态（静态页的 pageBuild）：一次执行的状态、轮次、阶段与任务，选中任务的部署记录、输出和部署脚本。
// 这里登记页面信息、读数据和轮询、处理编号对不上和读不到的情况；正文在 build-status/BuildView.vue
import { nextTick, provide, ref, shallowRef } from 'vue'
import { attempt, ID_RE, isNotFound } from '../api/http'
import NotFoundView from '../components/NotFoundView.vue'
import ServiceErrorView from '../components/ServiceErrorView.vue'
import { focusMemo, focusRestore } from '../shell/focusMemo'
import { apiRef, usePage, usePageRefresh, usePageSignal, type ApiAnnotation } from '../shell/page'
import { useOverdueRefresh, usePoll } from '../shell/poll'
import BuildView from './build-status/BuildView.vue'
import { BUILD_POLL, buildPollMs, buildSig, createDriftMemo, loadBuild, type BuildData } from './build-status/data'

const props = defineProps<{ id: string }>()
// 链接里的编号不符合 ID_RE（比如 #/builds/abc）：不发请求，直接是“找不到页面”
const valid = ID_RE.test(props.id)
const id = Number(props.id)

// 接口标注：页面上显示的都来自后端；missing 里是接口本身的限制
const API: ApiAnnotation = {
  level: 'yes', title: '执行状态',
  uses: [
    [apiRef('GET', '/pipeline-builds/{id}'), '状态、轮次、时间、触发信息、每个阶段和任务、每一轮的部署记录'],
    [apiRef('GET', '/api/pipelines/{pipelineId}'), '结构和插件配置，部署脚本明文返回'],
    [apiRef('GET', '/api/artifacts/repositories/{repositoryId}/artifacts/{artifactName}', 9998), '和快照对比 sha256 与大小，看 SNAPSHOT 有没有被重新上传'],
    [apiRef('POST', '/pipeline-builds/{pipelineBuildID}/retry'), '重试，只接受 FAILURE；其余 409，之前的部署记录没结束时 500'],
    [apiRef('GET', '/pipeline-builds/{pipelineBuildID}/deployments'), '查看完整的 deployments 响应'],
  ],
  missing: ['部署输出要等命令结束才返回，脚本自己的输出只回传最后 8 KiB（整体不超过 16 KiB），没有实时日志', 'TEXT 任务没有输出', '重试会覆盖上一轮阶段和任务的状态，只有部署记录保留每一轮', '页面每 3 秒轮询一次（执行结束后每 30 秒）'],
}
// 页面信息只用到链接里的编号，读数据的时候就是这一份；读不到时 NotFoundView 或 ServiceErrorView 盖住它
// （ServiceErrorView 的导航树和面包屑同这里，最后一级换成“读不到数据”）
usePage(() => (valid
  ? { title: `执行 #${id}`, nav: 'build-status', crumbs: [['流水线', '#/pipelines'], ['执行记录', '#/builds'], [`#${id}`]], wide: true, api: API }
  : { title: '找不到页面', nav: '', crumbs: [['找不到页面']] }))

// 首屏：执行、流水线和 SNAPSHOT 对比一起读（对比最多等 4 秒）；离开页面时 signal 中止这些请求。
// driftMemo 记着这次打开页面时 SNAPSHOT 对比的结论，轮询接着用（读不到时沿用它，见 build-status/data.ts）
const signal = usePageSignal()
const driftMemo = createDriftMemo()
const r = valid ? await attempt(() => loadBuild(id, driftMemo, { signal })) : null
// 页面这一刻的数据：轮询读到新的数据时换掉（apply），随后整页重画
const data = shallowRef<BuildData | null>(r && r.ok ? r.value : null)
// 没有这次执行（编号不合规则，或者 404 PIPELINE_BUILD_NOT_FOUND）；其余的错误是读不到数据
const notFound = !r || (!r.ok && isNotFound(r.error, 'PIPELINE_BUILD_NOT_FOUND'))
const failed = r && !r.ok && !notFound ? r.error : null

// 只看这次执行（静态页的 watch: (bid) => bid === b.id），没有 update：轮询读到的数据变了、部署刚刚超过 timeoutSeconds、
// 确认重试之后重新读到了新的数据时，外壳原地重画整页（renderInstant，静态页的 render({ instant: true, keep: true, focus: false })），
// 点任务、“查看部署输出”换了任务时页面自己也这样重画。静态页这时重新执行页面函数、用 innerHTML 重写整个页面：这里同样换一个新的
// BuildView，页面状态按这一刻重新整理，计时、日志查看器、复制按钮、展开的说明都是新的，选中的文字、日志里的滚动位置也随之没了；
// 焦点按静态页的办法放回去（shell/focusMemo.ts）。面包屑、顶栏按钮、h1、窗口的滚动位置和导航树由外壳处理
const draws = ref(0)
// 读到数据、页面还在（signal 没有中止）时才登记轮询和刷新：离开页面时 setup 还在等数据，之后照样会接着执行到这里
if (r && r.ok && !signal.aborted) {
  // 执行还没有结论、或者有部署正在下发和运行时每 3 秒读一次，否则每 30 秒；重试之后 reload 马上读
  const poll = usePoll<BuildData>({
    service: 'pipeline',
    initial: r.value,
    fetch: (s) => loadBuild(id, driftMemo, { signal: s }),
    interval: buildPollMs,
    sig: buildSig,
    apply: (d) => { data.value = d },
  })
  provide(BUILD_POLL, { nextAt: poll.nextAt, failures: poll.failures })
  usePageRefresh({
    watch: (bid) => bid === id,
    reload: poll.reload,
    rerender: () => {
      const view = document.getElementById('view')
      const memo = focusMemo(view)
      draws.value += 1
      void nextTick(() => focusRestore(view, memo))
    },
  })
  useOverdueRefresh(() => data.value?.build.deployments ?? [])
}
</script>

<template>
  <BuildView v-if="data" :key="draws" :b="data.build" :p="data.pipeline" :drift="data.drift" />
  <NotFoundView v-else-if="notFound" :path="`/builds/${props.id}`">没有编号为 <span class="mono">#{{ props.id }}</span> 的执行（PIPELINE_BUILD_NOT_FOUND）。</NotFoundView>
  <ServiceErrorView v-else-if="failed" :error="failed" nav="build-status" :crumbs="[['流水线', '#/pipelines'], ['执行记录', '#/builds'], ['读不到数据']]" />
</template>
