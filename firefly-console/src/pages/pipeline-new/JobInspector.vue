<script setup lang="ts">
// 选中任务时的检查器：任务名称，插件（还没有插件时是插件选择，选好后是插件的配置），以及前移、后移和删除
// （点击由页面按 data-act 处理）。字段路径是 j.<阶段>.<链>.<任务>.<字段>，输入框的 id 前缀是 f-j<阶段>-<链>-<任务>：
// 规则清单的“去修改”、提交时的定位都按它们找输入框
import { computed } from 'vue'
import Icon from '../../components/Icon.vue'
import CountSpan from './CountSpan.vue'
import { usePnx } from './ctx'
import DeployFields from './DeployFields.vue'
import { htmlAttr, htmlText, vInitAttr } from './html'
import PluginPicker from './PluginPicker.vue'
import { chainLetter, deployClashes, PNX_PLUGINS, type PnxJob, type PnxStage } from './pnx'

const props = defineProps<{ si: number; ci: number; ji: number; j: PnxJob; s: PnxStage }>()
const { F, errOf, inv } = usePnx()
// 并行的任务链上有部署到同一台实例、同一个应用的任务：跟着输入实时判断（实例 ID 和应用名改了不会重新创建检查器）
const clash = computed(() => deployClashes(F, props.si, props.ci, props.ji))
const clashLead = computed(() => `和${clash.value.map((c) => `任务链 ${chainLetter(c.ci)} 的「${htmlText(c.name || '未命名任务')}」`).join('、')}部署到同一台实例的同一个应用，而且是同时运行的：后开始的那个拿不到主机上的部署锁，运行时会失败`)
const CLASH_TAIL = '创建时后端不检查这一点。把它们放进同一条任务链，或者放到不同的阶段。'
// 检查器在结构变化、换插件时整块重新创建，这些在创建时取一次
const k = `j.${props.si}.${props.ci}.${props.ji}`
const id = `f-j${props.si}-${props.ci}-${props.ji}`
const chain = props.s.chains[props.ci]
const letter = chainLetter(props.ci)
// 这个阶段只剩这一个任务时不能删
const only = chain.length === 1 && props.s.chains.length === 1
const plugin = PNX_PLUGINS.find((p) => p.type === props.j.pluginType) || null
</script>

