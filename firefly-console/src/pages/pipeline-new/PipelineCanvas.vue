<script setup lang="ts">
// 阶段与任务的可视化编辑器（画布）：从左到右依次是触发源、各个阶段，最后是“添加阶段”。
// 阶段里每条任务链占一行，链里的任务从左到右依次执行，行尾的 + 在链尾添加任务；阶段底部的“并行任务链”添加一条新链。
// 点阶段或任务选中它，画布下面的检查器（NodeInspector）显示它的设置。画布直接读草稿：名称、插件和错误随输入实时变化，
// 不像表单那几块要整块重画。按钮的点击由页面按 data-act 处理（和表单里其他按钮一样），触发源节点跳到“触发源”分区
import { computed } from 'vue'
import Icon from '../../components/Icon.vue'
import { ORIGIN_ICON, ORIGIN_ZH } from '../../lib/constants'
import CanvasJob from './CanvasJob.vue'
import { usePnx } from './ctx'
import { htmlAttr, htmlText } from './html'
import { chainLetter, PNX_REPOS } from './pnx'

const { F, D, synced, errOf } = usePnx()
// 节点上有没有显示出来的错误：和字段下面的错误同一个规则（碰过这个字段、点过提交，或者是插件类型不允许）
const badAt = (prefix: string): boolean => Object.keys(synced.value.E).some((k) => k.startsWith(prefix) && errOf(k) !== '')
// 触发源节点上的两行：来源，以及选了哪个制品库或者监听哪个分支
const trig = computed(() => {
  const o = F.triggerOrigin
  let d = ''
  if (o === 'ARTIFACT') {
    const r = (PNX_REPOS.list || []).find((x) => x.id === F.artifact.repositoryId)
    d = r ? r.name : '还没有选制品库'
  } else if (o === 'GITHUB') {
    d = F.triggerModel === 'MANUAL' ? '只手动触发' : F.branchPattern ? `${F.triggerMatch === 'PREFIX' ? '前缀' : '分支'} ${F.branchPattern}` : '还没有填分支规则'
  }
  return { icon: ORIGIN_ICON[o], t: ORIGIN_ZH[o], d }
})
// 节点的可访问名称：先是节点上看得见的文字（语音控制按看得见的文字找按钮），再补上位置和有没有错误
const jobLabel = (si: number, ci: number, ji: number, n: number, name: string, type: string | null, bad: boolean): string =>
  `${name || '未命名任务'} ${type === 'VOLCANO_DEPLOY' ? '部署 VOLCANO_DEPLOY' : type === 'TEXT' ? '文本 TEXT' : '添加插件'}，任务，阶段 ${si + 1} 任务链 ${chainLetter(ci)} 第 ${ji + 1} 个，共 ${n} 个${bad ? '，有需要修改的地方' : ''}`
const stageLabel = (si: number, chains: number, name: string, bad: boolean): string =>
  `阶段 ${si + 1}${chains > 1 ? ` ${chains} 条链并行` : ''} ${name || '未命名阶段'}${bad ? '，有需要修改的地方' : ''}`
</script>

<template>
  <div class="pe-scroll">
    <div class="pe" role="group" aria-label="流水线结构：阶段从左到右依次执行">
      <button
        type="button"
        class="pe-start"
        data-pnx-go="2"
        :title="htmlAttr(`触发源：${trig.t}${trig.d ? ' · ' + trig.d : ''}。点一下去修改`)"
      >
        <span class="pe-start-i"><Icon :name="trig.icon" /></span>
        <span class="pe-start-t">
          <span class="pe-start-k">触发源</span>
          <span class="pe-start-v">{{ trig.t }}</span>
          <span v-if="trig.d" class="pe-start-d">{{ htmlText(trig.d) }}</span>
        </span>
      </button>
      <template v-for="(s, si) in F.stages" :key="s.key">
        <span class="pe-arrow" aria-hidden="true"></span>
        <div :class="['pe-stage', { on: D.sel === s.key }]" role="group" :aria-label="`阶段 ${si + 1}`">
          <button
            type="button"
            :class="['pe-sh', { on: D.sel === s.key, bad: badAt(`s.${si}.`) }]"
            data-act="sel"
            :data-key="s.key"
            :aria-pressed="D.sel === s.key"
            :aria-label="htmlAttr(stageLabel(si, s.chains.length, s.name, badAt(`s.${si}.`)))"
            :title="htmlAttr(s.name || '未命名阶段')"
          >
            <span class="pe-sh-n">阶段 {{ si + 1 }}</span>
            <span v-if="s.chains.length > 1" class="pe-sh-par">{{ s.chains.length }} 条链并行</span>
            <Icon v-if="badAt(`s.${si}.`)" name="alert" class="pe-sh-bad" />
            <span v-if="s.name" class="pe-sh-name">{{ htmlText(s.name) }}</span>
            <span v-else class="pe-sh-name none">未命名阶段</span>
          </button>
          <div class="pe-chains">
            <div v-for="(c, ci) in s.chains" :key="ci" class="pe-chain">
              <span class="pe-cl" :title="`任务链 ${chainLetter(ci)}`" aria-hidden="true">{{ chainLetter(ci) }}</span>
              <template v-for="(j, ji) in c" :key="j.key">
                <span v-if="ji" class="pe-link" aria-hidden="true"></span>
                <CanvasJob
                  :j="j"
                  :on="D.sel === j.key"
                  :bad="badAt(`j.${si}.${ci}.${ji}.`)"
                  :label="jobLabel(si, ci, ji, c.length, j.name, j.pluginType, badAt(`j.${si}.${ci}.${ji}.`))"
                />
              </template>
              <button
                type="button"
                class="pe-add"
                data-act="job-add"
                :data-si="si"
                :data-ci="ci"
                :aria-label="`在阶段 ${si + 1} 的任务链 ${chainLetter(ci)} 末尾添加任务`"
                :title="`在任务链 ${chainLetter(ci)} 末尾添加任务，排在 ${c.length} 个任务之后`"
              >
                <Icon name="plus" />
              </button>
            </div>
          </div>
          <button
            type="button"
            class="pe-add-chain"
            data-act="chain-add"
            :data-si="si"
            :aria-label="`给阶段 ${si + 1} 添加一条并行任务链`"
            title="添加一条和其他任务链同时运行的任务链"
          >
            <Icon name="plus" />并行任务链
          </button>
        </div>
      </template>
      <span class="pe-arrow pe-arrow-next" aria-hidden="true"></span>
      <button type="button" class="pe-add-stage" data-act="stage-add" title="在最后添加一个阶段，上一阶段全部成功后才开始">
        <span class="pe-add-stage-i"><Icon name="plus" /></span>
        <span>添加阶段</span>
      </button>
    </div>
  </div>
</template>
