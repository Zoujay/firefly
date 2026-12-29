<script setup lang="ts">
// 阶段与任务这一块（静态页的 stagesHtml）：阶段卡片、任务链、任务和插件配置，最后是“添加阶段”。
// 页面重画这一块（增删、移动阶段、任务链和任务，换插件类型，换触发来源，套用模板，清空草稿）时整块重新创建；
// 按钮的点击由页面按 data-act 处理。和静态页拼 HTML 一样，结构和输入框的值按创建时的表单画（stages 是那一刻的副本），
// 之后只有错误、aria-invalid 和计数跟着表单更新
import Icon from '../../components/Icon.vue'
import CountSpan from './CountSpan.vue'
import { usePnx } from './ctx'
import { vInitAttr } from './html'
import JobItem from './JobItem.vue'
import { chainLetter, type PnxStage } from './pnx'
import ToolBtn from './ToolBtn.vue'

const { F, errOf, inv } = usePnx()
const stages: PnxStage[] = JSON.parse(JSON.stringify(F.stages))
</script>

<template>
  <template v-for="(s, si) in stages" :key="s.key">
    <div v-if="si" class="stage-join" aria-hidden="true">
      <span>上一阶段全部成功后</span>
    </div>
    <div class="stage-card">
      <div class="stage-top">
        <div class="stage-no">阶段 {{ si + 1 }}</div>
        <div class="field" style="flex:1">
          <label class="sr" :for="`f-s${si}`">阶段 {{ si + 1 }} 的名称</label>
          <input
            class="inp mono"
            :id="`f-s${si}`"
            :data-f="`s.${si}.name`"
            v-init-attr:value="s.name"
            placeholder="阶段名称，10–64 个字符"
            autocomplete="off"
            spellcheck="false"
            :aria-invalid="inv(`s.${si}.name`)"
          >
          <div class="field-foot">
            <span class="err" :data-err="`s.${si}.name`">{{ errOf(`s.${si}.name`) }}</span>
            <CountSpan :k="`s.${si}.name`" />
          </div>
        </div>
        <div class="tools">
          <ToolBtn act="stage-up" icon="up" label="上移阶段" :dis="si === 0" :si="si" />
          <ToolBtn act="stage-down" icon="down" label="下移阶段" :dis="si === stages.length - 1" :si="si" />
          <ToolBtn
            act="stage-del"
            icon="trash"
            :label="stages.length === 1 ? '至少要有一个阶段' : '删除阶段'"
            :dis="stages.length === 1"
            :si="si"
          />
        </div>
      </div>
      <div v-for="(c, ci) in s.chains" :key="ci" class="chain">
        <div class="chain-head">
          <span class="chain-tag">任务链 {{ chainLetter(ci) }}</span>
          <span>{{ (s.chains.length > 1 ? '和其他任务链并行；' : '') + '链内任务依次执行' }}</span>
          <span class="spacer"></span>
          <button
            v-if="s.chains.length > 1"
            type="button"
            class="btn sm ghost"
            data-act="chain-del"
            :data-si="si"
            :data-ci="ci"
          ><Icon name="trash" />删除这条链</button>
        </div>
        <ol class="jobs">
          <JobItem v-for="(j, ji) in c" :key="j.key" :si="si" :ci="ci" :ji="ji" :j="j" :chain="c" :stage="s" />
        </ol>
        <button
          type="button"
          class="btn sm ghost"
          style="margin-top:8px"
          data-act="job-add"
          :data-si="si"
          :data-ci="ci"
        ><Icon name="plus" />在链尾添加任务</button>
      </div>
      <button type="button" class="btn sm" style="margin-top:12px" data-act="chain-add" :data-si="si"><Icon name="plus" />添加并行任务链</button>
    </div>
  </template>
  <button type="button" class="btn" style="margin-top:16px" data-act="stage-add"><Icon name="plus" />添加阶段</button>
</template>
