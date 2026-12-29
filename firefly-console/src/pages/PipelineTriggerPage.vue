<script setup lang="ts">
// 触发流水线（静态页的 pageTrigger）：触发页只针对一条流水线，从流水线列表某一行的“触发”或其他带 ?pipeline= 的链接进来；
// 没带编号的入口已经在路由里转回了列表，编号对不上时显示 404。?artifact= 只在打开页面时读一次，用来预选制品
import ApiTag from '../components/ApiTag.vue'
import Icon from '../components/Icon.vue'
import NotFoundView from '../components/NotFoundView.vue'
import PageActions from '../components/PageActions.vue'
import { CORS_NOTE } from '../mock/constants'
import { pipelineById, repoById } from '../mock/derived'
import { apiRef, useQuery, usePage } from '../shell/page'
import TriggerDetail from './trigger/TriggerDetail.vue'

const q = useQuery().value
const want = q.get('pipeline') || ''
const wantArt = q.get('artifact')
const p = pipelineById(want)
const repo = p && p.triggerOrigin === 'ARTIFACT' ? repoById(p.originInfo.repositoryId) : undefined
usePage(() => (p
  ? {
      title: `触发 ${p.name}`, nav: 'pipeline-trigger', crumbs: [['流水线', '#/pipelines'], [p.name, `#/builds?pipeline=${p.id}`], ['触发']],
      api: {
        level: 'yes', title: '触发流水线',
        uses: [
          [apiRef('GET', '/pipeline?uuid={uuid}'), '取得数字 pipelineId 和 triggerOrigin'],
          [apiRef('GET', '/api/pipelines/{pipelineId}/selectable-artifacts'), '可选制品，page 从 1 开始，size 最大 100'],
          [apiRef('POST', '/manual_trigger/pipeline'), '触发，响应体是新执行的编号'],
        ],
        missing: [
          '没有流水线列表接口：只能从控制台自己记下的流水线列表带着编号进来，页面需要的数字 pipelineId 要先用 GET /pipeline?uuid= 查到',
          '请求要带上不会被使用的 triggerModel、triggerMatch，以及新的 64 位 uuid',
          '触发之后没有通用的状态接口，只有含部署任务的执行能通过 deployments 跟进',
          '没有触发历史',
          CORS_NOTE,
        ],
      },
    }
  : { title: '找不到页面', nav: 'pipeline-trigger', crumbs: [['流水线', '#/pipelines'], ['找不到流水线']] }))
</script>

<template>
  <template v-if="p">
    <PageActions>
      <a class="btn ghost" :href="`#/builds?pipeline=${p.id}`">
        <Icon name="history" />
        <span class="lbl-t">执行记录</span>
      </a>
    </PageActions>
    <header class="ph">
      <div class="ph-eyebrow">触发流水线 · <span class="id">#{{ p.id }}</span></div>
      <h1 class="ph-title">{{ p.name }} <ApiTag m="POST" path="/manual_trigger/pipeline" /></h1>
      <p v-if="p.triggerOrigin === 'ARTIFACT'" class="ph-lede">
        <template v-if="repo">从 <b class="mono">{{ repo.name }}</b> 里挑一个这次要部署的制品，确认后开始执行。制品存在哪里、校验值是多少，都由服务端决定。</template>
        <template v-else>这条流水线的制品库已经被删除，不能再触发。</template>
      </p>
      <p v-else-if="p.triggerOrigin === 'GITHUB'" class="ph-lede">这条流水线由 GitHub 触发。在这里手动触发一次不需要任何输入，确认后开始执行。</p>
      <p v-else class="ph-lede">这条流水线来自旧版 Volcano 来源，手动触发不需要任何输入，确认后开始执行。</p>
    </header>
    <TriggerDetail :p="p" :want-art="wantArt" />
  </template>
  <NotFoundView
    v-else
    :path="`/pipelines/trigger?pipeline=${want}`"
    nav="pipeline-trigger"
    :back="['回到流水线列表', '#/pipelines']"
    :crumbs="[['流水线', '#/pipelines'], ['找不到流水线']]"
  >没有编号为 <span class="mono">#{{ want }}</span> 的流水线，用这个编号触发会得到 404（Pipeline was not found）。回到流水线列表，点要触发的那一条的“触发”。</NotFoundView>
</template>