<template>
  <div class="pe-insp" role="region" :aria-label="htmlAttr(`任务 ${j.name || '未命名任务'} 的设置`)">
    <div class="pe-insp-h">
      <h3 class="pe-insp-k">任务</h3>
      <span class="pe-insp-m">阶段 {{ si + 1 }} · 任务链 {{ letter }} · 第 {{ ji + 1 }} 个{{ chain.length > 1 ? `，链里的 ${chain.length} 个任务依次执行` : '' }}{{ s.chains.length > 1 ? `，和另外 ${s.chains.length - 1} 条链并行` : '' }}</span>
    </div>
    <div class="field">
      <label class="lbl" :for="`${id}-name`">任务名称 <code>name</code></label>
      <input
        class="inp mono"
        :id="`${id}-name`"
        :data-f="`${k}.name`"
        v-init-attr:value="j.name"
        placeholder="10–64 个字符，例如 deploy-order-service"
        autocomplete="off"
        spellcheck="false"
        :aria-invalid="inv(`${k}.name`)"
      >
      <div class="field-foot">
        <span class="err" :data-err="`${k}.name`">{{ errOf(`${k}.name`) }}</span>
        <CountSpan :k="`${k}.name`" />
      </div>
    </div>
    <div class="pe-plugin">
      <div class="pe-plugin-h">
        <span class="lbl" :id="`${id}-plg`">插件 <code>pluginType</code></span>
        <template v-if="plugin">
          <span :class="['pe-pchip', { d: plugin.type === 'VOLCANO_DEPLOY' }]">
            <Icon :name="plugin.icon" />{{ plugin.title }}<code>{{ plugin.type }}</code>
          </span>
          <button
            type="button"
            class="btn sm ghost"
            data-act="plugin-clear"
            :data-si="si"
            :data-ci="ci"
            :data-ji="ji"
            title="重新选择插件；已经填好的配置会留着，换回来时还在"
          >
            <Icon name="retry" />更换插件
          </button>
        </template>
        <span v-else class="pe-plugin-n">每个任务一个插件，选一个：</span>
      </div>
      <div class="err" :data-err="`${k}.type`">{{ errOf(`${k}.type`) }}</div>
      <div class="err" :data-err="`${k}.plugin`">{{ errOf(`${k}.plugin`) }}</div>
      <PluginPicker v-if="!plugin" :si="si" :ci="ci" :ji="ji" :labelledby="`${id}-plg`" />
      <template v-else-if="plugin.type === 'VOLCANO_DEPLOY'">
        <!-- 并行部署冲突的提示。给屏幕阅读器的那份一直在页面上（视觉上隐藏、aria-live），输入实例 ID 或应用名时出现冲突会被读出来，
             实例 ID 和应用名输入框也关联到它；看得见的提示框对屏幕阅读器隐藏，不重复读 -->
        <p :id="`${id}-clash`" class="sr" aria-live="polite">{{ clash.length ? `${clashLead}（VOLCANO_DEPLOY_LOCKED）。${CLASH_TAIL}` : '' }}</p>
        <div v-if="clash.length" class="callout warn" aria-hidden="true">
          <Icon name="alert" />
          <div class="co-d">{{ clashLead }}（<code>VOLCANO_DEPLOY_LOCKED</code>）。{{ CLASH_TAIL }}</div>
        </div>
        <DeployFields :k="k" :id="id" :j="j" :describedby="`${id}-clash`" />
      </template>
      <div v-else class="field">
        <label class="lbl" :for="`${id}-text`">文本 <code>pluginRaw.text</code></label>
        <input
          class="inp"
          :id="`${id}-text`"
          :data-f="`${k}.text`"
          v-init-attr:value="j.text"
          placeholder="随流水线保存的一句说明，最多 64 个字符"
          autocomplete="off"
          :aria-invalid="inv(`${k}.text`)"
        >
        <div class="field-foot">
          <span class="err" :data-err="`${k}.text`">{{ errOf(`${k}.text`) }}</span>
          <CountSpan :k="`${k}.text`" />
        </div>
        <p class="help">TEXT 插件总是成功：运行时只在流水线服务的日志里记一行（不包含这段文本），执行页面上没有输出。</p>
      </div>
    </div>
    <div class="pe-insp-acts">
      <button type="button" class="btn sm" data-act="job-up" :data-si="si" :data-ci="ci" :data-ji="ji" :disabled="ji === 0" title="在链里和前一个任务交换顺序">
        <Icon name="chevL" />前移
      </button>
      <button
        type="button"
        class="btn sm"
        data-act="job-down"
        :data-si="si"
        :data-ci="ci"
        :data-ji="ji"
        :disabled="ji === chain.length - 1"
        title="在链里和后一个任务交换顺序"
      >
        后移<Icon name="chevR" />
      </button>
      <span class="spacer"></span>
      <button
        v-if="s.chains.length > 1"
        type="button"
        class="btn sm ghost danger"
        data-act="chain-del"
        :data-si="si"
        :data-ci="ci"
        :title="`删除任务链 ${letter} 和里面的 ${chain.length} 个任务`"
      >
        <Icon name="trash" />删除任务链 {{ letter }}
      </button>
      <button
        type="button"
        class="btn sm danger"
        data-act="job-del"
        :data-si="si"
        :data-ci="ci"
        :data-ji="ji"
        :disabled="only"
        :title="only ? '每个阶段至少要有一个任务' : '删除这个任务'"
      >
        <Icon name="trash" />删除任务
      </button>
    </div>
  </div>
</template>
