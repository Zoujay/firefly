<script setup lang="ts">
// 一个任务（静态页的 jobHtml）：名称、插件类型、上移下移删除，下面是 TEXT 的文本或 VOLCANO_DEPLOY 的部署配置。
// 字段路径 k 是 j.<阶段>.<链>.<任务>，输入框的 id 前缀是 f-j<阶段>-<链>-<任务>。j、chain、stage 是阶段这一块创建时的副本
import { computed } from 'vue'
import CountSpan from './CountSpan.vue'
import { usePnx } from './ctx'
import DeployFields from './DeployFields.vue'
import { vInitAttr } from './html'
import type { PnxJob, PnxStage } from './pnx'
import ToolBtn from './ToolBtn.vue'

const props = defineProps<{ si: number; ci: number; ji: number; j: PnxJob; chain: PnxJob[]; stage: PnxStage }>()
const { F, errOf, inv } = usePnx()
const k = computed(() => `j.${props.si}.${props.ci}.${props.ji}`)
const id = computed(() => `f-j${props.si}-${props.ci}-${props.ji}`)
const isD = computed(() => props.j.pluginType === 'VOLCANO_DEPLOY')
// 只有制品库来源的流水线能用部署任务（换触发来源时阶段这一块会重画，这里在创建时取一次）
const can = F.triggerOrigin === 'ARTIFACT'
// 这个阶段只剩这一个任务时不能删
const only = computed(() => props.chain.length === 1 && props.stage.chains.length === 1)
</script>

<template>
  <li class="job">
    <div class="job-top">
      <label class="sr" :for="`${id}-name`">任务名称</label>
      <input
        class="inp sm mono"
        :id="`${id}-name`"
        :data-f="`${k}.name`"
        v-init-attr:value="j.name"
        placeholder="任务名称，10–64 个字符"
        autocomplete="off"
        spellcheck="false"
        :aria-invalid="inv(`${k}.name`)"
      >
      <div class="seg sm" role="radiogroup" aria-label="插件类型">
        <label class="seg-opt"><input type="radio" :name="`${id}-pt`" value="TEXT" :data-pt="k" :checked="!isD">TEXT</label>
        <label class="seg-opt" :title="can ? '把本次选中的制品部署到一台 ECS' : '需要触发来源为制品库'"><input type="radio" :name="`${id}-pt`" value="VOLCANO_DEPLOY" :data-pt="k" :checked="isD" :disabled="!can && !isD">VOLCANO_DEPLOY</label>
      </div>
      <div class="tools">
        <ToolBtn act="job-up" icon="up" label="上移任务" :dis="ji === 0" :si="si" :ci="ci" :ji="ji" />
        <ToolBtn act="job-down" icon="down" label="下移任务" :dis="ji === chain.length - 1" :si="si" :ci="ci" :ji="ji" />
        <ToolBtn
          act="job-del"
          icon="x"
          :label="only ? '每个阶段至少要有一个任务' : '删除任务'"
          :dis="only"
          :si="si"
          :ci="ci"
          :ji="ji"
        />
      </div>
    </div>
    <div class="field-foot" style="margin-top:6px">
      <span class="err" :data-err="`${k}.name`">{{ errOf(`${k}.name`) }}</span>
      <CountSpan :k="`${k}.name`" />
    </div>
    <div class="err job-err" :data-err="`${k}.type`">{{ errOf(`${k}.type`) }}</div>
    <div class="job-body">
      <DeployFields v-if="isD" :k="k" :id="id" :j="j" />
      <div v-else class="field">
        <label class="lbl" :for="`${id}-text`">文本 <code>pluginRaw.text</code></label>
        <input
          class="inp"
          :id="`${id}-text`"
          :data-f="`${k}.text`"
          v-init-attr:value="j.text"
          placeholder="执行时打印到日志里的一句话"
          autocomplete="off"
          :aria-invalid="inv(`${k}.text`)"
        >
        <div class="field-foot">
          <span class="err" :data-err="`${k}.text`">{{ errOf(`${k}.text`) }}</span>
          <CountSpan :k="`${k}.text`" />
        </div>
        <p class="help">TEXT 插件只打印这句话，并且总是成功。</p>
      </div>
    </div>
  </li>
</template>
