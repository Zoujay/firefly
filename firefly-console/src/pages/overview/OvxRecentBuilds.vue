<script setup lang="ts">
// 最近执行（#ovx-rb）：编号最大的六次执行（GET /pipeline-builds?size=6）；每次刷新时按读到的数据重新整理（见 part.ts），
// 一次执行都没有时说明还没有执行
import { ref } from 'vue'
import type { BuildTriggerInfo } from '../../api/pipeline'
import StChip from '../../components/StChip.vue'
import TriggerMain from '../../components/TriggerMain.vue'
import { fmtDay } from '../../lib/format'
import { OVD } from './data'
import { useKeepFocus } from './keepFocus'
import { useOvxPart } from './part'

const box = ref<HTMLElement | null>(null)
useKeepFocus(box)
// 每一行要显示的东西，取成普通数据；b 是给 TriggerMain 用的触发信息（触发方式和制品在执行的一生里都不变）
const { cur: rows, sig } = useOvxPart(() => (OVD.pipe ? OVD.pipe.recent : []).map((x) => {
  const b: BuildTriggerInfo = { triggerOrigin: x.triggerOrigin, triggerKind: x.triggerKind, artifact: x.artifact ? { ...x.artifact } : null, github: x.github ? { ...x.github } : null }
  return { b, id: x.id, status: x.status, name: x.pipelineName, when: fmtDay(x.createdAt) }
}))
</script>

<template>
  <div ref="box" class="list" id="ovx-rb">
    <template v-for="s in [sig]" :key="s">
      <p v-if="!rows.length" class="help" style="margin:0;padding:14px 16px">还没有执行。</p>
      <a v-for="r in rows" :key="r.id" class="li ov-row" :href="`#/builds/${r.id}`" :data-kbd-row="`ovb-${r.id}`">
        <span>
          <StChip :s="r.status" />
        </span>
        <div style="min-width:0">
          <div class="li-title">
            <span class="ell">{{ r.name }}</span>
            <span class="id">#{{ r.id }}</span>
          </div>
          <div class="li-line">
            <TriggerMain :b="r.b" />
          </div>
        </div>
        <span class="ov-time">{{ r.when }}</span>
      </a>
    </template>
  </div>
</template>
