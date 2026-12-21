<script setup lang="ts">
// 结构预览（静态页的 structHtml）：阶段从上到下，阶段里的任务链（A、B…）并排，链里的任务按箭头顺序；
// 点一项跳到对应的输入框（点击由页面处理）。页面每次 sync 都整块重新创建（静态页每次都重画这一块）。
// 第二个任务起，箭头和任务放在一起：折行时箭头不会单独留在行尾。名称和静态页一样经过 HTML 解析（见 html.ts）
import { usePnx } from './ctx'
import { htmlAttr, htmlText } from './html'
import { chainLetter } from './pnx'
import StructJob from './StructJob.vue'

const { F, D, synced } = usePnx()
// 点过提交以后，有错误的任务描红
const badAt = (prefix: string): boolean => D.showAll && Object.keys(synced.value.E).some((k) => k.startsWith(prefix))
</script>

<template>
  <ol class="pnx-st-list">
    <li v-for="(s, si) in F.stages" :key="s.key">
      <button type="button" class="pnx-st-h" :data-pnx-focus="`#f-s${si}`" :title="htmlAttr(s.name || '未命名阶段')">
        <span class="pnx-st-n">{{ si + 1 }}</span>
        <span class="pnx-st-name">
          <template v-if="s.name">{{ htmlText(s.name) }}</template>
          <i v-else>未命名阶段</i>
        </span>
        <span v-if="s.chains.length > 1" class="pnx-st-par">{{ s.chains.length }} 条链并行</span>
      </button>
      <div v-for="(c, ci) in s.chains" :key="ci" class="pnx-ch">
        <span class="pnx-ch-l" :title="`任务链 ${chainLetter(ci)}`">{{ chainLetter(ci) }}</span>
        <div class="pnx-ch-jobs">
          <template v-for="(j, ji) in c" :key="j.key">
            <span v-if="ji" class="pnx-seq">
              <span class="pnx-arr" aria-hidden="true">→</span>
              <StructJob :j="j" :sel="`#f-j${si}-${ci}-${ji}-name`" :bad="badAt(`j.${si}.${ci}.${ji}.`)" />
            </span>
            <StructJob v-else :j="j" :sel="`#f-j${si}-${ci}-${ji}-name`" :bad="badAt(`j.${si}.${ci}.${ji}.`)" />
          </template>
        </div>
      </div>
    </li>
  </ol>
</template>
