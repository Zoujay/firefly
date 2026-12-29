<script setup lang="ts">
// 选中阶段时的检查器：阶段名称、它什么时候开始，以及前移、后移和删除（点击由页面按 data-act 处理）。
// 字段路径是 s.<阶段>.name，输入框的 id 是 f-s<阶段>：规则清单的“去修改”、提交时的定位都按它找输入框
import Icon from '../../components/Icon.vue'
import CountSpan from './CountSpan.vue'
import { usePnx } from './ctx'
import { vInitAttr } from './html'
import type { PnxStage } from './pnx'

const props = defineProps<{ si: number; s: PnxStage }>()
const { F, errOf, inv } = usePnx()
// 检查器在结构变化时整块重新创建，这些在创建时取一次
const total = F.stages.length
const jobs = props.s.chains.flat().length
</script>

<template>
  <div class="pe-insp" role="region" :aria-label="`阶段 ${si + 1} 的设置`">
    <div class="pe-insp-h">
      <h3 class="pe-insp-k">阶段 {{ si + 1 }}</h3>
      <span class="pe-insp-m">{{ s.chains.length }} 条任务链 · {{ jobs }} 个任务 · {{ si ? '上一阶段全部成功后开始' : '流水线触发后最先执行' }}</span>
    </div>
    <div class="field">
      <label class="lbl" :for="`f-s${si}`">阶段名称 <code>name</code></label>
      <input
        class="inp mono"
        :id="`f-s${si}`"
        :data-f="`s.${si}.name`"
        v-init-attr:value="s.name"
        placeholder="10–64 个字符，例如 deploy-to-ecs"
        autocomplete="off"
        spellcheck="false"
        :aria-invalid="inv(`s.${si}.name`)"
      >
      <div class="field-foot">
        <span class="err" :data-err="`s.${si}.name`">{{ errOf(`s.${si}.name`) }}</span>
        <CountSpan :k="`s.${si}.name`" />
      </div>
    </div>
    <div class="pe-insp-acts">
      <button type="button" class="btn sm" data-act="stage-up" :data-si="si" :disabled="si === 0" title="和前一个阶段交换顺序">
        <Icon name="chevL" />前移
      </button>
      <button type="button" class="btn sm" data-act="stage-down" :data-si="si" :disabled="si === total - 1" title="和后一个阶段交换顺序">
        后移<Icon name="chevR" />
      </button>
      <span class="spacer"></span>
      <button
        type="button"
        class="btn sm danger"
        data-act="stage-del"
        :data-si="si"
        :disabled="total === 1"
        :title="total === 1 ? '至少要有一个阶段' : `删除这个阶段和里面的 ${jobs} 个任务`"
      >
        <Icon name="trash" />删除阶段
      </button>
    </div>
  </div>
</template>
